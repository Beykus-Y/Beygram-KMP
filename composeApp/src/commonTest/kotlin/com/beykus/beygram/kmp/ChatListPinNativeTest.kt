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

class ChatListPinNativeTest {
    private suspend fun awaitPin(condition: () -> Boolean) = withTimeout(5_000) {
        while (!condition()) delay(10)
    }

    @Test fun exactMainAndFolderPinUsesAuthoritativePositionsAndRejectsStaleActions() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val native = EngineTdFixture().apply {
                chatIds += listOf(42L, 44L)
                archivedChatIds.value = listOf(43L)
                archiveFolderPositions[42L] = mapOf(10 to 900L)
                archiveFolderPositions[44L] = mapOf(10 to 800L)
                autoChatPinOnRequest = true
            }
            val gateway = TdGateway("fixture-chat-list-pin", native, GhostModeController())
            val main = ChatListFilterTarget.Main
            val folder = ChatListFilterTarget.Folder(10)
            try {
                loginEngineGatewayToReady(gateway)
                awaitPin { gateway.archiveIdentityVerified.value }
                gateway.loadMoreMainChats(50).getOrThrow()
                assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                val owner = gateway.archiveOwnerRevision.value
                suspend fun pin(target: ChatListFilterTarget, id: Long, expected: Boolean) =
                    gateway.setChatListPinned(owner, target, id, expected) { true }
                fun writes() = native.requestsOf("toggleChatIsPinned")
                assertTrue(pin(main, 43L, false).isFailure, "Non-member Archive chat cannot be pinned in Main")
                assertTrue(pin(main, 42L, true).isFailure, "Wrong menu baseline")
                assertTrue(writes().isEmpty())

                pin(main, 44L, false).getOrThrow()
                assertEquals(listOf(44L, 42L), gateway.activeChats.value.map { it.id })
                assertTrue(gateway.activeChats.value.first().isPinned)

                native.emitArchiveFixtureFolder(10)
                awaitPin { gateway.chatFolders.value.folders.any { it.id == 10 } }
                gateway.selectChatList(folder).getOrThrow()
                assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                assertFalse(gateway.activeChats.value.any { it.isPinned }, "Main pin is independent")
                pin(folder, 44L, false).getOrThrow()
                assertEquals(listOf(44L, 42L), gateway.activeChats.value.map { it.id })
                assertTrue(gateway.activeChats.value.first().isPinned)
                pin(folder, 44L, true).getOrThrow()
                assertEquals(listOf(42L, 44L), gateway.activeChats.value.map { it.id })
                assertFalse(gateway.activeChats.value.any { it.isPinned })
                gateway.selectChatList(main).getOrThrow()
                assertTrue(gateway.activeChats.value.first { it.id == 44L }.isPinned)
                assertEquals(listOf("chatListMain", "chatListFolder", "chatListFolder"),
                    writes().map { it.getValue("chat_list").jsonObject.getValue("@type").jsonPrimitive.content })
                assertEquals(listOf(true, true, false), writes().map { it["is_pinned"]?.jsonPrimitive?.boolean ?: false })
                assertTrue(writes()[0].getValue("is_pinned").jsonPrimitive.boolean)
                assertTrue(writes()[1].getValue("is_pinned").jsonPrimitive.boolean)
                // Generated ToggleChatIsPinned.isPinned defaults false and the
                // pinned TdJson has encodeDefaults=false: unpin omits the key.
                assertNull(writes()[2]["is_pinned"], "Folder unpin uses the native false default")
                assertTrue(writes().drop(1).all { it.getValue("chat_list").jsonObject.getValue("chat_folder_id").jsonPrimitive.int == 10 })

                // Ok without changed native positions is not permission to
                // fabricate a pin or silently send the mutation again.
                native.autoChatPinOnRequest = false
                assertTrue(pin(main, 42L, false).isFailure)
                assertFalse(gateway.activeChats.value.first { it.id == 42L }.isPinned)
                assertEquals(4, writes().size)
                native.rejectChatPin = true
                assertTrue(pin(main, 42L, false).isFailure)
                assertEquals(5, writes().size)
                native.rejectChatPin = false
                native.autoChatPinOnRequest = true

                // Held fresh GetChat plus a list leave-and-return retires
                // the operation even if the numeric target is equal again.
                native.deferredGetChatIds += 42L
                val delayed = async { pin(main, 42L, false) }
                native.awaitDeferredGetChat(42L)
                assertTrue(42L in gateway.chatListPinPending.value)
                assertTrue(pin(main, 42L, false).isFailure, "Duplicate pending request")
                gateway.selectChatList(folder).getOrThrow()
                gateway.selectChatList(main).getOrThrow()
                native.answerDeferredGetChat(42L)
                assertTrue(delayed.await().isFailure)
                assertEquals(5, writes().size)

                // A native changed position after the fresh RPC was requested
                // wins its captured old response; no stale pin write follows.
                native.deferredGetChatIds += 42L
                val stale = native.chatJson(42L)
                val staleRead = async { pin(main, 42L, false) }
                native.awaitDeferredGetChat(42L)
                native.setFixtureChatPinned(42L, null, true)
                awaitPin { gateway.activeChats.value.any { it.id == 42L && it.isPinned } }
                native.answerDeferredGetChat(42L, stale)
                assertTrue(staleRead.await().isFailure)
                assertEquals(5, writes().size)
                assertTrue(gateway.activeChats.value.any { it.id == 42L && it.isPinned })

                // Same-client Ready hold retires the captured owner proof.
                native.deferredGetChatIds += 42L
                val held = async { runCatching { pin(main, 42L, true).getOrThrow() } }
                native.awaitDeferredGetChat(42L)
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                awaitPin { native.deferredGetMe != null && !gateway.archiveIdentityVerified.value }
                native.answerDeferredGetChat(42L)
                assertTrue(held.await().isFailure)
                native.answerDeferredGetMe()
                awaitPin { gateway.archiveIdentityVerified.value }
                assertTrue(pin(main, 42L, true).isFailure, "Old proof cannot issue a mutation even for same owner")
                assertEquals(5, writes().size)
                assertTrue(gateway.chatListPinPending.value.isEmpty())
                gateway.selectChatList(main).getOrThrow()
                gateway.setChatListPinned(gateway.archiveOwnerRevision.value, main, 44L, true) { true }.getOrThrow()
                assertFalse(gateway.activeChats.value.first { it.id == 44L }.isPinned)
                assertEquals(6, writes().size)
                assertEquals("chatListMain", writes().last().getValue("chat_list").jsonObject.getValue("@type").jsonPrimitive.content)
                assertNull(writes().last()["is_pinned"], "Main unpin uses the native false default")
                assertFalse(writes().last()["is_pinned"]?.jsonPrimitive?.boolean ?: false)
                assertTrue(native.requestsOf("addChatToList").isEmpty())
                assertTrue(native.requestsOf("sendMessage").isEmpty())
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
