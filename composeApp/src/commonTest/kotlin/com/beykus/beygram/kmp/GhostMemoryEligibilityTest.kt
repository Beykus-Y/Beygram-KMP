package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GhostMemoryEligibilityTest {
    private val config = GhostModeConfig(preserveDeletedMessages = true, preserveEditedMessages = true)

    private fun text(id: Long, chat: Long, body: String, extra: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap()) =
        JsonObject(tdMessageBase(id, chat, tdTextContent(body)) + extra)

    // Synchronize through the real serialized update collector, not an arbitrary sleep.
    private suspend fun barrier(fixture: EngineTdFixture, gateway: TdGateway) {
        val next = if (gateway.connectionState.value == TdConnectionStatus.Ready)
            TdConnectionStatus.Connecting else TdConnectionStatus.Ready
        fixture.emitConnectionState(if (next == TdConnectionStatus.Ready) "connectionStateReady" else "connectionStateConnecting")
        withTimeout(3_000) { gateway.connectionState.first { it == next } }
    }

    @Test fun noArchiveWhenChatOrMessageCannotBeKept() = runTest {
        withContext(Dispatchers.Default) { withTimeout(30_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-memory-eligibility", fixture, GhostModeController(config))
            try {
                loginEngineGatewayToReady(gateway)
                val receiver = buildJsonObject { put("@type", "messageSenderUser"); put("user_id", 9L) }
                val cases: List<Pair<Long, Map<String, kotlinx.serialization.json.JsonElement>>> = listOf(
                    42L to emptyMap(),
                    43L to emptyMap(),
                    44L to emptyMap(),
                    45L to emptyMap(),
                    46L to mapOf("can_be_saved" to JsonPrimitive(false)),
                    47L to mapOf("receiver_id" to receiver),
                )
                fixture.chatProtected += 42L
                fixture.chatSecret += 43L
                fixture.chatAutoDelete[44L] = 60
                fixture.failGetChatIds += 45L
                for ((chat, extra) in cases) {
                    val original = text(7, chat, "original fixture", extra)
                    fixture.chatHistories[chat] = mutableListOf(original)
                    fixture.emitNewMessage(original)
                    barrier(fixture, gateway)
                    assertEquals("original fixture", gateway.history(chat).single().body)

                    val edited = text(7, chat, "edited fixture", extra)
                    fixture.chatHistories[chat] = mutableListOf(edited)
                    fixture.emitContent(chat, 7, "edited fixture")
                    fixture.emitEdited(chat, 7)
                    barrier(fixture, gateway)
                    val current = gateway.history(chat).single()
                    assertEquals("edited fixture", current.body)
                    assertFalse(current.edited, "chat $chat")
                    assertNull(current.originalBody, "chat $chat")

                    fixture.removeHistoryMessage(chat, 7)
                    fixture.emitDelete(chat, listOf(7))
                    barrier(fixture, gateway)
                    assertTrue(gateway.history(chat).isEmpty(), "chat $chat must not retain deleted text")
                }
                // Messages received before any authoritative chat metadata are also excluded.
                fixture.emitNewMessage(text(8, 48, "unknown chat"))
                fixture.emitDelete(48, listOf(8))
                barrier(fixture, gateway)
                assertTrue(gateway.history(48).isEmpty())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun nonPermanentRemovalCannotRepopulateArchiveFromStaleHistory() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-memory-access-loss", fixture, GhostModeController(config))
            try {
                loginEngineGatewayToReady(gateway)
                fixture.chatHistories[42] = mutableListOf(text(7, 42, "original fixture"))
                assertEquals("original fixture", gateway.history(42).single().body)

                val stale = fixture.chatJson(42)
                fixture.deferredGetChatIds += 42L
                val inFlight = async { gateway.history(42) }
                fixture.awaitDeferredGetChat(42)
                fixture.removeHistoryMessage(42, 7)
                fixture.emitDelete(42, listOf(7), permanent = false)
                barrier(fixture, gateway)
                fixture.answerDeferredGetChat(42, stale)
                assertTrue(inFlight.await().isEmpty())

                // A later permanent delete must not resurrect the copy lost with access.
                fixture.emitDelete(42, listOf(7), permanent = true)
                barrier(fixture, gateway)
                assertTrue(gateway.history(42).isEmpty())
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }

    @Test fun protectionRevokesMemoryEvenWithDelayedChatSnapshot() = runTest {
        withContext(Dispatchers.Default) { withTimeout(15_000) {
            val fixture = EngineTdFixture()
            val gateway = TdGateway("fixture-memory-protection-race", fixture, GhostModeController(config))
            try {
                loginEngineGatewayToReady(gateway)
                fixture.chatHistories[42] = mutableListOf(text(7, 42, "original fixture"))
                gateway.history(42)
                fixture.removeHistoryMessage(42, 7)
                fixture.emitDelete(42, listOf(7))
                barrier(fixture, gateway)
                assertTrue(gateway.history(42).single().deleted)

                val stale = fixture.chatJson(42)
                fixture.deferredGetChatIds += 42L
                val inFlight = async { gateway.history(42) }
                fixture.awaitDeferredGetChat(42)
                fixture.emitChatHasProtectedContent(42, true)
                barrier(fixture, gateway)
                fixture.answerDeferredGetChat(42, stale)
                assertTrue(inFlight.await().isEmpty(), "stale metadata must not restore archived text")
                assertTrue(gateway.history(42).isEmpty())

                fixture.emitChatHasProtectedContent(42, false)
                barrier(fixture, gateway)
                assertTrue(gateway.history(42).isEmpty(), "disabling protection cannot resurrect old archive")

                fixture.chatHistories[42] = mutableListOf(text(9, 42, "new fixture"))
                gateway.history(42)
                fixture.emitChatAutoDelete(42, 60)
                barrier(fixture, gateway)
                fixture.removeHistoryMessage(42, 9)
                fixture.emitDelete(42, listOf(9))
                barrier(fixture, gateway)
                assertTrue(gateway.history(42).isEmpty(), "chat timer revokes earlier copies")
            } finally {
                gateway.shutdown()
                fixture.finish()
            }
        } }
    }
}
