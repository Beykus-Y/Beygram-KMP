package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.folders.ChatListFilterTarget
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class ChatListUnreadNativeTest {
    private suspend fun awaitRow(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test fun explicitMarkerIsGlobalNativeStateNeverReadReceiptOrFakeCount() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 44L, 45L, 46L)
                archivedChatIds.value = listOf(43L)
                archiveFolderPositions[42L] = mapOf(10 to 900L)
                archiveFolderPositions[44L] = mapOf(10 to 800L)
                chatMarkedUnread.value = setOf(42L)
                chatUnreadCounts[45L] = 3
                autoMarkUnreadOnRequest = true
                emitMarkUnreadUpdate = false
            }
            val gateway = TdGateway("fixture-chat-list-unread", native, GhostModeController())
            val main = ChatListFilterTarget.Main
            val folder = ChatListFilterTarget.Folder(10)
            try {
                loginEngineGatewayToReady(gateway)
                awaitRow { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                val owner = gateway.archiveOwnerRevision.value
                suspend fun mark(target: ChatListFilterTarget, id: Long, current: () -> Boolean = { true }) =
                    gateway.markChatListUnread(owner, target, id, current)
                fun writes() = native.requestsOf("toggleChatIsMarkedAsUnread")
                fun marker(id: Long) = gateway.activeChats.value.first { it.id == id }.isMarkedAsUnread
                assertTrue(marker(42L), "Hydration must preserve native marker")
                assertEquals(0, gateway.activeChats.value.first { it.id == 42L }.unreadCount)
                assertTrue(mark(main, 42L).isFailure)
                assertTrue(mark(main, 45L).isFailure, "Unread message count has precedence")
                assertTrue(mark(main, 43L).isFailure, "No action from Archive")
                assertTrue(mark(main, 44L) { false }.isFailure, "Stale UI callback")
                assertTrue(writes().isEmpty())

                mark(main, 44L).getOrThrow()
                assertTrue(marker(44L), "Fresh GetChat must confirm, even without Update")
                assertEquals(0, gateway.activeChats.value.first { it.id == 44L }.unreadCount)
                assertEquals(44L, writes().single().getValue("chat_id").jsonPrimitive.long)
                assertTrue(writes().single().getValue("is_marked_as_unread").jsonPrimitive.boolean)
                assertTrue(mark(main, 44L).isFailure)
                assertEquals(1, writes().size)

                native.emitArchiveFixtureFolder(10)
                awaitRow { gateway.chatFolders.value.folders.any { it.id == 10 } }
                gateway.selectChatList(folder).getOrThrow()
                assertTrue(marker(44L), "Manual marker belongs to chat across native lists")
                native.setFixtureMarkedUnread(44L, false)
                awaitRow { !marker(44L) }
                native.emitMarkUnreadUpdate = true
                mark(folder, 44L).getOrThrow()
                assertTrue(marker(44L))
                gateway.selectChatList(main).getOrThrow()
                assertTrue(marker(44L))
                assertEquals(2, writes().size)

                native.autoMarkUnreadOnRequest = false
                assertTrue(mark(main, 46L).isFailure, "Acknowledgement without confirmed marker is not success")
                assertFalse(marker(46L))
                assertEquals(3, writes().size)
                native.rejectMarkUnread = true
                assertTrue(mark(main, 46L).isFailure)
                assertFalse(marker(46L))
                assertEquals(4, writes().size)
                native.rejectMarkUnread = false
                native.autoMarkUnreadOnRequest = true

                native.deferredGetChatIds += 46L
                val delayed = async { mark(main, 46L) }
                native.awaitDeferredGetChat(46L)
                assertTrue(46L in gateway.chatListUnreadPending.value)
                assertTrue(mark(main, 46L).isFailure, "No concurrent duplicate")
                gateway.selectChatList(folder).getOrThrow()
                gateway.selectChatList(main).getOrThrow()
                native.answerDeferredGetChat(46L)
                assertTrue(delayed.await().isFailure)
                assertEquals(4, writes().size)

                val stale = native.chatJson(46L)
                native.deferredGetChatIds += 46L
                val staleRead = async { mark(main, 46L) }
                native.awaitDeferredGetChat(46L)
                native.setFixtureMarkedUnread(46L, true)
                awaitRow { marker(46L) }
                native.answerDeferredGetChat(46L, stale)
                assertTrue(staleRead.await().isFailure, "New marker wins old response")
                assertTrue(marker(46L))
                assertEquals(4, writes().size)
                native.setFixtureMarkedUnread(46L, false)
                awaitRow { !marker(46L) }

                native.deferredGetChatIds += 46L
                val held = async { runCatching { mark(main, 46L).getOrThrow() } }
                native.awaitDeferredGetChat(46L)
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitRow { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                native.answerDeferredGetChat(46L)
                assertTrue(held.await().isFailure)
                native.answerDeferredGetMe()
                awaitRow { gateway.archiveIdentityVerified.value }
                assertTrue(mark(main, 46L).isFailure, "Same-owner old proof is retired")
                assertEquals(4, writes().size)
                assertTrue(gateway.chatListUnreadPending.value.isEmpty())
                assertEquals(emptyList(), native.requestsOf("viewMessages"))
                assertEquals(emptyList(), native.requestsOf("openChat"))
                assertEquals(emptyList(), native.requestsOf("sendMessage"))
                assertEquals(emptyList(), native.requestsOf("addChatToList"))
            } finally { gateway.shutdown(); native.finish() }
        } }
    }

    @Test fun markerReadbackIsIndependentOfUnrelatedRowsAndPositiveNativeUpdateSurvivesReadFailure() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 44L, 46L, 47L, 48L)
                autoMarkUnreadOnRequest = true
                emitMarkUnreadUpdate = false
                deferMarkUnreadReadback = true
            }
            val gateway = TdGateway("fixture-chat-list-unread-marker-receipts", native, GhostModeController())
            val main = ChatListFilterTarget.Main
            try {
                loginEngineGatewayToReady(gateway)
                awaitRow { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                val owner = gateway.archiveOwnerRevision.value
                suspend fun mark(id: Long) = gateway.markChatListUnread(owner, main, id) { true }
                fun row(id: Long) = gateway.activeChats.value.first { it.id == id }
                fun setTitle(id: Long, title: String) {
                    native.chatTitles[id] = title
                    native.emitUpdate(buildJsonObject {
                        put("@type", "updateChatTitle")
                        put("chat_id", id)
                        put("title", title)
                    })
                }
                fun writes() = native.requestsOf("toggleChatIsMarkedAsUnread")

                // Authoritative true from the post-write GetChat; its title
                // and count are stale by delivery, but its independent marker is not.
                val titleAndCount = async { mark(42L) }
                native.awaitDeferredGetChat(42L)
                val oldRow = native.chatJson(42L)
                assertTrue(oldRow.getValue("is_marked_as_unread").jsonPrimitive.boolean)
                setTitle(42L, "New title while native marker readback waits")
                native.chatUnreadCounts[42L] = 3
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateChatReadInbox")
                    put("chat_id", 42L)
                    put("last_read_inbox_message_id", 0L)
                    put("unread_count", 3)
                })
                awaitRow { row(42L).title.startsWith("New title") && row(42L).unreadCount == 3 }
                assertFalse(row(42L).isMarkedAsUnread)
                native.answerDeferredGetChat(42L, oldRow)
                titleAndCount.await().getOrThrow()
                assertTrue(row(42L).isMarkedAsUnread)
                assertEquals(3, row(42L).unreadCount)
                assertEquals("New title while native marker readback waits", row(42L).title)
                assertEquals(1, writes().size)

                // Positive native Update is new evidence after the exact
                // dispatch, even if its concurrent readback returns an error.
                native.autoMarkUnreadOnRequest = false
                val errorRead = async { mark(44L) }
                native.awaitDeferredGetChat(44L)
                native.setFixtureMarkedUnread(44L, true)
                awaitRow { row(44L).isMarkedAsUnread }
                // A newer authoritative full refresh agreeing with the Update
                // must retain its positive proof, not promote a pre-dispatch one.
                native.chatTitles[44L] = "Full refresh agrees with positive Update"
                native.emitChatPhoto(44L)
                awaitRow { row(44L).title == "Full refresh agrees with positive Update" }
                native.answerDeferredGetChat(44L, buildJsonObject {
                    put("@type", "error")
                    put("code", 500)
                    put("message", "Fixture post-write readback failed")
                })
                errorRead.await().getOrThrow()
                assertTrue(row(44L).isMarkedAsUnread)
                assertEquals(2, writes().size)

                // Positive native Update emitted during the mutation itself,
                // before the post-write GetChat. Hold that GetChat until its
                // real bounded timeout. No additional write is needed.
                native.autoMarkUnreadOnRequest = true
                native.emitMarkUnreadUpdate = true
                val timeoutRead = async { mark(46L) }
                native.awaitDeferredGetChat(46L)
                val delayedPositive = native.chatJson(46L)
                awaitRow { row(46L).isMarkedAsUnread }
                timeoutRead.await().getOrThrow()
                assertTrue(row(46L).isMarkedAsUnread)
                assertEquals(3, writes().size)
                native.setFixtureMarkedUnread(46L, false)
                awaitRow { !row(46L).isMarkedAsUnread }
                // A reply to a canceled readback must not resurrect the marker.
                native.answerDeferredGetChat(46L, delayedPositive)

                // A newer explicit false marker Update fences even an old true
                // readback when the cached value was already false.
                native.emitMarkUnreadUpdate = false
                val oldPositive = async { mark(47L) }
                native.awaitDeferredGetChat(47L)
                val stalePositive = native.chatJson(47L)
                assertTrue(stalePositive.getValue("is_marked_as_unread").jsonPrimitive.boolean)
                native.setFixtureMarkedUnread(47L, false)
                setTitle(47L, "Marker update processed")
                awaitRow { row(47L).title == "Marker update processed" }
                native.answerDeferredGetChat(47L, stalePositive)
                assertTrue(oldPositive.await().isFailure)
                assertFalse(row(47L).isMarkedAsUnread)
                assertFalse(row(46L).isMarkedAsUnread)
                assertEquals(4, writes().size)

                // No explicit marker Update: an accepted full GetChat received
                // later (triggered by UpdateChatPhoto) observes false, equal
                // to the cached marker. It still fences the older positive readback.
                val outdatedReadback = async { mark(48L) }
                native.awaitDeferredGetChat(48L)
                val olderPositive = native.chatJson(48L)
                assertTrue(olderPositive.getValue("is_marked_as_unread").jsonPrimitive.boolean)
                assertFalse(row(48L).isMarkedAsUnread)
                native.setFixtureMarkedUnread(48L, false, emitMarker = false)
                native.chatTitles[48L] = "Authoritative full refresh sees false"
                native.emitChatPhoto(48L)
                // No UpdateChatTitle was emitted: the title proves actual
                // acceptance of a different native full snapshot before the
                // original held response is delivered.
                awaitRow { row(48L).title == "Authoritative full refresh sees false" }
                assertFalse(row(48L).isMarkedAsUnread)
                native.answerDeferredGetChat(48L, olderPositive)
                assertTrue(outdatedReadback.await().isFailure)
                assertFalse(row(48L).isMarkedAsUnread)
                assertEquals("Authoritative full refresh sees false", row(48L).title)
                assertEquals(5, writes().size)
                assertTrue(gateway.chatListUnreadPending.value.isEmpty())
                assertEquals(emptyList(), native.requestsOf("viewMessages"))
                assertEquals(emptyList(), native.requestsOf("openChat"))
                assertEquals(emptyList(), native.requestsOf("sendMessage"))
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
