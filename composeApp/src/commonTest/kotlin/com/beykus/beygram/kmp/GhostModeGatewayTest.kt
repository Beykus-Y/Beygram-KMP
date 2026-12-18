package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostEffect
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostModeGateway
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.ghost.GhostRequestResult
import com.beykus.beygram.kmp.ghost.GhostTransport
import io.xbot.tdlib.api.ChatAction
import io.xbot.tdlib.api.ChatActionCancel
import io.xbot.tdlib.api.ChatActionTyping
import io.xbot.tdlib.api.MessageSource
import io.xbot.tdlib.api.MessageSourceChatHistory
import io.xbot.tdlib.api.MessageSourceChatList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Records calls instead of talking to TDLib, so policy is tested without a native library or an account. */
private class RecordingTransport : GhostTransport {
    val calls = mutableListOf<String>()

    override suspend fun sendChatAction(chatId: Long, action: ChatAction) {
        calls += "chatAction:$chatId:${if (action == ChatActionCancel) "cancel" else if (action == ChatActionTyping) "typing" else "other"}"
    }

    override suspend fun viewMessages(chatId: Long, messageIds: List<Long>, source: MessageSource, forceRead: Boolean) {
        val sourceName = when (source) {
            MessageSourceChatList -> "list"
            MessageSourceChatHistory -> "history"
            else -> "other"
        }
        calls += "view:$chatId:${messageIds.joinToString(",")}:$sourceName:force=$forceRead"
    }

    override suspend fun setOnline(online: Boolean) {
        calls += "online:$online"
    }

    override suspend fun openMessageContent(chatId: Long, messageId: Long) {
        calls += "open:$chatId:$messageId"
    }
}

class GhostModeGatewayTest {
    @Test fun defaultConfigForwardsEveryEffectUnchanged() = runTest {
        val transport = RecordingTransport()
        val gateway = GhostModeGateway(transport) { GhostModeConfig.Normal }

        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, ChatActionTyping))
        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, ChatActionCancel))
        assertEquals(GhostRequestResult.Sent, gateway.viewMessages(42, listOf(7), forceRead = false))
        assertEquals(GhostRequestResult.Sent, gateway.markRead(42, listOf(7, 8, 8, -1), forceRead = true))
        assertEquals(GhostRequestResult.Sent, gateway.setOnline(true))
        assertEquals(GhostRequestResult.Sent, gateway.setOnline(false))
        assertEquals(GhostRequestResult.Sent, gateway.openContent(42, 7))

        assertEquals(
            listOf(
                "chatAction:42:typing",
                "chatAction:42:cancel",
                "view:42:7:history:force=false",
                "view:42:7,8:list:force=true",
                "online:true",
                "online:false",
                "open:42:7",
            ),
            transport.calls,
        )
        assertTrue(GhostEffect.entries.all { gateway.allows(it, 42) })
    }

    @Test fun hiddenSignalsAreSuppressedWithoutCallingTransport() = runTest {
        val transport = RecordingTransport()
        val controller = GhostModeController(GhostModeConfig.Maximum)
        val gateway = GhostModeGateway(transport) { controller.config }

        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, ChatActionTyping))
        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, ChatActionCancel))
        assertEquals(GhostRequestResult.Suppressed, gateway.viewMessages(42, listOf(7), forceRead = false))
        assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
        assertEquals(GhostRequestResult.Suppressed, gateway.openContent(42, 7))
        assertTrue(transport.calls.isEmpty())

        // Going offline is always privacy-safe and must still reach TDLib when presence is hidden.
        assertEquals(GhostRequestResult.Sent, gateway.setOnline(false))
        assertEquals(listOf("online:false"), transport.calls)
    }

    @Test fun failClosedSuppressesSignalsButStillForcesOffline() = runTest {
        val transport = RecordingTransport()
        val config = GhostModeConfig.FailClosed.copy(chats = mapOf(42L to GhostChatException.Allow))
        val gateway = GhostModeGateway(transport) { config }

        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, ChatActionTyping))
        assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
        assertEquals(GhostRequestResult.Suppressed, gateway.openContent(42, 7))
        assertTrue(transport.calls.isEmpty())
        assertEquals(GhostRequestResult.Sent, gateway.setOnline(false))
        assertEquals(listOf("online:false"), transport.calls)
    }

    @Test fun perChatExceptionsOverrideOnlyChatEffects() = runTest {
        val transport = RecordingTransport()
        val controller = GhostModeController(
            GhostModeConfig(hideReadReceipts = true, hideTyping = true, hideOpenContent = true, hideStoryViews = true)
                .copy(chats = mapOf(1L to GhostChatException.Allow, 2L to GhostChatException.Block))
        )
        val gateway = GhostModeGateway(transport) { controller.config }

        assertEquals(GhostRequestResult.Sent, gateway.markRead(1, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(1, ChatActionTyping))
        assertEquals(GhostRequestResult.Sent, gateway.openContent(1, 7))
        assertEquals(GhostRequestResult.Suppressed, gateway.openContent(2, 7))

        // Chat 3 has no exception and follows the account switches.
        assertEquals(GhostRequestResult.Suppressed, gateway.markRead(3, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(3, ChatActionTyping))

        // With switches off, an explicit Block still suppresses that chat.
        controller.setPreset(GhostPreset.Normal)
        assertEquals(GhostRequestResult.Suppressed, gateway.markRead(2, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(2, ChatActionTyping))
        assertEquals(GhostRequestResult.Suppressed, gateway.openContent(2, 7))
        assertEquals(GhostRequestResult.Sent, gateway.markRead(1, listOf(7), forceRead = true))
        assertEquals(GhostRequestResult.Sent, gateway.markRead(3, listOf(7), forceRead = true))
        assertEquals(
            listOf(
                "view:1:7:list:force=true",
                "chatAction:1:typing",
                "open:1:7",
                "view:1:7:list:force=true",
                "view:3:7:list:force=true",
            ),
            transport.calls,
        )
    }

    @Test fun onlinePresenceIsAccountWideAndIgnoresChatExceptions() = runTest {
        val transport = RecordingTransport()
        val config = GhostModeConfig(hideOnline = true).copy(chats = mapOf(42L to GhostChatException.Allow))
        val gateway = GhostModeGateway(transport) { config }
        assertEquals(GhostRequestResult.Suppressed, gateway.setOnline(true))
        assertTrue(transport.calls.isEmpty())

        val allowed = GhostModeGateway(transport) { config.copy(hideOnline = false, chats = mapOf(42L to GhostChatException.Block)) }
        assertEquals(GhostRequestResult.Sent, allowed.setOnline(true))
        assertEquals(listOf("online:true"), transport.calls)
    }

    @Test fun emptyOrNonPositiveReadIdsSendNothingButStillRespectPolicy() = runTest {
        val transport = RecordingTransport()
        val controller = GhostModeController()
        val gateway = GhostModeGateway(transport) { controller.config }

        assertEquals(GhostRequestResult.Sent, gateway.markRead(42, emptyList(), forceRead = true))
        assertEquals(GhostRequestResult.Sent, gateway.markRead(42, listOf(0, -3), forceRead = false))
        assertTrue(transport.calls.isEmpty())

        controller.setHideReadReceipts(true)
        assertEquals(GhostRequestResult.Suppressed, gateway.markRead(42, emptyList(), forceRead = true))
    }

    @Test fun policyFollowsLiveControllerChangesBetweenRequests() = runTest {
        val transport = RecordingTransport()
        val controller = GhostModeController(GhostModeConfig.Normal)
        val gateway = GhostModeGateway(transport) { controller.config }

        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, ChatActionTyping))
        controller.setHideTyping(true)
        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, ChatActionTyping))
        controller.setChatException(42, GhostChatException.Allow)
        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, ChatActionTyping))
        controller.markFailClosed()
        assertEquals(GhostRequestResult.Suppressed, gateway.sendTyping(42, ChatActionTyping))
        controller.clearFailClosed()
        controller.clearChatExceptions()
        controller.setHideTyping(false)
        assertEquals(GhostRequestResult.Sent, gateway.sendTyping(42, ChatActionTyping))
        assertEquals(3, transport.calls.size)
    }
}
