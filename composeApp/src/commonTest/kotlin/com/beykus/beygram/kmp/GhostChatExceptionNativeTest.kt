package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostModeConfigCodec
import com.beykus.beygram.kmp.ghost.GhostRequestResult
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GhostChatExceptionNativeTest {
    @Test fun exactOwnerChatExceptionsDoNotEmitSignalsAndRespectProtectionAndHold() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture(autoReadyOnStart = true).apply {
                chatProtected += 44L
                chatSecret += 45L
                chatAutoDelete[47L] = 60
            }
            val base = GhostModeConfig.Maximum.copy(preserveDeletedMessages = true)
            val controller = GhostModeController(base)
            val gateway = TdGateway("fixture-ghost-exceptions", native, controller)
            try {
                gateway.start()
                val owner = assertNotNull(gateway.notificationOwner.first { it != null })
                native.awaitRequest("setOption", { it["name"]?.jsonPrimitive?.content == "online" })
                val presenceBefore = native.onlineAttempts.toList()
                for (id in listOf(44L, 45L, 47L)) {
                    assertFalse(gateway.inspectGhostExceptionChat(owner, id) { true })
                    assertEquals(GhostExceptionChange.Unavailable, gateway.setGhostChatException(
                        owner, id, GhostChatException.Inherit, GhostChatException.Allow,
                    ) { true })
                }
                assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                    owner, 42L, GhostChatException.Inherit, GhostChatException.Allow,
                ) { true })
                assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                    owner, 43L, GhostChatException.Inherit, GhostChatException.Block,
                ) { true })
                val entries = controller.config.chatExceptionsFor(owner.userId)
                assertEquals(mapOf(42L to GhostChatException.Allow, 43L to GhostChatException.Block), entries)
                assertEquals(base, controller.config.copy(chats = emptyMap(), chatExceptionOwner = null))
                assertEquals(presenceBefore, native.onlineAttempts)
                for (rpc in listOf("openChat", "getChatHistory", "viewMessages", "sendChatAction", "openMessageContent", "downloadFile"))
                    assertTrue(native.requestsOf(rpc).isEmpty(), "Settings must not dispatch $rpc")

                assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(43L, listOf(7L), true))
                assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(43L, true))
                assertEquals(GhostRequestResult.Sent, gateway.markRead(42L, listOf(7L), true))
                assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42L, true))
                assertEquals(GhostRequestResult.Sent, gateway.openContent(42L, 7L))
                native.emitChatHasProtectedContent(42L, true)
                assertFalse(gateway.inspectGhostExceptionChat(owner, 42L) { true })
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42L, listOf(8L), true))
                assertEquals(GhostRequestResult.Suppressed, gateway.openContent(42L, 8L))
                assertEquals(1, native.requestsOf("viewMessages").size)
                assertEquals(1, native.requestsOf("openMessageContent").size)

                // A denial arriving after the native metadata request invalidates
                // its held optimistic response before the Allow can be stored.
                val stalePositive = native.chatJson(49L)
                native.deferredGetChatIds += 49L
                val staleAllow = async {
                    gateway.setGhostChatException(owner, 49L, GhostChatException.Inherit, GhostChatException.Allow) { true }
                }
                native.awaitDeferredGetChat(49L)
                val publishedDenial = async(start = CoroutineStart.UNDISPATCHED) {
                    gateway.changedChats.first { it == 49L }
                }
                native.emitChatHasProtectedContent(49L, true)
                publishedDenial.await()
                native.answerDeferredGetChat(49L, stalePositive)
                assertEquals(GhostExceptionChange.Unavailable, staleAllow.await())
                assertFalse(49L in controller.config.chats)
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(49L, listOf(8L), true))

                // A stale reset must not erase a newly added exception.
                assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                    owner, 48L, GhostChatException.Inherit, GhostChatException.Block,
                ) { true })
                assertEquals(GhostExceptionChange.Changed, gateway.resetGhostChatExceptions(owner, entries) { true })
                assertEquals(3, controller.config.chatExceptionsFor(owner.userId).size)
                // No stale callback after the editor closes (before any native lookup).
                assertEquals(GhostExceptionChange.Unavailable, gateway.setGhostChatException(
                    owner, 43L, GhostChatException.Block, GhostChatException.Inherit,
                ) { false })

                native.deferredGetChatIds += 46L
                val late = async {
                    gateway.setGhostChatException(owner, 46L, GhostChatException.Inherit, GhostChatException.Allow) { true }
                }
                native.awaitDeferredGetChat(46L)
                native.deferNextGetMe = true
                native.selfUserId = 100L
                native.emitAuth("authorizationStateReady")
                gateway.notificationOwner.first { it == null }
                // During the hold even a previously positive allow does not grant effects.
                assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42L, true))
                native.answerDeferredGetChat(46L)
                assertEquals(GhostExceptionChange.Unavailable, late.await())
                assertEquals(GhostExceptionChange.Unavailable, gateway.resetGhostChatExceptions(
                    owner, controller.config.chats,
                ) { true })
                assertFalse(46L in controller.config.chats)
                while (native.deferredGetMe == null) kotlinx.coroutines.delay(10)
                native.answerDeferredGetMe()
                val replacement = assertNotNull(gateway.notificationOwner.first { it?.userId == 100L })
                assertTrue(controller.config.chatExceptionsFor(replacement.userId).isEmpty())
                assertEquals(owner.userId, controller.config.chatExceptionOwner)
                assertEquals(GhostExceptionChange.Unavailable, gateway.resetGhostChatExceptions(
                    owner, controller.config.chats,
                ) { true })
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42L, listOf(8L), true))
            } finally {
                withContext(NonCancellable) {
                    try { withTimeout(5_000) { gateway.shutdown() } } finally { native.finish() }
                }
            }
        } }
    }

    @Test fun persistedAllowReattestsExactChatOnlyForItsGetMeOwner() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val encoded = GhostModeConfigCodec.encode(GhostModeConfig.Maximum.copy(
                chats = mapOf(42L to GhostChatException.Allow), chatExceptionOwner = 99L,
            ))
            for (id in listOf(99L, 100L)) {
                val native = EngineTdFixture(autoReadyOnStart = true).apply { selfUserId = id }
                val restored = GhostModeController(GhostModeConfigCodec.decode(encoded))
                val gateway = TdGateway("fixture-restore-ghost", native, restored)
                try {
                    gateway.start()
                    val owner = assertNotNull(gateway.notificationOwner.first { it?.userId == id })
                    // A stored config is not on its own a current native chat proof.
                    assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42L, listOf(7L), true))
                    assertTrue(gateway.inspectGhostExceptionChat(owner, 42L) { true })
                    val expected = if (id == 99L) GhostRequestResult.Sent else GhostRequestResult.Suppressed
                    assertEquals(expected, gateway.markRead(42L, listOf(7L), true))
                    assertEquals(if (id == 99L) 1 else 0, native.requestsOf("viewMessages").size)
                    assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
                } finally {
                    withContext(NonCancellable) {
                        try { withTimeout(5_000) { gateway.shutdown() } } finally { native.finish() }
                    }
                }
            }
        } }
    }

    @Test fun restrictedChatsCanAlwaysChooseBlockUnderNormalWithoutMetadataOrSignals() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val native = EngineTdFixture(autoReadyOnStart = true).apply {
                chatProtected += 44L
                chatSecret += 45L
                chatAutoDelete[47L] = 60
            }
            val gateway = TdGateway("fixture-ghost-block-denied", native, GhostModeController())
            try {
                gateway.start()
                val owner = assertNotNull(gateway.notificationOwner.first { it != null })
                for (id in listOf(44L, 45L, 47L)) {
                    assertFalse(gateway.inspectGhostExceptionChat(owner, id) { true })
                    val before = native.requestsOf("getChat").size
                    assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                        owner, id, GhostChatException.Inherit, GhostChatException.Block,
                    ) { true })
                    assertEquals(before, native.requestsOf("getChat").size)
                    assertEquals(GhostRequestResult.Suppressed, gateway.markRead(id, listOf(7L), true))
                    assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(id, true))
                    assertEquals(GhostRequestResult.Suppressed, gateway.openContent(id, 7L))
                    assertEquals(GhostExceptionChange.Unavailable, gateway.setGhostChatException(
                        owner, id, GhostChatException.Block, GhostChatException.Allow,
                    ) { true })
                }
                assertEquals(GhostModeConfig.Normal, gateway.ghost.config.copy(chats = emptyMap(), chatExceptionOwner = null))
                for (rpc in listOf("viewMessages", "sendChatAction", "openMessageContent", "openChat", "getChatHistory"))
                    assertTrue(native.requestsOf(rpc).isEmpty(), "Unexpected $rpc")
            } finally { withContext(NonCancellable) {
                try { withTimeout(5_000) { gateway.shutdown() } } finally { native.finish() }
            } }
        } }
    }

    @Test fun legacyBlockRemainsRestrictiveAndCanBeRemovedOrResetWithoutPromotingAllow() = runTest {
        withContext(Dispatchers.Default) { withTimeout(20_000) {
            val legacy = GhostModeConfig.Maximum.copy(chats = mapOf(
                42L to GhostChatException.Block, 43L to GhostChatException.Block, 44L to GhostChatException.Allow,
            ))
            val restored = GhostModeController(GhostModeConfigCodec.decode(GhostModeConfigCodec.encode(legacy)))
            val native = EngineTdFixture(autoReadyOnStart = true)
            val gateway = TdGateway("fixture-ghost-legacy-reset", native, restored)
            try {
                gateway.start()
                val owner = assertNotNull(gateway.notificationOwner.first { it != null })
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42L, listOf(7L), true))
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(44L, listOf(7L), true))
                native.deferNextGetMe = true
                native.selfUserId = 100L
                native.emitAuth("authorizationStateReady")
                gateway.notificationOwner.first { it == null }
                assertEquals(GhostExceptionChange.Unavailable, gateway.setGhostChatException(
                    owner, 42L, GhostChatException.Block, GhostChatException.Inherit,
                ) { true })
                assertEquals(legacy, restored.config)
                while (native.deferredGetMe == null) kotlinx.coroutines.delay(10)
                native.answerDeferredGetMe()
                val replacement = assertNotNull(gateway.notificationOwner.first { it?.userId == 100L })
                val before = native.requestsOf("getChat").size
                assertEquals(GhostExceptionChange.Unavailable, gateway.resetGhostChatExceptions(owner,
                    legacy.chatExceptionsFor(owner.userId)) { true })
                assertEquals(GhostExceptionChange.Applied, gateway.setGhostChatException(
                    replacement, 42L, GhostChatException.Block, GhostChatException.Inherit,
                ) { true })
                assertEquals(mapOf(43L to GhostChatException.Block), restored.config.chats)
                assertEquals(100L, restored.config.chatExceptionOwner)
                assertEquals(before, native.requestsOf("getChat").size)
                assertEquals(GhostRequestResult.Suppressed, gateway.markRead(44L, listOf(7L), true))

                // Reloaded legacy document with no explicit binding: confirmed reset
                // removes all conservative blocks, but cannot clear fail-closed.
                restored.update { legacy.copy(failClosed = true) }
                assertEquals(GhostExceptionChange.Unavailable, gateway.resetGhostChatExceptions(replacement,
                    legacy.chatExceptionsFor(replacement.userId)) { true })
                assertTrue(restored.config.failClosed)
                restored.update { legacy }
                assertEquals(GhostExceptionChange.Applied, gateway.resetGhostChatExceptions(replacement,
                    legacy.chatExceptionsFor(replacement.userId)) { true })
                assertEquals(GhostModeConfig.Maximum, restored.config)
                assertTrue(native.requestsOf("viewMessages").isEmpty())
            } finally { withContext(NonCancellable) {
                try { withTimeout(5_000) { gateway.shutdown() } } finally { native.finish() }
            } }
        } }
    }
}
