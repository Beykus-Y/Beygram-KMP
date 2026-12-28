package com.beykus.beygram.kmp.ghost

import io.xbot.tdlib.api.ChatAction
import io.xbot.tdlib.api.ChatActionTyping
import io.xbot.tdlib.api.MessageSourceChatHistory
import io.xbot.tdlib.api.MessageSourceChatList

/**
 * Ghost Mode interceptor in front of a [GhostTransport].
 *
 * Every outbound privacy signal (read receipts via `ViewMessages`, typing via `SendChatAction` + cancel, online via
 * `SetOption("online", ...)`, content open via `OpenMessageContent`) is decided by [GhostPolicy] right before the
 * request. When the current [GhostModeConfig] hides the effect, the transport is not called and [GhostRequestResult.Suppressed]
 * is returned; otherwise the request is forwarded unchanged and [GhostRequestResult.Sent] is returned. With the default
 * [GhostModeConfig.Normal] every call is forwarded exactly as before.
 *
 * Pass a lambda for the config (e.g. `{ controller.config }`) so a switch changed in settings applies to the next
 * request without rebuilding the interceptor or the gateway.
 */
class GhostModeGateway(
    private val transport: GhostTransport,
    private val resolveException: (GhostModeConfig, Long, GhostChatException) -> GhostChatException,
    private val config: () -> GhostModeConfig,
) {
    constructor(transport: GhostTransport, config: () -> GhostModeConfig) :
        this(transport, { _, _, mode -> mode }, config)

    /** Whether [effect] is allowed for [chatId] under the current config. */
    fun allows(effect: GhostEffect, chatId: Long? = null): Boolean {
        val current = config()
        if (current.failClosed || effect == GhostEffect.ONLINE || chatId == null)
            return GhostPolicy.allows(current, effect)
        return when (current.chats[chatId]?.let { resolveException(current, chatId, it) }) {
            GhostChatException.Allow -> true
            GhostChatException.Block -> false
            GhostChatException.Inherit, null -> GhostPolicy.allows(current, effect)
        }
    }

    /**
     * Sends a typing/upload/cancel chat action unless [GhostEffect.TYPING] is hidden for [chatId].
     * A hidden chat suppresses `ChatActionCancel` as well: no `SendChatAction` leaves the client.
     */
    suspend fun sendTyping(chatId: Long, action: ChatAction = ChatActionTyping): GhostRequestResult {
        if (!allows(GhostEffect.TYPING, chatId)) return GhostRequestResult.Suppressed
        transport.sendChatAction(chatId, action)
        return GhostRequestResult.Sent
    }

    /**
     * Sends `ViewMessages` unless [GhostEffect.READ_RECEIPTS] is hidden for [chatId]. [forceRead] `false` is a passive
     * history view (`MessageSourceChatHistory`); `true` is an explicit mark-as-read (`MessageSourceChatList`), matching
     * BeyGram's `TdConversationEffects`. Empty id lists send nothing and still report the policy result.
     */
    suspend fun viewMessages(chatId: Long, messageIds: List<Long>, forceRead: Boolean = false): GhostRequestResult {
        if (!allows(GhostEffect.READ_RECEIPTS, chatId)) return GhostRequestResult.Suppressed
        val ids = messageIds.filter { it > 0 }.distinct()
        if (ids.isEmpty()) return GhostRequestResult.Sent
        val source = if (forceRead) MessageSourceChatList else MessageSourceChatHistory
        transport.viewMessages(chatId, ids, source, forceRead)
        return GhostRequestResult.Sent
    }

    /** Explicit mark-as-read convenience; `forceRead=true` by default, like BeyGram's `markRead`. */
    suspend fun markRead(chatId: Long, messageIds: List<Long>, forceRead: Boolean = true): GhostRequestResult =
        viewMessages(chatId, messageIds, forceRead)

    /**
     * Sends `SetOption("online", ...)`. Turning online on is suppressed when [GhostEffect.ONLINE] is hidden;
     * going offline is always allowed, because it is the privacy-safe direction and is exactly what `hideOnline`
     * must send. Presence is account-wide, so per-chat exceptions never apply here.
     */
    suspend fun setOnline(online: Boolean): GhostRequestResult {
        if (online && !allows(GhostEffect.ONLINE, null)) return GhostRequestResult.Suppressed
        transport.setOnline(online)
        return GhostRequestResult.Sent
    }

    /** Sends `OpenMessageContent` unless [GhostEffect.OPEN_CONTENT] is hidden for [chatId]. */
    suspend fun openContent(chatId: Long, messageId: Long): GhostRequestResult {
        if (!allows(GhostEffect.OPEN_CONTENT, chatId)) return GhostRequestResult.Suppressed
        transport.openMessageContent(chatId, messageId)
        return GhostRequestResult.Sent
    }
}

/** Alternative name for [GhostModeGateway] used when describing the TDLib interceptor. */
typealias GhostTdInterceptor = GhostModeGateway
