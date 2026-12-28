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
}
