package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int

private suspend fun awaitCondition(timeoutMs: Long = 4_000, label: String = "condition", condition: suspend () -> Boolean) {
    withTimeout(timeoutMs) {
        while (!condition()) delay(10)
    }
    check(condition()) { "Timed out waiting for $label" }
}

class TdGatewayEngineTest {
    @Test fun delayedCancelDownloadDoesNotBlockUpdateCollector() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatTitles[42] = "Media chat"
            fixture.chatHistories[42] = mutableListOf(tdPhotoMessageJson(8, 42, fileId = 27))
            val gateway = TdGateway("fixture-engine-cancel", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val ref = assertNotNull(gateway.history(42).single().media?.file)
                assertTrue(ref.canDownload)
                fixture.deferCancel = true
                val observer = launch { gateway.transferMedia(ref).collect { } }
                awaitCondition(label = "download request") { fixture.downloadRequests.isNotEmpty() }

                // Revoking the media cancels the active download; the fixture leaves CancelDownloadFile unanswered.
                fixture.emitDelete(42, listOf(8), fromCache = false, permanent = true)
                withTimeout(4_000) { fixture.cancelStarted.await() }
                assertTrue(fixture.cancelRequests.isNotEmpty())

                // The shared update collector must still process unrelated updates while the cancel RPC is pending.
                fixture.emitConnectionState("connectionStateReady")
                assertEquals(
                    TdConnectionStatus.Ready,
                    withTimeout(2_000) { gateway.connectionState.first { it == TdConnectionStatus.Ready } },
                )

                val pending = fixture.pendingCancels.first()
                fixture.answerPendingCancel(pending)
                observer.cancel()
                withTimeout(4_000) { observer.join() }
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun selfAvatarIsDownloadableWithExplicitSelfGrantAndProfilesAreStable() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.selfAvatarFileId = 301
            val gateway = TdGateway("fixture-engine-self", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val info = assertNotNull(gateway.selfProfile())
                val avatar = assertNotNull(info.avatar, "Self avatar ref must be issued")
                assertEquals(0L, avatar.chatId)
                assertEquals(ChatMediaKind.Avatar, avatar.kind)
                assertTrue(avatar.canDownload)
                assertSame(gateway.profiles(), gateway.profiles())

                val observer = launch { gateway.transferMedia(avatar).collect { } }
                awaitCondition(label = "self avatar download request") {
                    fixture.downloadRequests.any { it["file_id"]?.toString() == "301" }
                }
                observer.cancel()
                withTimeout(4_000) { observer.join() }
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun authLossClearsAccountStateBumpsEpochAndTracksSelfUserChange() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatHistories[42] = mutableListOf(tdMessageBase(11, 42, tdTextContent("secret")))
            val controller = GhostModeController(GhostModeConfig(preserveDeletedMessages = true))
            val gateway = TdGateway("fixture-engine-auth", fixture, controller)
            try {
                loginEngineGatewayToReady(gateway)
                assertEquals(0L, gateway.authEpoch.value)
                fixture.emitConnectionState("connectionStateReady")
                withTimeout(2_000) { gateway.connectionState.first { it == TdConnectionStatus.Ready } }

                assertEquals(listOf(11L), gateway.history(42).map { it.id })
                fixture.emitDelete(42, listOf(11), fromCache = false, permanent = true)
                fixture.removeHistoryMessage(42, 11)
                awaitCondition(label = "deleted row archived") {
                    gateway.history(42).singleOrNull()?.deleted == true
                }

                fixture.emitAuth("authorizationStateClosing")
                awaitCondition(label = "auth epoch bump") { gateway.authEpoch.value == 1L }
                assertEquals(TdConnectionStatus.Unknown, gateway.connectionState.value)
                gateway.login.first { it == LoginStep.Closed }
                // Archive, deleted blacklist and connection state were cleared for the closed account session.
                assertTrue(gateway.history(42).isEmpty())

                fixture.emitAuth("authorizationStateReady")
                gateway.login.first { it == LoginStep.Ready }
                assertTrue(gateway.history(42).isEmpty())
                delay(150)

                // A different self user reported after Ready bumps the epoch again.
                // Keep the native file id unchanged to exercise account generation isolation.
                val oldAvatar = assertNotNull(gateway.selfProfile()?.avatar)
                fixture.emitUpdate(kotlinx.serialization.json.Json.decodeFromString<kotlinx.serialization.json.JsonObject>(
                    """{"@type":"updateUnreadChatCount","chat_list":{"@type":"chatListMain"},"total_count":9,"unread_count":7,"unread_unmuted_count":7,"marked_as_unread_count":0,"marked_as_unread_unmuted_count":0}"""
                ))
                awaitCondition(label = "old notification projection") { gateway.notificationsState.value.totalUnreadChats == 7 }
                fixture.selfUserId = 555L
                fixture.emitAuth("authorizationStateReady")
                awaitCondition(label = "self user change epoch") { gateway.authEpoch.value == 2L }
                assertEquals(0, gateway.notificationsState.value.totalUnreadChats)
                assertEquals(LoginStep.Ready, gateway.login.first())
                val newAvatar = assertNotNull(gateway.selfProfile()?.avatar)
                assertEquals(oldAvatar.fileId, newAvatar.fileId)
                assertTrue(newAvatar.revision > oldAvatar.revision)
                assertEquals(ChatMediaTransfer.Unavailable, gateway.transferMedia(oldAvatar).first())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun logoutAndClosedRecreateTheClientAndContinueAuthorization() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-engine-logout", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val firstClient = fixture.currentClientId
                gateway.logout()
                assertTrue(fixture.requestsOf("logOut").any { it["@client_id"]?.jsonPrimitive?.int == firstClient })
                fixture.emitAuth("authorizationStateLoggingOut")
                awaitCondition(label = "logout epoch") { gateway.authEpoch.value == 1L }
                assertEquals(LoginStep.Closed, gateway.login.first { it == LoginStep.Closed })
                fixture.emitAuth("authorizationStateClosed")
                // A fresh TdClient is created after Closed and bootstrapped with GetOption("version").
                awaitCondition(label = "new client version request") {
                    fixture.requestsOf("getOption").any {
                        it["name"]?.jsonPrimitive?.content == "version" &&
                            (it["@client_id"]?.jsonPrimitive?.int ?: 0) > firstClient
                    }
                }
                assertTrue(fixture.currentClientId > firstClient)
                gateway.login.first { it == LoginStep.AppKeys }
                gateway.configure(123, "fake-app-key")
                gateway.login.first { it == LoginStep.Phone }
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun unsupportedAuthorizationStepsResetViaLogOut() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-engine-email", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val firstClient = fixture.currentClientId
                fixture.emitAuth("authorizationStateWaitEmailAddress")
                gateway.login.first { it == LoginStep.Unsupported }
                fixture.awaitRequest("logOut")
                // TDLib acknowledges LogOut, then reports closing/closed; the gateway must recreate the client.
                fixture.emitAuth("authorizationStateLoggingOut")
                fixture.emitAuth("authorizationStateClosed")
                awaitCondition(label = "restart after email reset") { fixture.currentClientId > firstClient }
                gateway.login.first { it == LoginStep.AppKeys }
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun rejectedLogOutDuringUnsupportedStepFallsBackToClientCloseAndRecreation() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture().apply { rejectLogOut = true }
            val gateway = TdGateway("fixture-engine-qr", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                fixture.emitAuth("authorizationStateWaitEmailAddress")
                gateway.login.first { it == LoginStep.Unsupported }
                fixture.awaitRequest("logOut")
                awaitCondition(label = "close fallback") { fixture.closeRequests.isNotEmpty() }
                awaitCondition(label = "new client version request after close") {
                    fixture.requestsOf("getOption").any {
                        it["name"]?.jsonPrimitive?.content == "version" &&
                            (it["@client_id"]?.jsonPrimitive?.int ?: 0) > 1
                    }
                }
                gateway.login.first { it == LoginStep.AppKeys }
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun unsupportedResetRejectedAfterReadyDoesNotCloseNewlyAuthorizedSession() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture().apply { deferLogOut = true }
            val gateway = TdGateway("fixture-engine-unsupported-ready-race", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                val clientId = fixture.currentClientId
                fixture.emitAuth("authorizationStateWaitEmailAddress")
                gateway.login.first { it == LoginStep.Unsupported }
                awaitCondition { fixture.deferredLogOut != null }
                fixture.emitAuth("authorizationStateReady", clientId)
                gateway.login.first { it == LoginStep.Ready }
                fixture.completeLogOut(fail = true)
                // A new ordinary phone/code flow may start in the same client.
                // The old rejected LogOut must not force-close that authorized session.
                fixture.emitAuth("authorizationStateWaitPhoneNumber", clientId)
                gateway.login.first { it == LoginStep.Phone }
                gateway.authenticate(LoginStep.Phone, "+10000000000")
                gateway.login.first { it == LoginStep.Code }
                gateway.authenticate(LoginStep.Code, "12345")
                gateway.login.first { it == LoginStep.Ready }
                assertEquals(clientId, fixture.currentClientId)
                assertEquals(1, fixture.requestsOf("logOut").size)
                assertTrue(fixture.requestsOf("close").isEmpty())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun deletedBlacklistIsPerChatAndDoesNotLoseEntriesUnderFlood() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatHistories[43] = mutableListOf(tdMessageBase(7, 43, tdTextContent("seven")))
            val gateway = TdGateway("fixture-engine-blacklist", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                assertEquals(listOf(7L), gateway.history(43).map { it.id })
                fixture.emitDelete(43, listOf(7), fromCache = false, permanent = true)
                awaitCondition(label = "chat 43 delete processed") { gateway.history(43).isEmpty() }

                // Flood another chat with far more than the old global 4096-entry blacklist.
                fixture.emitDelete(42, (1L..4_200L).toList(), fromCache = false, permanent = true)
                delay(250)
                assertTrue(gateway.history(43).isEmpty(), "Chat 43 deleted id must survive chat 42 flood")
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun chatsSkipsFailedGetChatAndArchiveAppliesToOlderPages() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatIds += listOf(1L, 2L)
            fixture.failGetChatIds += 2L
            fixture.chatHistories[42] = mutableListOf(
                tdMessageBase(12, 42, tdTextContent("12")),
                tdMessageBase(11, 42, tdTextContent("11")),
                tdMessageBase(10, 42, tdTextContent("10")),
                tdMessageBase(7, 42, tdTextContent("7")),
                tdMessageBase(6, 42, tdTextContent("6")),
                tdMessageBase(5, 42, tdTextContent("5")),
            )
            val controller = GhostModeController(GhostModeConfig(preserveDeletedMessages = true))
            val gateway = TdGateway("fixture-engine-history", fixture, controller)
            try {
                loginEngineGatewayToReady(gateway)
                assertEquals(listOf(ChatRow(1, "Chat 1")), gateway.chats())

                // Archive fills on the first page; looking up message 6 later finds the archived copy.
                assertTrue(gateway.history(42).any { it.id == 6L })
                fixture.removeHistoryMessage(42, 6)
                fixture.emitDelete(42, listOf(6), fromCache = false, permanent = true)
                awaitCondition(label = "archived delete") { gateway.history(42).any { it.id == 6L && it.deleted } }

                // Older page is requested after the TDLib copy disappeared; archive.visible must still add it.
                val older = gateway.olderHistoryPage(42, 10L)
                assertEquals(listOf(5L, 6L, 7L), older.rows.map { it.id })
                assertTrue(older.rows.single { it.id == 6L }.deleted)
                assertEquals(setOf(7L, 5L), older.nativeIds.toSet(), "Native ids stay TDLib-only")
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun staleGetChatDoesNotOverwriteFreshChatUpdates() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatIds += 1L
            fixture.chatTitles[1] = "Before"
            val gateway = TdGateway("fixture-engine-stale", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.loadMoreMainChats(1).getOrThrow()
                awaitCondition(label = "initial chat list") { gateway.activeChats.value.map { it.id } == listOf(1L) }
                assertEquals("Before", gateway.activeChats.value.single().title)

                fixture.deferredGetChatIds += 1L
                fixture.emitChatPhoto(1)
                fixture.awaitDeferredGetChat(1)
                fixture.emitChatTitle(1, "Fresh")
                awaitCondition(label = "fresh title") { gateway.activeChats.value.singleOrNull()?.title == "Fresh" }

                // The older GetChat response arrives after the title update and must not clobber it.
                fixture.answerDeferredGetChat(1, fixture.chatJson(1).let { chat ->
                    kotlinx.serialization.json.JsonObject(chat + ("title" to kotlinx.serialization.json.JsonPrimitive("Before")))
                })
                delay(300)
                assertEquals("Fresh", gateway.activeChats.value.single().title)
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun foldersResetCancelsBackgroundGetChatAndClearsUnderLock() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.chatIds += 1L
            fixture.chatTitles[1] = "Folder chat"
            val gateway = TdGateway("fixture-engine-folders-reset", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                gateway.loadMoreMainChats(1).getOrThrow()
                awaitCondition(label = "chat loaded") { gateway.activeChats.value.map { it.id } == listOf(1L) }

                fixture.deferredGetChatIds += 1L
                fixture.emitChatPhoto(1)
                fixture.awaitDeferredGetChat(1)
                fixture.emitAuth("authorizationStateClosing")
                awaitCondition(label = "folders reset") { gateway.activeChats.value.isEmpty() }
                fixture.answerDeferredGetChat(1)
                delay(250)
                assertTrue(gateway.activeChats.value.isEmpty(), "Stale background GetChat must not repopulate cache")
                assertTrue(gateway.chatFolders.value.folders.isEmpty())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun profileMuteCallsTdlibNotificationSettings() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val prior = muteFixtureSettings(inherited = false, duration = 0)
            val fixture = EngineTdFixture().apply {
                setFixtureMuteSettings(42L, prior, emit = false)
                contactUsers[42L] = Triple("Ordinary", "Fixture", "")
                applyMuteOnRequest = true
            }
            val gateway = TdGateway("fixture-engine-mute", fixture, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitCondition(label = "verified mute owner") { gateway.chatMuteSnapshot.value.owner != null }
                val owner = requireNotNull(gateway.chatMuteSnapshot.value.owner)
                // The actual profile host now uses these same scoped operations,
                // never the obsolete adapter's destructive defaults setter.
                gateway.refreshProfileMute(owner, 42L) { true }
                fun view() = requireNotNull(gateway.chatMuteSnapshot.value.chats[42L])
                fun writes() = fixture.requestsOf("setChatNotificationSettings")
                suspend fun toggle() = gateway.changeChatMute(owner, 42L, view(), fromProfile = true) { true }
                assertFalse(view().muted)
                assertTrue(view().profileAllowed)
                assertTrue(writes().isEmpty())

                toggle().getOrThrow()
                assertEquals(1, writes().size)
                assertTrue(view().muted)
                assertNativeMutePayload(writes().single(), 42L, desired = true, prior = prior)

                toggle().getOrThrow()
                assertEquals(2, writes().size)
                assertFalse(view().muted)
                assertNativeMutePayload(writes().last(), 42L, desired = false, prior = prior)
                assertTrue(fixture.requestsOf("getUser").count {
                    it["user_id"]?.jsonPrimitive?.content == "42"
                } >= 2, "Profile mutation requires current private peer role")

                // Rejected native mutation is not optimistic success, and a
                // detached profile route cannot send a new request.
                fixture.rejectMuteRequest = true
                assertTrue(toggle().isFailure)
                assertFalse(view().muted)
                assertEquals(3, writes().size)
                assertNativeMutePayload(writes().last(), 42L, desired = true, prior = prior)
                assertTrue(gateway.changeChatMute(owner, 42L, view(), fromProfile = true) { false }.isFailure)
                assertEquals(3, writes().size)
                assertTrue(gateway.chatMuteSnapshot.value.pending.isEmpty())
                assertTrue(fixture.requestsOf("setScopeNotificationSettings").isEmpty())
                assertTrue(fixture.requestsOf("viewMessages").isEmpty())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun presenceReconcilesWhenPolicyChangesBeforeAcknowledgement() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            fixture.deferNextOnlineOption = true
            val controller = GhostModeController(GhostModeConfig(hideOnline = true))
            val gateway = TdGateway("fixture-engine-online-race", fixture, controller)
            try {
                loginEngineGatewayToReady(gateway)
                awaitCondition(label = "unanswered offline request") { fixture.onlineAttempts == listOf(false) }
                assertEquals(emptyList(), fixture.onlineOptions)
                controller.setHideOnline(false)
                awaitCondition(label = "restored presence after interruption") {
                    fixture.onlineAttempts == listOf(false, true)
                }
                controller.setHideOnline(true)
                awaitCondition(label = "reapply privacy after interrupted restore") {
                    fixture.onlineOptions.lastOrNull() == false
                }
                assertEquals(listOf(false, true, false), fixture.onlineAttempts)
                controller.setHideTyping(true)
                delay(150)
                // Unrelated Ghost Mode switches cannot restart a completed presence transition.
                assertEquals(listOf(false, true, false), fixture.onlineAttempts)
                assertEquals(com.beykus.beygram.kmp.ghost.GhostRequestResult.Suppressed, gateway.setOnline(true))
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun onlineSetOptionFailureIsRetriedUntilSent() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val controller = GhostModeController(GhostModeConfig(hideOnline = true))
            val gateway = TdGateway("fixture-engine-online-retry", fixture, controller)
            try {
                loginEngineGatewayToReady(gateway)
                // First presence option succeeds; then force a failing transition.
                awaitCondition(label = "initial offline option") { fixture.onlineOptions.contains(false) }
                controller.setHideOnline(false)
                awaitCondition(label = "online restored") { fixture.onlineOptions.lastOrNull() == true }

                fixture.failNextOnlineOptions = 1
                controller.setHideOnline(true)
                // First SetOption fails and is retried until the second attempt succeeds.
                awaitCondition(timeoutMs = 5_000, label = "offline retry") {
                    fixture.onlineOptions.count { !it } >= 2
                }
                assertEquals(listOf(false, true, false), fixture.onlineOptions)
                assertEquals(listOf(false, true, false, false), fixture.onlineAttempts)
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }
}
