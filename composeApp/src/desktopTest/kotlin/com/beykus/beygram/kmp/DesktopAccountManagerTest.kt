package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.accounts.LEGACY_ACCOUNT_ID
import com.beykus.beygram.kmp.drafts.TextDraftStatus
import com.beykus.beygram.kmp.notifications.OwnedNotificationResult
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.int
import java.nio.file.Files
import kotlin.test.*

class DesktopAccountManagerTest {
    private fun active(manager: SerialAccountManager) = assertIs<SerialAccountState.Active>(manager.state.value)
    private suspend fun login(gateway: TdGateway, id: Long) {
        loginEngineGatewayToReady(gateway)
        gateway.verifiedDocumentOwner.first { it == id }
    }

    @Test fun actualGatewaySwitchUsesIsolatedPathsAndRestoresSelection() = runBlocking {
        withTimeout(25_000) {
            val root = Files.createTempDirectory("kmp-account-switch-test")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val marker = legacy.resolve("legacy-fixture")
            Files.writeString(marker, "untouched")
            val native = EngineTdFixture()
            val storage = DesktopAccountRegistry(legacy)
            val manager = SerialAccountManager(storage, native)
            var selected = LEGACY_ACCOUNT_ID
            try {
                val first = active(manager)
                login(first.gateway, 99L)
                val oldClient = native.currentClientId
                assertEquals(legacy.toString(), native.requestsOf("setTdlibParameters").single()["database_directory"]!!.jsonPrimitive.content)
                manager.add(first.gateway)
                val second = active(manager)
                selected = second.registry.active
                assertNotEquals(LEGACY_ACCOUNT_ID, selected)
                assertNotSame(first.gateway, second.gateway)
                val newClient = native.currentClientId
                assertNotEquals(oldClient, newClient)
                assertEquals(oldClient, native.requestsOf("close").single()["@client_id"]!!.jsonPrimitive.int)
                assertEquals(0, native.requestsOf("logOut").size, "Switch retains the signed-in session")
                val secondDir = storage.directory(selected)
                assertNotEquals(legacy, secondDir)
                assertEquals(root.resolve("tdlib-accounts").resolve(selected).resolve("tdlib"), secondDir)
                assertEquals("untouched", Files.readString(marker))
                native.selfUserId = 101L
                login(second.gateway, 101L)
                assertEquals(secondDir.toString(), native.requestsOf("setTdlibParameters").last()["database_directory"]!!.jsonPrimitive.content)
                // Late events from the previously closed native ID must neither revive
                // the old UI nor release/replace the new native lease.
                native.emitAuth("authorizationStateReady", oldClient)
                native.emitAuth("authorizationStateClosed", oldClient)
                delay(100)
                assertEquals(101L, second.gateway.verifiedDocumentOwner.value)
                assertEquals(newClient, native.currentClientId)
                assertNull(first.gateway.verifiedDocumentOwner.value)
                manager.add(first.gateway) // obsolete UI callback cannot mutate a new slot
                assertEquals(2, active(manager).registry.slots.size)
                manager.switchTo(second.gateway, LEGACY_ACCOUNT_ID)
                val back = active(manager)
                assertEquals(LEGACY_ACCOUNT_ID, back.registry.active)
                assertNotSame(first.gateway, back.gateway)
                assertTrue(native.requestsOf("close").any { it["@client_id"]!!.jsonPrimitive.int == newClient })
                manager.switchTo(back.gateway, selected)
                assertEquals(selected, active(manager).registry.active)
                assertEquals(selected, storage.load().active)
            } finally { manager.shutdown(); native.finish() }

            // New process/native receiver: use the same registry, not a copied database.
            val nextNative = EngineTdFixture()
            val restarted = SerialAccountManager(DesktopAccountRegistry(legacy), nextNative)
            try {
                assertEquals(selected, active(restarted).registry.active)
                nextNative.selfUserId = 101L
                login(active(restarted).gateway, 101L)
                assertEquals(storage.directory(selected).toString(),
                    nextNative.requestsOf("setTdlibParameters").single()["database_directory"]!!.jsonPrimitive.content)
                assertEquals("untouched", Files.readString(marker))
            } finally { restarted.shutdown(); nextNative.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun retiringNativeDispatchRejectsRetainedCallbacksUntilActualClose() = runBlocking {
        withTimeout(20_000) {
            val root = Files.createTempDirectory("kmp-account-retirement-gate")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val manager = SerialAccountManager(DesktopAccountRegistry(legacy), native)
            try {
                val first = active(manager)
                login(first.gateway, 99L)
                val notificationOwner = first.gateway.notificationOwner.first { it != null }!!
                assertTrue(first.gateway.notificationOwnerCurrent(notificationOwner))
                native.chatHistories[42L] = mutableListOf(pinFixtureRow(20L,42L,"Retiring owner pin"))
                native.pinPermissions.value = setOf(42L to 20L)
                val oldPin = assertNotNull(first.gateway.openPinnedMessages(42L, first.gateway.pinnedOwnerRevision.value))
                val oldPinTarget = assertNotNull(oldPin.inspect(20L))
                assertEquals(listOf(20L), assertNotNull(oldPin.page()).rows.map { it.id })
                val oldId = native.currentClientId
                native.deferClose = true
                val switching = async { manager.add(first.gateway) }
                native.awaitRequest("close")
                assertIs<SerialAccountState.Switching>(manager.state.value)
                assertEquals(oldId, native.currentClientId)
                val sent = native.requests.size
                // Actual calls through the retained gateway while the native Close
                // is withheld. None may reach the retired native client's send.
                assertFails { first.gateway.send(42L, "fixture stale text") }
                assertFails { first.gateway.authenticate(LoginStep.Phone, "+10000000000") }
                assertFails { first.gateway.configure(123, "fixture-app-key") }
                assertFails { first.gateway.logout() }
                assertNull(first.gateway.verifiedDocumentOwner.value)
                assertFalse(oldPin.isCurrent())
                assertFails { oldPin.page() }
                assertFails { oldPin.context(20L) }
                assertFails { oldPin.inspect(20L) }
                assertFails { oldPin.setPinned(oldPinTarget) }
                assertNull(first.gateway.openPinnedMessages(42L, first.gateway.pinnedOwnerRevision.value))
                oldPin.close()
                assertNull(first.gateway.notificationOwner.value)
                assertFalse(first.gateway.notificationSessionRetired.value,"Non-destructive switch does not invalidate retained session")
                assertFalse(first.gateway.notificationOwnerCurrent(notificationOwner))
                assertEquals(OwnedNotificationResult.NotDispatched,
                    first.gateway.replyOwnedNotification(notificationOwner,42L,"fixture stale notification",0,0) { true })
                assertEquals(OwnedNotificationResult.NotDispatched,
                    first.gateway.dismissOwnedNotification(notificationOwner,1,1) { true })
                runCatching { first.gateway.selfProfile() }
                assertEquals(sent, native.requests.size, "No retained callback dispatched after retirement")
                assertEquals(1, native.requestsOf("close").size, "Only the dedicated native Close reached TDLib")
                while (native.deferredClose == null) delay(10)
                native.deferClose = false
                native.completeClose()
                switching.await()
                assertNotEquals(oldId, native.currentClientId)
                native.selfUserId = 101L
                val second = active(manager)
                login(second.gateway, 101L)
                native.chatIds += 42L
                native.chatTitles[42L] = "New account fixture"
                assertEquals(listOf(42L), second.gateway.chats().map { it.id })
                assertEquals(native.currentClientId, native.requestsOf("getChats").last()["@client_id"]!!.jsonPrimitive.int)
                native.chatHistories[42L] = mutableListOf(pinFixtureRow(20L,42L,"New owner pin"))
                val freshPin = assertNotNull(second.gateway.openPinnedMessages(42L,second.gateway.pinnedOwnerRevision.value))
                try {
                    assertEquals("New owner pin", assertNotNull(freshPin.page()).rows.single().preview)
                    assertFalse(oldPin.isCurrent())
                } finally { freshPin.close() }
                val newCount = native.requests.size
                assertFails { first.gateway.send(42L, "fixture stale after switch") }
                assertFails { oldPin.setPinned(oldPinTarget) }
                assertEquals(newCount, native.requests.size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun finishingHostAndRapidReopenUseOneRawClosedLease() = runBlocking {
        withTimeout(20_000) {
            val root = Files.createTempDirectory("kmp-account-host-fence")
            val native = EngineTdFixture()
            val storage = DesktopAccountRegistry(Files.createDirectory(root.resolve("tdlib")))
            val manager = SerialAccountManager(storage,native)
            try {
                val initial = active(manager)
                login(initial.gateway,99L)
                val oldId = native.currentClientId
                native.deferClose = true
                val pause = async { manager.pauseWhenUnhosted { true } }
                native.awaitRequest("close")
                assertIs<SerialAccountState.Switching>(manager.state.value)
                val resume = async { manager.resumeWhenHosted { true } }
                assertEquals(oldId,native.currentClientId)
                assertFalse(resume.isCompleted)
                while (native.deferredClose == null) delay(10)
                native.deferClose = false
                native.completeClose()
                pause.await()
                resume.await()
                val fresh = active(manager)
                assertNotSame(initial.gateway,fresh.gateway)
                assertEquals(LEGACY_ACCOUNT_ID,fresh.registry.active)
                assertEquals(LEGACY_ACCOUNT_ID,storage.load().active)
                assertNotEquals(oldId,native.currentClientId)
                assertEquals(1,native.requestsOf("close").size)
                // A stale lifecycle callback cannot pause an already re-hosted client.
                manager.pauseWhenUnhosted { false }
                manager.add(fresh.gateway) { false }
                assertEquals(listOf(LEGACY_ACCOUNT_ID),storage.load().slots)
                assertSame(fresh.gateway,active(manager).gateway)
                assertEquals(1,native.requestsOf("close").size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun transportSynthesizedClosedCannotAuthorizeAnotherAccount() = runBlocking {
        withTimeout(15_000) {
            val root = Files.createTempDirectory("kmp-account-failed-close")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val storage = DesktopAccountRegistry(legacy)
            val manager = SerialAccountManager(storage, native, closeTimeoutMs = 5_000)
            try {
                val first = active(manager)
                login(first.gateway, 99L)
                val id = native.currentClientId
                native.deferClose = true
                val attempt = async { manager.add(first.gateway) }
                native.awaitRequest("close")
                assertIs<SerialAccountState.Switching>(manager.state.value)
                native.finish() // wrapper's failure path synthesizes AuthorizationStateClosed
                attempt.await()
                assertIs<SerialAccountState.Blocked>(manager.state.value)
                assertEquals(id, native.currentClientId, "No new native client was created")
                assertEquals(listOf(LEGACY_ACCOUNT_ID), storage.load().slots)
                assertEquals(LEGACY_ACCOUNT_ID, storage.load().active)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun removalWaitsForNativeLogoutThenRetainsLocalFiles() = runBlocking {
        withTimeout(20_000) {
            val root = Files.createTempDirectory("kmp-account-remove-test")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val storage = DesktopAccountRegistry(legacy)
            val manager = SerialAccountManager(storage, native)
            try {
                val first = active(manager)
                manager.add(first.gateway)
                val secondary = active(manager)
                login(secondary.gateway, 99L)
                val owned = secondary.gateway.notificationOwner.first { it != null }!!
                assertTrue(secondary.gateway.notificationOwnerCurrent(owned))
                val id = native.currentClientId
                val marker = storage.directory(secondary.registry.active).resolve("retained-fixture")
                Files.writeString(marker, "retained")
                native.deferLogOut = true
                val removing = async { manager.remove(secondary.gateway) }
                native.awaitRequest("logOut")
                assertIs<SerialAccountState.Switching>(manager.state.value)
                assertNull(secondary.gateway.notificationOwner.value)
                assertTrue(secondary.gateway.notificationSessionRetired.value,"Explicit logout retires the notification session")
                assertFalse(secondary.gateway.notificationOwnerCurrent(owned))
                // A retained callback cannot consume the dedicated logout capability.
                assertFails { secondary.gateway.logout() }
                assertEquals(1, native.requestsOf("logOut").size)
                assertFalse(native.requestsOf("close").any { it["@client_id"]!!.jsonPrimitive.int == id },
                    "No separate Close while LogOut is in flight")
                assertTrue(secondary.registry.active in storage.load().slots)
                // Even genuine Closed alone cannot commit the removal without an
                // acknowledgment for the exact dedicated native LogOut request.
                native.emitAuth("authorizationStateClosed", id)
                assertIs<SerialAccountState.Switching>(manager.state.value)
                assertTrue(secondary.registry.active in storage.load().slots)
                while (native.deferredLogOut == null) delay(10)
                native.completeLogOut(false)
                removing.await()
                assertEquals(listOf(LEGACY_ACCOUNT_ID), active(manager).registry.slots)
                assertEquals("retained", Files.readString(marker))
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }
    @Test fun unsettledDraftBlocksNonDestructiveSwitchWithoutRetiringOldNativeClient() = runBlocking {
        withTimeout(25_000) {
            val root = Files.createTempDirectory("kmp-account-draft-fence")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val storage = DesktopAccountRegistry(legacy)
            val manager = SerialAccountManager(storage,native)
            try {
                // Establish an actual second slot and return to it later.
                val initial = active(manager)
                manager.add(initial.gateway)
                val secondary = active(manager)
                val target = secondary.registry.active
                manager.switchTo(secondary.gateway,LEGACY_ACCOUNT_ID)
                val first = active(manager)
                login(first.gateway,99L)
                first.gateway.draftIdentityVerified.first { it }
                val notificationOwner = first.gateway.notificationOwner.first { it != null }!!
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("fixture cloud"))
                val draft = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture cloud" }
                val oldId = native.currentClientId
                val closeCount = native.requestsOf("close").size
                native.deferNextDraftWrite = true
                draft.edit("fixture unsent")
                // Even before the debounce/dispatch completes, switching must
                // keep the exact old App/editor and native lease alive.
                manager.pauseWhenUnhosted { true }
                assertSame(first.gateway,active(manager).gateway)
                assertEquals(closeCount,native.requestsOf("close").size)
                manager.switchTo(first.gateway,target)
                assertSame(first.gateway,active(manager).gateway)
                assertNotNull(active(manager).notice)
                assertEquals(LEGACY_ACCOUNT_ID,storage.load().active)
                assertEquals(oldId,native.currentClientId)
                assertEquals(closeCount,native.requestsOf("close").size)
                assertEquals(notificationOwner,first.gateway.notificationOwner.value)
                assertTrue(first.gateway.notificationOwnerCurrent(notificationOwner))
                assertTrue(draft.isCurrent())
                draft.state.first { it.text == "fixture unsent" }
                withTimeout(5_000) { while (native.pendingDraftWrite == null) delay(10) }
                assertEquals("fixture unsent",native.requestsOf("setChatDraftMessage").last().draftText())
                // A held native write and the same editor's newer text cannot
                // disappear on a switch or account creation.
                draft.edit("fixture final")
                draft.state.first { it.text == "fixture final" }
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertEquals(2,storage.load().slots.size)
                manager.switchTo(first.gateway,target)
                assertSame(first.gateway,active(manager).gateway)
                assertEquals(oldId,native.currentClientId)
                assertEquals(closeCount,native.requestsOf("close").size)
                assertEquals("fixture final",draft.state.value.text)
                native.answerDeferredDraft()
                withTimeout(8_000) {
                    draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture final" }
                }
                assertEquals("fixture final",native.requestsOf("setChatDraftMessage").last().draftText())
                assertEquals(2,native.requestsOf("setChatDraftMessage").size)
                assertTrue(native.requestsOf("setChatDraftMessage").all { it["@client_id"]!!.jsonPrimitive.int == oldId })
                manager.switchTo(first.gateway,target)
                val fresh = active(manager)
                assertNotSame(first.gateway,fresh.gateway)
                assertEquals(target,fresh.registry.active)
                assertEquals(target,storage.load().active)
                assertNotEquals(oldId,native.currentClientId)
                assertEquals(closeCount+1,native.requestsOf("close").size)
                assertFalse(draft.isCurrent())
                // Stale UI callbacks after the successful fence cannot put a
                // draft into the fresh account, even with equal numeric chat IDs.
                draft.edit("fixture stale")
                assertEquals(2,native.requestsOf("setChatDraftMessage").size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun acceptedSendClearAndAmbiguousDraftWriteMustSettleBeforeSwitch() = runBlocking {
        withTimeout(25_000) {
            val root = Files.createTempDirectory("kmp-account-clear-fence")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val manager = SerialAccountManager(DesktopAccountRegistry(legacy),native)
            try {
                val first = active(manager)
                login(first.gateway,99L)
                first.gateway.draftIdentityVerified.first { it }
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("fixture send"))
                val draft = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                val snapshot = draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture send" }
                native.deferNextDraftSend = true
                val send = async { draft.submit(snapshot.revision,snapshot.text) }
                withTimeout(5_000) { while (native.pendingDraftSend == null) delay(10) }
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertTrue(native.requestsOf("close").isEmpty())
                native.deferNextDraftWrite = true
                native.answerDeferredDraftSend()
                send.await()
                withTimeout(5_000) { while (native.pendingDraftWrite == null) delay(10) }
                assertNull(native.requestsOf("setChatDraftMessage").last().draftText())
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertTrue(native.requestsOf("close").isEmpty())
                assertTrue(draft.isCurrent())
                // A real native timeout after dispatch is ambiguous. Leave the
                // response held until the controller's existing eight-second
                // write timeout; do not lower or bypass that production guard.
                withTimeout(10_000) { draft.state.first { it.status == TextDraftStatus.Failed } }
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertTrue(native.requestsOf("close").isEmpty())
                // Late Ok applies the actual clear in this native fixture.
                // A fresh GetChat, not the stale callback, settles the proof.
                native.answerDeferredDraft()
                draft.retry()
                withTimeout(8_000) { draft.state.first { it.status == TextDraftStatus.Synced && it.text.isEmpty() } }
                assertEquals(1,native.requestsOf("setChatDraftMessage").size,"Fresh proof must not resend a late accepted clear")
                manager.add(first.gateway)
                assertNotSame(first.gateway,active(manager).gateway)
                assertEquals(1,native.requestsOf("close").size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun sameOwnerHoldRechecksClosedSyncedDraftWithoutReopenOrConnectionEvent() = runBlocking {
        withTimeout(20_000L) {
            val root = Files.createTempDirectory("kmp-account-draft-hold")
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val native = EngineTdFixture()
            val manager = SerialAccountManager(DesktopAccountRegistry(legacy),native)
            try {
                val first = active(manager)
                login(first.gateway,99L)
                first.gateway.draftIdentityVerified.first { it }
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("fixture saved cloud"))
                val draft = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture saved cloud" }
                // Closing an already-synced editor performs one refresh. Wait
                // for its native read so the next deferred read can only be the
                // automatic same-owner hold revalidation, not close/open.
                val beforeClose = native.requestsOf("getChat").size
                draft.close()
                withTimeout(5_000L) { while (native.requestsOf("getChat").size == beforeClose) delay(10) }
                assertFalse(draft.isCurrent())
                val oldProbe = first.gateway.draftOwnerRevision.value
                val oldEpoch = first.gateway.authEpoch.value
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                withTimeout(5_000L) { while (native.deferredGetMe == null || first.gateway.draftIdentityVerified.value) delay(10) }
                native.deferredGetChatIds += 42L
                native.answerDeferredGetMe()
                first.gateway.draftIdentityVerified.first { it }
                assertNotEquals(oldProbe,first.gateway.draftOwnerRevision.value)
                assertEquals(oldEpoch,first.gateway.authEpoch.value)
                native.awaitDeferredGetChat(42L)
                draft.state.first { it.status == TextDraftStatus.Loading }
                val oldClient = native.currentClientId
                // The proof is in flight: no false clean result and no native
                // retirement while it remains unresolved.
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertNotNull(active(manager).notice)
                assertEquals(oldClient,native.currentClientId)
                assertTrue(native.requestsOf("close").isEmpty())
                assertEquals("fixture saved cloud",draft.state.value.text)
                native.answerDeferredGetChat(42L)
                draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture saved cloud" }
                // No editor reopened, no Ready connection event emitted and
                // zero draft writes: proof alone restores the normal switch.
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                manager.add(first.gateway)
                assertNotSame(first.gateway,active(manager).gateway)
                assertNotEquals(oldClient,native.currentClientId)
                assertEquals(1,native.requestsOf("close").size)
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun historicalDraftHoldBlocksRetirementUntilNewestLocalTextSettlesButCleanHistoryCanSwitch() = runBlocking {
        withTimeout(25_000L) {
            val root = Files.createTempDirectory("kmp-account-historical-draft")
            val native = EngineTdFixture()
            val manager = SerialAccountManager(DesktopAccountRegistry(Files.createDirectory(root.resolve("tdlib"))),native)
            try {
                val first = active(manager)
                login(first.gateway,99L)
                first.gateway.draftIdentityVerified.first { it }
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("fixture cloud"))
                val draft = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture cloud" }
                val search = assertNotNull(first.gateway.openChatSearch(42L))
                val oldClient = native.currentClientId
                val oldProof = first.gateway.notificationOwner.first { it != null }!!
                native.deferNextDraftWrite = true
                draft.edit("first local")
                withTimeout(5_000L) { while (native.pendingDraftWrite == null) delay(10) }
                draft.edit("newest local")
                draft.state.first { it.text == "newest local" }
                assertTrue(draft.setHistoricalHold(true))
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertNotNull(active(manager).notice)
                assertEquals(oldClient,native.currentClientId)
                assertEquals(oldProof,first.gateway.notificationOwner.value)
                assertTrue(search.isCurrent())
                assertEquals("newest local",draft.state.value.text)
                assertTrue(native.requestsOf("close").isEmpty())
                // Leaving a historical window must not implicitly flush the draft.
                draft.close()
                withTimeout(5_000L) { while (draft.isCurrent()) delay(10) }
                native.answerDeferredDraft()
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertEquals(1,native.requestsOf("setChatDraftMessage").size)
                assertTrue(native.requestsOf("close").isEmpty())
                val resumed = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                resumed.state.first { it.status == TextDraftStatus.Synced && it.text == "newest local" }
                assertEquals(listOf("first local","newest local"),native.requestsOf("setChatDraftMessage").map { it.draftText() })
                assertTrue(resumed.setHistoricalHold(true))
                // A cloud update makes the historical cache stale but it was
                // already confirmed locally and no new local edit is pending.
                native.emitDraft(42L,tdPlainDraftFixture("newer cloud"))
                resumed.state.first { it.status == TextDraftStatus.Loading }
                assertEquals("newest local",resumed.state.value.text)
                manager.add(first.gateway)
                assertNotSame(first.gateway,active(manager).gateway)
                assertNotEquals(oldClient,native.currentClientId)
                assertEquals(2,native.requestsOf("setChatDraftMessage").size)
                assertEquals(1,native.requestsOf("close").size)
                assertFalse(resumed.isCurrent())
                assertFalse(search.isCurrent())
                val historicalCalls = native.requestsOf("getChatHistory").size
                assertFailsWith<com.beykus.beygram.kmp.search.ChatSearchOwnerChanged> { search.olderPage(100L) }
                assertEquals(historicalCalls,native.requestsOf("getChatHistory").size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

    @Test fun acceptedSendDuringHistoricalHoldDoesNotClearUntilLiveAndBlocksAccountSwitch() = runBlocking {
        withTimeout(25_000L) {
            val root = Files.createTempDirectory("kmp-account-historical-clear")
            val native = EngineTdFixture()
            val manager = SerialAccountManager(DesktopAccountRegistry(Files.createDirectory(root.resolve("tdlib"))),native)
            try {
                val first = active(manager)
                login(first.gateway,99L)
                first.gateway.draftIdentityVerified.first { it }
                native.draftMessages.value = mapOf(42L to tdPlainDraftFixture("fixture send"))
                val draft = assertNotNull(first.gateway.openTextDraft(42L,first.gateway.draftOwnerRevision.value))
                val snapshot = draft.state.first { it.status == TextDraftStatus.Synced && it.text == "fixture send" }
                native.deferNextDraftSend = true
                val sending = async { draft.submit(snapshot.revision,snapshot.text) }
                withTimeout(5_000L) { while (native.pendingDraftSend == null) delay(10) }
                assertTrue(draft.setHistoricalHold(true))
                native.answerDeferredDraftSend()
                sending.await()
                draft.state.first { it.text.isEmpty() }
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                assertTrue(native.requestsOf("close").isEmpty())
                assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                native.deferNextDraftWrite = true
                assertTrue(draft.setHistoricalHold(false))
                withTimeout(5_000L) { while (native.pendingDraftWrite == null) delay(10) }
                assertNull(native.requestsOf("setChatDraftMessage").single().draftText())
                manager.add(first.gateway)
                assertSame(first.gateway,active(manager).gateway)
                native.answerDeferredDraft()
                draft.state.first { it.status == TextDraftStatus.Synced && it.text.isEmpty() }
                manager.add(first.gateway)
                assertNotSame(first.gateway,active(manager).gateway)
                assertEquals(1,native.requestsOf("sendMessage").size)
                assertEquals(1,native.requestsOf("setChatDraftMessage").size)
                assertEquals(1,native.requestsOf("close").size)
            } finally { manager.shutdown(); native.finish(); root.toFile().deleteRecursively() }
        }
    }

}
