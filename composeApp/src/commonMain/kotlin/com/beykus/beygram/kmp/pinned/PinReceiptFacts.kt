package com.beykus.beygram.kmp.pinned

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import io.xbot.tdlib.api.*

internal const val PIN_RECEIPT_FACT_LIMIT = 4096

internal enum class PinReceiptDisposition { Drop, Conservative, Exact }

/** Called under the identity lock after native source validation, before registering a receipt.
 * Probe-only changes permit conservative denials; epoch or account-generation changes never do.
 */
internal fun classifyPinReceipt(
    receiptOwner: Long?, receiptEpoch: Long, receiptGeneration: Long, receiptProbe: Long,
    currentOwner: Long?, currentEpoch: Long, currentGeneration: Long, currentProbe: Long,
): PinReceiptDisposition {
    if (receiptEpoch != currentEpoch || receiptGeneration != currentGeneration ||
        (receiptOwner != null && currentOwner != null && receiptOwner != currentOwner)) return PinReceiptDisposition.Drop
    return if (currentOwner != null && receiptOwner == currentOwner && receiptProbe == currentProbe)
        PinReceiptDisposition.Exact else PinReceiptDisposition.Conservative
}

/** Owner-scoped, memory-only denial facts; no message text, files or content snapshot is stored.
 * An ambiguous receipt can only add denials. Overflow remains closed for this authority.
 */
internal data class PinReceiptFacts(
    private val deniedRows: Set<Pair<Long, Long>> = emptySet(),
    private val knownPins: Map<Pair<Long, Long>, Boolean> = emptyMap(),
    private val protectedChats: Set<Long> = emptySet(),
    private val ttlChats: Set<Long> = emptySet(),
    val exhausted: Boolean = false,
    private val replyDeniedChats: Set<Long> = emptySet(),
    private val replyDeniedRows: Set<Pair<Long, Long>> = emptySet(),
    private val replyExhausted: Boolean = false,
    /** Subset of deniedRows: terminal privacy denials never permit edit-only placeholders. */
    private val hardDeniedRows: Set<Pair<Long, Long>> = emptySet(),
) {
    override fun toString() = "PinReceiptFacts(exhausted=$exhausted)"
    private fun bounded(): PinReceiptFacts = if (exhausted ||
        deniedRows.size + knownPins.size + protectedChats.size + ttlChats.size > PIN_RECEIPT_FACT_LIMIT)
        PinReceiptFacts(exhausted = true) else this

    fun allowsChat(chat: Long): Boolean = !exhausted && chat !in protectedChats && chat !in ttlChats
    fun allowsPrivacyKey(chat: Long, message: Long): Boolean =
        allowsChat(chat) && (chat to message) !in deniedRows
    fun allowsPrivacyRow(message: Message): Boolean = allowsPrivacyKey(message.chatId, message.id)
    /** A redacted preview only, not a row/context/attachment grant. Hard denials dominate edits. */
    fun allowsConcealedPlaceholderKey(chat: Long, message: Long): Boolean =
        allowsReplyChat(chat) && (chat to message) in deniedRows &&
            (chat to message) !in hardDeniedRows && (chat to message) !in replyDeniedRows

    fun allowsRow(message: Message): Boolean = allowsPrivacyRow(message) &&
        (knownPins[message.chatId to message.id]?.let { it == message.isPinned } != false)

    // Negative fresh reply checks are retained for the exact owner generation;
    // they are independent of pinned permissions and never grant data.
    fun allowsReplyChat(chat: Long): Boolean = allowsChat(chat) &&
        !replyExhausted && chat !in replyDeniedChats
    fun allowsReplyKey(chat: Long, message: Long): Boolean = allowsReplyChat(chat) &&
        allowsPrivacyKey(chat, message) && (chat to message) !in replyDeniedRows
    fun denyReply(chat: Long, message: Long? = null): PinReceiptFacts {
        if (replyExhausted) return this
        val chats = if (message == null) replyDeniedChats + chat else replyDeniedChats
        val rows = if (message == null) replyDeniedRows else replyDeniedRows + (chat to message)
        return if (chats.size + rows.size > PIN_RECEIPT_FACT_LIMIT)
            copy(replyDeniedChats = emptySet(), replyDeniedRows = emptySet(), replyExhausted = true)
        else copy(replyDeniedChats = chats, replyDeniedRows = rows)
    }

    /** The held snapshot contains only conservative facts; they dominate earlier positives. */
    fun mergeHeld(held: PinReceiptFacts): PinReceiptFacts = copy(
        deniedRows = deniedRows + held.deniedRows, hardDeniedRows = hardDeniedRows + held.hardDeniedRows,
        knownPins = knownPins + held.knownPins,
        protectedChats = protectedChats + held.protectedChats, ttlChats = ttlChats + held.ttlChats,
        exhausted = exhausted || held.exhausted,
    ).bounded()

    fun receive(update: Update, conservative: Boolean): PinReceiptFacts {
        if (exhausted) return this
        fun deny(chat: Long, id: Long, hard: Boolean = false): PinReceiptFacts = if (id > 0)
            copy(deniedRows = deniedRows + (chat to id), hardDeniedRows = if (hard) hardDeniedRows + (chat to id) else hardDeniedRows)
            else this
        val next = when (update) {
            is UpdateMessageIsPinned -> if (!conservative || !update.isPinned)
                copy(knownPins = knownPins + ((update.chatId to update.messageId) to update.isPinned)) else this
            is UpdateMessageEphemeralContent -> deny(update.chatId, update.messageId, hard = true)
            // Content-only updates do not identify a trustworthy full-message revision. Do not
            // retain the new or old payload, or trust a stale cached page after an edit.
            is UpdateMessageContent -> deny(update.chatId, update.messageId, hard = when (val c = update.newContent) {
                is MessagePhoto -> c.isSecret
                is MessageVideo -> c.isSecret
                is MessageAnimation -> c.isSecret
                else -> false
            })
            is UpdateMessageEdited -> deny(update.chatId, update.messageId)
            is UpdateDeleteMessages -> if (update.fromCache) this else if (update.messageIds.size > PIN_RECEIPT_FACT_LIMIT)
                PinReceiptFacts(exhausted = true) else {
                    val keys = update.messageIds.filter { it > 0 }.map { update.chatId to it }
                    copy(deniedRows = deniedRows + keys, hardDeniedRows = hardDeniedRows + keys)
                }
            is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) copy(protectedChats = protectedChats + update.chatId)
                else if (conservative) this else copy(protectedChats = protectedChats - update.chatId)
            is UpdateChatMessageAutoDeleteTime -> if (update.messageAutoDeleteTime > 0) copy(ttlChats = ttlChats + update.chatId)
                else if (conservative) this else copy(ttlChats = ttlChats - update.chatId)
            is UpdateNewChat -> copy(
                protectedChats = if (update.chat.hasProtectedContent || update.chat.type is ChatTypeSecret)
                    protectedChats + update.chat.id else protectedChats,
                ttlChats = if (update.chat.messageAutoDeleteTime > 0) ttlChats + update.chat.id else ttlChats,
            )
            is UpdateNewMessage -> if (isPrivacySensitivePinReceipt(update.message)) deny(update.message.chatId, update.message.id, hard = true)
                else this
            else -> this
        }
        return next.bounded()
    }
}

/** Only native privacy facts (not every unsupported normal sticker/service message) need a denial. */
internal fun isPrivacySensitivePinReceipt(message: Message): Boolean = message.id > 0 && (
    !message.canBeSaved || message.receiverId != null || message.selfDestructType != null ||
        message.selfDestructIn > 0.0 || message.autoDeleteIn > 0.0 || message.ephemeralContent != null ||
        message.restrictionInfo != null || (message.isPinned && !message.canEnterGhostArchive()) ||
        when (val content = message.content) {
            is MessagePhoto -> content.isSecret
            is MessageVideo -> content.isSecret
            is MessageAnimation -> content.isSecret
            else -> false
        }
    )
