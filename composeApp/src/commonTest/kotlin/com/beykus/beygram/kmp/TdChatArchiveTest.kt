package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.*
import com.beykus.beygram.kmp.drafts.TextDraftStatus
import com.beykus.beygram.kmp.ghost.GhostModeController
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.UpdateNewChat
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class TdChatArchiveTest {
    @Test fun archiveProjectionUsesIndependentNativePositionsAndKeepsUntouchedFolder() {
        val projection = ChatListProjection()
        val main = FolderChatItem(42, "Main", order = 100L, folderPositions = mapOf(10 to FolderChatPosition(5L, false)))
        val archived = FolderChatItem(43, "Archive", archivePosition = FolderChatPosition(200L, true),
            folderPositions = mapOf(10 to FolderChatPosition(4L, false)))
        val hidden = FolderChatItem(44, "Hidden")
        val unrelated = FolderChatItem(45, "Other folder", folderPositions = mapOf(20 to FolderChatPosition(9L, false)))
        val items = listOf(main, archived, hidden, unrelated).associateBy { it.id }
        val before = projection.update(items, listOf(10, 20))
        assertEquals(listOf(42L), before.main.map { it.id })
        assertEquals(listOf(43L), before.archive.map { it.id })
        assertTrue(before.archive.single().isPinned)
        assertEquals(200L, before.archive.single().order)
        assertEquals(listOf(42L, 43L), before.folders.getValue(10).map { it.id })
        val moved = main.copy(order = 0L, archivePosition = FolderChatPosition(300L, false))
        val after = projection.update(items + (42L to moved), listOf(10, 20), setOf(42L))
        assertTrue(after.main.isEmpty())
        assertEquals(listOf(43L, 42L), after.archive.map { it.id }, "Archive pinned/order is independent")
        assertEquals(listOf(42L, 43L), after.folders.getValue(10).map { it.id })
        assertSame(before.folders.getValue(20), after.folders.getValue(20))
        projection.clear()
        assertTrue(projection.update(emptyMap(), emptyList()).archive.isEmpty())
    }

    @Test fun draftReceiptUpdatesCompleteArchiveAndFolderPositionsWithoutWritingDraft() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 44L)
                archiveFolderPositions[42L] = mapOf(10 to 900L)
                archiveFolderPositions[44L] = mapOf(10 to 800L)
            }
            val gateway = TdGateway("fixture-archive-draft-positions", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value && gateway.draftIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                native.emitArchiveFixtureFolder(10)
                awaitArchiveCondition { gateway.chatFolders.value.folders.any { it.id == 10 } }
                gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                val draft = assertNotNull(gateway.openTextDraft(42L, gateway.draftOwnerRevision.value))
                try {
                    awaitArchiveCondition { draft.state.value.status == TextDraftStatus.Synced }
                    val archive = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                    fun chatReads() = native.requestsOf("getChat").count { it["chat_id"]?.jsonPrimitive?.long == 42L }
                    val beforeMoveReads = chatReads()
                    val move = async { archive.setArchived(42L, true) }
                    awaitArchiveCondition { 42L in gateway.archivePendingMoves.value && native.requestsOf("addChatToList").size == 1 }
                    // Native updateChatDraftMessage supplies the full replacement positions.
                    // Deliberately no separate updateChatPosition/GetChat reconciliation.
                    native.archivedChatIds.value = listOf(42L)
                    native.archiveFolderPositions[42L] = mapOf(10 to 700L)
                    native.emitDraft(42L, tdPlainDraftFixture("Fixture remote draft"))
                    move.await().getOrThrow()
                    awaitArchiveCondition {
                        draft.state.value.text == "Fixture remote draft" &&
                            gateway.archivedChats.value.map { it.id } == listOf(42L) &&
                            gateway.activeChats.value.map { it.id } == listOf(44L, 42L)
                    }
                    assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                    assertTrue(gateway.archivePendingMoves.value.isEmpty())
                    assertEquals(beforeMoveReads, chatReads(),
                        "The complete draft position receipt, not a later reconciliation read, confirmed the move")
                    // The same complete position event removes Archive and restores Main.
                    native.archivedChatIds.value = emptyList()
                    native.emitDraft(42L, null)
                    awaitArchiveCondition { draft.state.value.text.isEmpty() && gateway.archivedChats.value.isEmpty() }
                    gateway.selectChatList(ChatListFilterTarget.Main).getOrThrow()
                    assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                    // A stale event received during identity hold cannot expose the
                    // draft or apply its misleading archive position after GetMe.
                    native.deferNextGetMe = true
                    native.emitAuth("authorizationStateReady")
                    awaitArchiveCondition { !gateway.archiveIdentityVerified.value &&
                        !gateway.draftIdentityVerified.value && native.deferredGetMe != null }
                    native.emitUpdate(buildJsonObject {
                        put("@type", "updateChatDraftMessage")
                        put("chat_id", 42L)
                        put("draft_message", tdPlainDraftFixture("Held stale draft"))
                        put("positions", buildJsonArray {
                            add(buildJsonObject {
                                put("@type", "chatPosition")
                                put("list", buildJsonObject { put("@type", "chatListArchive") })
                                put("order", 9_000L); put("is_pinned", false)
                            })
                        })
                    })
                    native.emitConnectionState("connectionStateConnecting")
                    awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Connecting }
                    assertTrue(gateway.archivedChats.value.isEmpty())
                    native.answerDeferredGetMe()
                    awaitArchiveCondition { gateway.archiveIdentityVerified.value && gateway.draftIdentityVerified.value }
                    assertFalse(draft.isCurrent())
                    val fresh = assertNotNull(gateway.openTextDraft(42L, gateway.draftOwnerRevision.value))
                    try {
                        awaitArchiveCondition { fresh.state.value.status == TextDraftStatus.Synced }
                        assertTrue(fresh.state.value.text.isEmpty())
                        assertTrue(gateway.archivedChats.value.isEmpty())
                    } finally { fresh.close() }
                    assertEquals(1, native.requestsOf("addChatToList").size)
                    assertTrue(native.requestsOf("setChatDraftMessage").isEmpty())
                    assertTrue(native.requestsOf("sendMessage").isEmpty())
                    assertTrue(native.requestsOf("viewMessages").isEmpty())
                } finally { draft.close() }
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun initialReadyDoesNotGrantArchiveBeforePositiveOwnerProbe() = runTest {
        withContext(Dispatchers.Default) { withTimeout(12_000) {
            val native = EngineTdFixture().apply {
                archivedChatIds.value = listOf(43L)
                deferNextGetMe = true
            }
            val gateway = TdGateway("fixture-archive-initial-owner", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { native.deferredGetMe != null }
                assertFalse(gateway.archiveIdentityVerified.value)
                assertNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                assertTrue(native.requestsOf("loadChats").none { archiveListKind(it) == "chatListArchive" })
                assertTrue(native.requestsOf("addChatToList").isEmpty())
                native.answerDeferredGetMe()
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                val session = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                session.loadMore().getOrThrow()
                assertEquals(listOf(43L), gateway.archivedChats.value.map { it.id })
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun archiveLoadsNativeListMovesOnlyOnPositionsAndKeepsFolderSelection() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                archivedChatIds.value = listOf(43L)
                chatProtected += 43L
                chatHistories[43] = mutableListOf(tdPhotoMessageJson(7, 43))
                archiveFolderPositions[42] = mapOf(10 to 900L)
                archiveFolderPositions[43] = mapOf(10 to 800L)
            }
            val gateway = TdGateway("fixture-chat-archive", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id })
                assertTrue(gateway.archivedChats.value.isEmpty(), "archive-only chat was not loaded from Main")
                val session = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                session.loadMore(25).getOrThrow()
                assertEquals(listOf(43L), gateway.archivedChats.value.map { it.id })
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id })
                assertTrue(native.requestsOf("loadChats").any {
                    archiveListKind(it) == "chatListArchive" && it["limit"]?.jsonPrimitive?.int == 25
                })
                assertTrue(native.requestsOf("getChats").any { archiveListKind(it) == "chatListArchive" })
                assertTrue(native.requestsOf("getChat").any { it["chat_id"]?.jsonPrimitive?.long == 43L })

                // Loading an archived protected chat is not permission to download its media.
                val photo = assertNotNull(gateway.history(43).single().media?.file)
                assertFalse(photo.canDownload)
                assertTrue(native.requestsOf("downloadFile").isEmpty())

                native.emitArchiveFixtureFolder(10)
                awaitArchiveCondition { gateway.chatFolders.value.folders.any { it.id == 10 } }
                gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                assertEquals(listOf(42L, 43L), gateway.activeChats.value.map { it.id })
                native.rejectArchiveMove = true
                assertTrue(session.setArchived(42, true).isFailure)
                assertTrue(gateway.archivePendingMoves.value.isEmpty(), "rejection releases the reservation")
                assertEquals(listOf(43L), gateway.archivedChats.value.map { it.id })
                native.rejectArchiveMove = false
                val archiveMove = async { session.setArchived(42, true) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 2 && 42L in gateway.archivePendingMoves.value }
                // Synthetic native has already answered Ok, but has not emitted positions.
                assertFalse(archiveMove.isCompleted)
                assertEquals(listOf(43L), gateway.archivedChats.value.map { it.id }, "RPC acknowledgement is not membership")
                assertTrue(session.setArchived(42, true).isFailure, "duplicate click while awaiting native positions")
                assertEquals(2, native.requestsOf("addChatToList").size)
                native.moveArchivePosition(42, true)
                archiveMove.await().getOrThrow()
                assertTrue(gateway.archivePendingMoves.value.isEmpty())
                awaitArchiveCondition { gateway.archivedChats.value.map { it.id }.toSet() == setOf(42L, 43L) }
                assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                assertEquals(listOf(42L, 43L), gateway.activeChats.value.map { it.id })
                assertTrue(session.setArchived(44, true).isFailure, "unknown chat cannot be moved")

                val restore = async { session.setArchived(43, false) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 3 && 43L in gateway.archivePendingMoves.value }
                assertTrue(gateway.archivedChats.value.any { it.id == 43L })
                assertFalse(restore.isCompleted)
                native.moveArchivePosition(43, false)
                restore.await().getOrThrow()
                awaitArchiveCondition { gateway.archivedChats.value.map { it.id } == listOf(42L) }
                gateway.selectChatList(ChatListFilterTarget.Main).getOrThrow()
                assertEquals(listOf(43L), gateway.activeChats.value.map { it.id })
                assertEquals(listOf("chatListArchive", "chatListArchive", "chatListMain"),
                    native.requestsOf("addChatToList").map(::archiveListKind))
                assertEquals(listOf(42L, 42L, 43L),
                    native.requestsOf("addChatToList").map { it.getValue("chat_id").jsonPrimitive.long })

                // Authoritative full positions on a new message can return a chat
                // without the app inventing a setting or dispatching a second move.
                native.archivedChatIds.value = emptyList()
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatLastMessage")
                    put("chat_id", 42L)
                    put("last_message", tdMessageBase(9, 42, tdTextContent("New native message")))
                    put("positions", native.chatJson(42).getValue("positions"))
                })
                awaitArchiveCondition { gateway.archivedChats.value.isEmpty() && gateway.activeChats.value.any { it.id == 42L } }
                assertEquals("New native message", gateway.activeChats.value.first { it.id == 42L }.lastMessage)
                assertEquals(3, native.requestsOf("addChatToList").size)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldIdentityDeniesOldMovesAndLateArchivePageCannotEnterNewOwner() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                archivedChatIds.value = listOf(43L)
                chatTitles[43] = "Old archive"
            }
            val gateway = TdGateway("fixture-chat-archive-owner", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                val oldRevision = gateway.archiveOwnerRevision.value
                val oldEpoch = gateway.authEpoch.value
                val session = assertNotNull(gateway.openArchiveSession(oldRevision))
                session.loadMore().getOrThrow()
                assertEquals(listOf(43L), gateway.archivedChats.value.map { it.id })

                native.archivedChatIds.value = listOf(43L, 44L)
                native.deferredGetChatIds += 44L
                val delayed = async { session.loadMore() }
                native.awaitDeferredGetChat(44)
                val stale = native.chatJson(44)
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitArchiveCondition { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                assertFalse(session.isCurrent())
                assertNull(gateway.openArchiveSession(oldRevision))
                assertTrue(session.setArchived(43, false).isFailure)
                assertTrue(session.loadMore().isFailure)
                assertTrue(native.requestsOf("addChatToList").isEmpty())
                // An update emitted while the account is unverified must not be
                // cached into a later account merely because its numeric id matches.
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateNewChat")
                    put("chat", stale)
                })
                native.emitArchiveFixtureFolder(99, "Held old owner folder")
                native.emitConnectionState("connectionStateReady")
                awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Ready }
                assertTrue(gateway.archivedChats.value.none { it.id == 44L })
                native.answerDeferredGetChat(44, stale)
                assertTrue(delayed.await().isFailure)
                assertTrue(gateway.archivedChats.value.none { it.id == 44L })

                native.archivedChatIds.value = listOf(46L)
                native.chatTitles[46] = "New owner archive"
                native.archiveNoMore = true
                native.answerDeferredGetMe()
                awaitArchiveCondition { gateway.authEpoch.value > oldEpoch && gateway.archiveIdentityVerified.value }
                // The verified owner may already have completed its proactive native page;
                // neither old row may survive, whether the new page has arrived or not.
                assertTrue(gateway.archivedChats.value.none { it.id == 43L || it.id == 44L })
                assertTrue(gateway.chatFolders.value.folders.none { it.id == 99 }, "held foreign owner folder metadata cannot be replayed")
                val fresh = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                fresh.loadMore().getOrThrow()
                assertEquals(listOf(46L), gateway.archivedChats.value.map { it.id })
                assertFalse(gateway.archiveLoadState.value.hasMore)
                assertTrue(gateway.archiveLoadState.value.loadedOnce)
                assertTrue(session.setArchived(46, false).isFailure)
                val freshMove = async { fresh.setArchived(46, false) }
                awaitArchiveCondition { 46L in gateway.archivePendingMoves.value && native.requestsOf("addChatToList").size == 1 }
                native.moveArchivePosition(46, false)
                freshMove.await().getOrThrow()
                assertEquals(46L, native.requestsOf("addChatToList").single().getValue("chat_id").jsonPrimitive.long)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun sameOwnerHoldReplaysLatestFoldersResumesInterruptedPageAndFallsBackOnlyIfDeleted() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatIds += 42L
                archiveFolderPositions[42] = mapOf(10 to 900L, 20 to 800L)
            }
            val gateway = TdGateway("fixture-archive-folder-hold", native, GhostModeController())
            fun folderLoads(folder: Int) = native.requestsOf("loadChats").count {
                it["chat_list"]?.jsonObject?.get("chat_folder_id")?.jsonPrimitive?.int == folder
            }
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                native.emitArchiveFixtureFolders(listOf(10 to "Old selected", 20 to "Other"))
                awaitArchiveCondition { gateway.chatFolders.value.folders.size == 2 &&
                    gateway.folderLoadStates.value[10]?.loadedOnce == true }
                gateway.selectChatList(ChatListFilterTarget.Folder(10)).getOrThrow()
                val epoch = gateway.authEpoch.value
                val music = gateway.telegramMusicGateway
                val oldMusic = if (music.supported) assertNotNull(music.currentIdentity()) else {
                    assertNull(music.currentIdentity())
                    null
                }
                native.archiveFolderPositions[44] = mapOf(10 to 700L)
                native.deferredGetChatIds += 44L
                val oldPage = async { gateway.loadMoreFolderChats(10, 25) }
                native.awaitDeferredGetChat(44)
                val beforeLoads = folderLoads(10)
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitArchiveCondition { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                assertNull(music.currentIdentity(), "same-owner hold retires music while folder metadata is held")
                native.emitArchiveFixtureFolders(listOf(10 to "Superseded rename", 20 to "Other"))
                native.emitArchiveFixtureFolders(listOf(10 to "Current rename", 20 to "Other", 30 to "New folder"))
                native.emitConnectionState("connectionStateReady")
                awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Ready }
                assertEquals("Old selected", gateway.chatFolders.value.folders.single { it.id == 10 }.title)
                native.answerDeferredGetMe()
                awaitArchiveCondition {
                    gateway.archiveIdentityVerified.value &&
                        gateway.chatFolders.value.folders.any { it.id == 10 && it.title == "Current rename" }
                }
                if (oldMusic != null) {
                    val restoredMusic = assertNotNull(music.currentIdentity())
                    assertEquals(oldMusic.owner, restoredMusic.owner)
                    assertEquals(oldMusic.epoch, restoredMusic.epoch)
                    assertTrue(restoredMusic.probe > oldMusic.probe)
                } else assertNull(music.currentIdentity())
                // The old response must not block or overwrite the resumed owner-bound page.
                awaitArchiveCondition { folderLoads(10) > beforeLoads && gateway.activeChats.value.any { it.id == 44L } &&
                    gateway.folderLoadStates.value[10]?.loading == false }
                native.answerDeferredGetChat(44)
                assertTrue(oldPage.await().isFailure)
                assertEquals(epoch, gateway.authEpoch.value)
                assertEquals(ChatListFilterTarget.Folder(10), gateway.activeChatList.value)
                assertEquals(listOf(10, 20, 30), gateway.chatFolders.value.folders.map { it.id })

                // A second same-owner hold removes the selected folder and
                // renames a survivor. The authoritative latest snapshot wins.
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitArchiveCondition { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                native.emitArchiveFixtureFolders(listOf(20 to "Renamed survivor", 30 to "New folder"))
                native.emitConnectionState("connectionStateConnecting")
                awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Connecting }
                native.answerDeferredGetMe()
                awaitArchiveCondition { gateway.archiveIdentityVerified.value &&
                    gateway.activeChatList.value == ChatListFilterTarget.Main &&
                    gateway.chatFolders.value.folders.map { it.id } == listOf(20, 30) }
                assertEquals("Renamed survivor", gateway.chatFolders.value.folders.first().title)
                assertTrue(10 !in gateway.folderLoadStates.value)
                assertEquals(epoch, gateway.authEpoch.value)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun heldMainToArchiveMoveRemainsReservedUntilFreshMembershipAndExplicitReadRetry() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply { chatIds += 42L }
            val gateway = TdGateway("fixture-archive-held-move", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                val old = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                val move = async { old.setArchived(42, true) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 1 && 42L in gateway.archivePendingMoves.value }
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitArchiveCondition { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                // Server actually moved the chat while identity was held.
                native.moveArchivePosition(42, true)
                native.emitConnectionState("connectionStateReady")
                awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Ready }
                native.deferredGetChatIds += 42L
                native.answerDeferredGetMe()
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                native.awaitDeferredGetChat(42)
                val current = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                assertTrue(42L in gateway.archivePendingMoves.value)
                assertTrue(current.setArchived(42, true).isFailure)
                assertTrue(current.setArchived(42, false).isFailure)
                assertEquals(1, native.requestsOf("addChatToList").size)
                assertTrue(gateway.archivedChats.value.none { it.id == 42L }, "no optimistic membership from held move")

                // Both bounded reads fail; keep reservation and expose explicit
                // read-only retry, never automatically send AddChatToList again.
                native.failGetChatIds += 42L
                native.answerDeferredGetChat(42, buildJsonObject {
                    put("@type", "error"); put("code", 500); put("message", "Fixture temporary failure")
                })
                awaitArchiveCondition { gateway.archiveReconciliationError.value && gateway.archiveLoadState.value.loadedOnce }
                assertTrue(42L in gateway.archivePendingMoves.value)
                assertTrue(current.setArchived(42, true).isFailure)
                assertEquals(1, native.requestsOf("addChatToList").size)
                native.failGetChatIds -= 42L
                current.retryPendingMoves().getOrThrow()
                awaitArchiveCondition { 42L !in gateway.archivePendingMoves.value &&
                    gateway.archivedChats.value.any { it.id == 42L } }
                assertFalse(gateway.archiveReconciliationError.value)
                assertTrue(gateway.activeChats.value.none { it.id == 42L })
                assertEquals(1, native.requestsOf("addChatToList").size)
                assertTrue(runCatching { move.await() }.getOrNull()?.isSuccess != true)

                val restore = async { current.setArchived(42, false) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 2 && 42L in gateway.archivePendingMoves.value }
                native.moveArchivePosition(42, false)
                restore.await().getOrThrow()
                assertEquals(2, native.requestsOf("addChatToList").size)
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun unknownOrderZeroAndCompletePositionsFenceDelayedFirstHydration() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                archivedChatIds.value = listOf(43L)
                archiveFolderPositions[43] = mapOf(10 to 700L)
                archiveFolderPositions[44] = mapOf(10 to 600L)
                deferredGetChatIds += 43L
            }
            val gateway = TdGateway("fixture-archive-unknown-position", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                val session = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                val oldPage = async { session.loadMore() }
                native.awaitDeferredGetChat(43)
                val stale43 = native.chatJson(43)
                native.archivedChatIds.value = emptyList()
                native.restoredArchiveChatIds.value = listOf(43L)
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatPosition")
                    put("chat_id", 43L)
                    put("position", buildJsonObject {
                        put("@type", "chatPosition")
                        put("list", buildJsonObject { put("@type", "chatListArchive") })
                        put("order", 0L)
                        put("is_pinned", false)
                    })
                })
                native.emitConnectionState("connectionStateReady")
                awaitArchiveCondition { gateway.connectionState.value == TdConnectionStatus.Ready }
                // Hold the required fresh read too: the stale archived snapshot must
                // never be published, even transiently while reconciliation is pending.
                native.deferredGetChatIds += 43L
                native.answerDeferredGetChat(43, stale43)
                oldPage.await().getOrThrow()
                native.awaitDeferredGetChat(43)
                assertTrue(gateway.archivedChats.value.none { it.id == 43L })
                assertTrue(gateway.activeChats.value.none { it.id == 43L })
                native.answerDeferredGetChat(43)
                awaitArchiveCondition { gateway.activeChats.value.any { it.id == 43L } }
                val restored = gateway.activeChats.value.single { it.id == 43L }
                assertFalse(restored.isArchived())
                assertEquals(700L, restored.folderPositions.getValue(10).order)
                assertEquals(2, native.requestsOf("getChat").count { it["chat_id"]?.jsonPrimitive?.long == 43L })

                // A complete position set on a last-message update is also
                // authoritative when the chat had not yet entered the cache.
                native.archivedChatIds.value = listOf(44L)
                native.deferredGetChatIds += 44L
                val second = async { session.loadMore() }
                native.awaitDeferredGetChat(44)
                val stale44 = native.chatJson(44)
                native.archivedChatIds.value = emptyList()
                native.restoredArchiveChatIds.value = listOf(43L, 44L)
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatLastMessage")
                    put("chat_id", 44L)
                    put("last_message", tdMessageBase(7, 44, tdTextContent("Current fixture")))
                    put("positions", native.chatJson(44).getValue("positions"))
                })
                awaitArchiveCondition { gateway.activeChats.value.any { it.id == 44L } }
                native.answerDeferredGetChat(44, stale44)
                second.await().getOrThrow()
                val current = gateway.activeChats.value.single { it.id == 44L }
                assertFalse(current.isArchived())
                assertEquals(600L, current.folderPositions.getValue(10).order)
                assertTrue(gateway.archivedChats.value.none { it.id == 43L || it.id == 44L })
                assertEquals(2, native.requestsOf("getChat").count { it["chat_id"]?.jsonPrimitive?.long == 44L })
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun delayedUpdateFromRetiredSourceCannotCommitIntoReplacementCache() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture().apply {
                archivedChatIds.value = listOf(43L, 46L)
                chatTitles[43] = "Retired source"
                chatTitles[46] = "Current source"
            }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val oldClient = TdClient.create(native, scope)
            val newClient = TdClient.create(native, scope)
            val released = CompletableDeferred<Unit>()
            val accepted = CompletableDeferred<Unit>()
            val owner = MutableStateFlow(oldClient)
            val epoch = MutableStateFlow(1L)
            val probe = MutableStateFlow(1L)
            // Real decoded TDLib Chat objects from distinct synthetic clients.
            val oldAccess = ArchiveAccess(
                current = { owner.value === oldClient && epoch.value == 1L && probe.value == 1L },
                dispatch = { oldClient.send(it) },
                // Deliberately suspend the old receipt after admission. The controller
                // must independently check its source at commit, not assume the callback did.
                acceptChat = { accepted.complete(Unit); released.await(); null },
            )
            val newAccess = ArchiveAccess(
                current = { owner.value === newClient && epoch.value == 2L && probe.value == 2L },
                dispatch = { newClient.send(it) },
                acceptChat = { null },
            )
            val controller = TdChatFoldersController(scope, accessProvider = { if (owner.value === oldClient) oldAccess else newAccess },
                publishDelayMs = 0)
            try {
                val oldChat: Chat = oldClient.send(GetChat(chatId = 43L))
                val newChat: Chat = newClient.send(GetChat(chatId = 46L))
                val routed = native.requestsOf("getChat").filter { it["chat_id"]?.jsonPrimitive?.long in listOf(43L, 46L) }
                assertEquals(2, routed.map { it["@client_id"]?.jsonPrimitive?.int }.toSet().size)
                val delayed = async { controller.handleUpdate(UpdateNewChat(chat = oldChat), oldAccess) }
                withTimeout(4_000) { accepted.await() }
                owner.value = newClient
                epoch.value = 2L
                probe.value = 2L
                controller.resetForIdentityChange()
                controller.handleUpdate(UpdateNewChat(chat = newChat), newAccess)
                awaitArchiveCondition { controller.archivedChats.value.map { it.id } == listOf(46L) }
                released.complete(Unit)
                delayed.await()
                assertEquals(listOf(46L), controller.archivedChats.value.map { it.id })
                assertEquals("Current source", controller.archivedChats.value.single().title)
                assertTrue(controller.activeChats.value.isEmpty())
            } finally {
                released.complete(Unit)
                try { oldClient.close() } finally {
                    try { newClient.close() } finally { scope.cancel(); native.finish() }
                }
            }
        } }
    }

    @Test fun acknowledgedMoveWithoutPositionsTimesOutAndReconcilesBeforeAnotherMove() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply { chatIds += 42L }
            val gateway = TdGateway("fixture-archive-move-reconcile", native, GhostModeController())
            try {
                loginEngineGatewayToReady(gateway)
                awaitArchiveCondition { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                val session = assertNotNull(gateway.openArchiveSession(gateway.archiveOwnerRevision.value))
                val reads = native.requestsOf("getChat").size

                // Ok alone with unchanged native Chat is a failed confirmation.
                val absentUpdate = async { session.setArchived(42L, true) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 1 && 42L in gateway.archivePendingMoves.value }
                assertTrue(session.setArchived(42L, true).isFailure)
                assertEquals(1, native.requestsOf("addChatToList").size)
                assertTrue(absentUpdate.await().isFailure)
                assertTrue(gateway.archivePendingMoves.value.isEmpty())
                assertEquals(reads + 1, native.requestsOf("getChat").size)
                assertEquals(listOf(42L), gateway.activeChats.value.map { it.id })
                assertTrue(gateway.archivedChats.value.isEmpty())

                // If TDLib's actual GetChat reflects the move but the position
                // event was missing, the bounded reconciliation may confirm it.
                val moved = async { session.setArchived(42L, true) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 2 && 42L in gateway.archivePendingMoves.value }
                native.archivedChatIds.value = listOf(42L) // actual fixture state; no update emitted
                moved.await().getOrThrow()
                assertEquals(reads + 2, native.requestsOf("getChat").size)
                assertEquals(listOf(42L), gateway.archivedChats.value.map { it.id })
                assertTrue(gateway.activeChats.value.isEmpty())

                // Leaving the initiating view must not free a still-pending move.
                val view = async { session.setArchived(42L, false) }
                awaitArchiveCondition { native.requestsOf("addChatToList").size == 3 && 42L in gateway.archivePendingMoves.value }
                view.cancelAndJoin()
                assertTrue(42L in gateway.archivePendingMoves.value)
                assertTrue(session.setArchived(42L, false).isFailure)
                assertEquals(3, native.requestsOf("addChatToList").size)
                native.moveArchivePosition(42L, false)
                awaitArchiveCondition { gateway.archivePendingMoves.value.isEmpty() && gateway.activeChats.value.any { it.id == 42L } }
                assertTrue(gateway.archivedChats.value.isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

}

private fun archiveListKind(request: JsonObject): String? =
    (request["chat_list"] as? JsonObject)?.get("@type")?.jsonPrimitive?.content

private suspend fun awaitArchiveCondition(condition: () -> Boolean) = withTimeout(4_000) {
    while (!condition()) delay(10)
}
