package com.beykus.beygram.kmp.ghost

import io.xbot.tdlib.api.ChatAction
import io.xbot.tdlib.api.MessageSource
import io.xbot.tdlib.api.OpenMessageContent
import io.xbot.tdlib.api.OptionValueBoolean
import io.xbot.tdlib.api.SendChatAction
import io.xbot.tdlib.api.SetOption
import io.xbot.tdlib.api.ViewMessages
import io.xbot.tdlib.client.TdClient

/**
 * Result of a privacy effect passed through Ghost Mode.
 *
 * [Suppressed] means Ghost Mode blocked the request: nothing was sent to TDLib and no receipt, typing or presence
 * signal left the client. [Sent] means the transport accepted the request (for [viewMessages]/[markRead] the TDLib
 * call returned without throwing, which still is not proof that the recipient saw anything).
 */
enum class GhostRequestResult { Sent, Suppressed }

/**
 * Transport abstraction for the TDLib privacy effects Ghost Mode controls:
 * `SendChatAction`, `ViewMessages`, `SetOption("online", ...)` and `OpenMessageContent`.
 *
 * Keeping it separate from [TdClient] lets [GhostModeGateway] and the policy be tested without a native TDLib
 * library or real account; [TdPrivacyOps] is the real implementation, `TdGateway` wires it to the shared TdClient.
 */
interface GhostTransport {
    suspend fun sendChatAction(chatId: Long, action: ChatAction)
    suspend fun viewMessages(chatId: Long, messageIds: List<Long>, source: MessageSource, forceRead: Boolean)
    suspend fun setOnline(online: Boolean)
    suspend fun openMessageContent(chatId: Long, messageId: Long)
}

/**
 * Real TDLib transport: every method performs exactly the single corresponding TDLib request.
 * [td] is a provider so a gateway can swap the underlying client after `AuthorizationStateClosed`.
 */
internal class TdPrivacyOps(private val td: () -> TdClient) : GhostTransport {
    constructor(td: TdClient) : this({ td })

    override suspend fun sendChatAction(chatId: Long, action: ChatAction) {
        td().send(SendChatAction(chatId, null, "", action))
    }

    override suspend fun viewMessages(chatId: Long, messageIds: List<Long>, source: MessageSource, forceRead: Boolean) {
        td().send(ViewMessages(chatId = chatId, messageIds = messageIds, source = source, forceRead = forceRead))
    }

    override suspend fun setOnline(online: Boolean) {
        td().send(SetOption(name = "online", value = OptionValueBoolean(online)))
    }

    override suspend fun openMessageContent(chatId: Long, messageId: Long) {
        td().send(OpenMessageContent(chatId = chatId, messageId = messageId))
    }
}
