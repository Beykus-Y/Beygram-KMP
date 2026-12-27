package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.search.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import kotlin.test.*

class GlobalMessageNavigationNativeTest {
    @Test fun publishedSelectionRetiresAcrossQueryChangesAndUnknownChat() {
        val session = GlobalSearchSessionState("needle")
        val chat = GlobalSearchChatItem(42, "Native target")
        val hit = GlobalSearchMessageHit(42, 20, "needle")
        session.messageChats = mapOf(42L to chat)
        session.messageHits = listOf(hit, GlobalSearchMessageHit(43, 20, "unverified"))
        session.publishedMessageVersion = session.messageRequestVersion
        val selection = assertNotNull(session.selectMessage(42, 20))
        assertTrue(session.isCurrent(selection))
        assertNull(session.selectMessage(43, 20))
        assertNull(session.selectMessage(42, 0))
        session.invalidateMessageRows()
        session.query = "other"
        session.invalidateMessageRows()
        session.query = "needle"
        assertFalse(session.isCurrent(selection))
        session.messageChats = mapOf(42L to chat)
        session.messageHits = listOf(hit)
        assertNull(session.selectMessage(42, 20), "unpublished stale page cannot authorize navigation")
        session.publishedMessageVersion = session.messageRequestVersion
        assertNotNull(session.selectMessage(42, 20))
        assertFalse(session.isCurrent(selection))
    }

    @Test fun exactGlobalNativeContextDeniesForeignProtectedTimedAndStaleHitsWithoutMediaOrMemory() = runTest {
        withContext(Dispatchers.Default) { withTimeout(25_000) {
            val native = EngineTdFixture().apply {
                chatTitles[42] = "Native target"
                val target = tdMessageBase(20, 42, tdTextContent("global needle"))
                chatHistories[42] = mutableListOf(tdMessageBase(19, 42, tdTextContent("neighbor")), target,
                    tdVoiceMessageJson(21, 42), tdMessageBase(22, 43, tdTextContent("foreign")),
                    JsonObject(tdMessageBase(23, 42, tdTextContent("timed")) + ("auto_delete_in" to JsonPrimitive(1.0))))
                musicSearchPages["global needle" to ""] = EngineTdFixture.MusicSearchFixturePage(listOf(target))
                chatProtected += 43L
                chatSecret += 44L
                chatAutoDelete[45L] = 60
                for (id in 43L..45L) chatHistories[id] = mutableListOf(tdMessageBase(20, id, tdTextContent("unavailable")))
            }
            val gateway = TdGateway("fixture-global-message", native,
                GhostModeController(GhostModeConfig(preserveDeletedMessages = true)))
            try {
                loginEngineGatewayToReady(gateway)
                gateway.verifiedDocumentOwner.first { it != null }
                val probe = gateway.chatSearchOwnerRevision.value
                val result = gateway.searchGlobalMessages("global needle").getOrThrow()
                assertEquals(listOf(42L to 20L), result.messages.map { it.chatId to it.messageId })
                assertEquals("Native target", result.chats.getValue(42).title)
                val route = assertNotNull(gateway.openGlobalMessageSearch(42, probe))
                val window = assertNotNull(route.window(20))
                assertEquals(listOf(19L, 20L, 21L), window.page.rows.map { it.id })
                assertTrue(window.page.rows.all { it.media == null })
                assertTrue(route.isWindowCurrent(window))
                assertTrue(route.olderPage(20).rows.all { it.media == null })
                assertNull(assertNotNull(route.refreshRow(21)).media)
                val history = native.requestsOf("getChatHistory").first()
                assertEquals(42L, history.getValue("chat_id").jsonPrimitive.long)
                assertEquals(20L, history.getValue("from_message_id").jsonPrimitive.long)
                assertEquals(-15, history.getValue("offset").jsonPrimitive.int)
                assertEquals(40, history.getValue("limit").jsonPrimitive.int)
                assertNull(route.window(22), "foreign exact GetMessage cannot become the target")
                assertNull(route.window(23), "timer-bearing target is not a global read grant")
                assertNull(route.window(999))
                for (id in 43L..45L) {
                    assertNull(assertNotNull(gateway.openGlobalMessageSearch(id, probe)).window(20))
                }

                // Re-read and delete the prepared target. The cached window is
                // invalid, even if a different selected chat missed its UI event.
                val fresh = assertNotNull(route.window(20))
                native.removeHistoryMessage(42, 20)
                native.emitUpdate(buildJsonObject {
                    put("@type", "updateDeleteMessages"); put("chat_id", 42L)
                    put("message_ids", buildJsonArray { add(20L) })
                    put("is_permanent", true); put("from_cache", false)
                })
                native.emitConnectionState("connectionStateConnecting")
                gateway.connectionState.first { it == TdConnectionStatus.Connecting }
                assertFalse(route.isWindowCurrent(fresh))
                // No Ghost retention was created by the global read-only page.
                assertTrue(gateway.history(42).none { it.id == 20L })

                native.deferNextContextHistory = true
                val held = async { runCatching { route.window(19) } }
                withTimeout(4_000) { while (native.deferredContextHistory == null) delay(10) }
                val epoch = gateway.authEpoch.value
                native.selfUserId = 101L
                native.deferNextGetMe = true
                native.emitAuth("authorizationStateReady")
                withTimeout(4_000) { while (native.deferredGetMe == null || route.isCurrent()) delay(10) }
                native.answerDeferredContextHistory()
                assertTrue(held.await().isFailure)
                native.answerDeferredGetMe()
                gateway.authEpoch.first { it > epoch }
                gateway.verifiedDocumentOwner.first { it == 101L }
                assertNull(gateway.openGlobalMessageSearch(42, probe))
                assertFalse(route.isCurrent())
                for (rpc in listOf("viewMessages", "openMessageContent", "downloadFile", "sendMessage", "setChatDraftMessage", "openChat"))
                    assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected global read-only RPC: $rpc")
            } finally { gateway.shutdown(); native.finish() }
        } }
    }
}
