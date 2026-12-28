package com.beykus.beygram.kmp.interactions

/** A reaction shown under a message bubble. An empty emoji is a custom emoji reaction. */
data class MessageReactionSummary(
    val emoji: String,
    val count: Int,
    val chosen: Boolean,
    val customEmojiId: Long = 0L,
    val isPaid: Boolean = false,
    val canListParticipants: Boolean = false,
)

/** Short description of the message that is being replied to or edited. */
data class ReplyPreview(
    val messageId: Long,
    val senderName: String,
    val text: String,
)

/**
 * Message actions that sit on top of the TDLib wrapper.
 * All calls go to TDLib; the server stays the authority for permissions.
 */
interface MessageInteractionsGateway {
    /** Sends a text message as a reply to [replyToMessageId] and returns the local TDLib message id. */
    suspend fun sendReply(chatId: Long, replyToMessageId: Long, text: String): Long

    /** Edits a text message or the caption of a media message. */
    suspend fun editMessage(chatId: Long, messageId: Long, text: String)

    /** The transient edit session may retire while native verification suspends. */
    suspend fun editMessage(chatId: Long, messageId: Long, text: String, canDispatch: () -> Boolean) {
        check(canDispatch())
        editMessage(chatId, messageId, text)
    }

    /** Deletes one message. [forEveryone] maps to TDLib's revoke flag. */
    suspend fun deleteMessage(chatId: Long, messageId: Long, forEveryone: Boolean = true)

    /** Deletes several messages with one TDLib request. */
    suspend fun deleteMessages(chatId: Long, messageIds: List<Long>, forEveryone: Boolean = true)

    /** Forwards one message to [toChatId]. [asCopy] removes the author header. */
    suspend fun forwardMessage(fromChatId: Long, messageId: Long, toChatId: Long, asCopy: Boolean = false)

    /** Adds an emoji reaction to a message. */
    suspend fun addReaction(chatId: Long, messageId: Long, emoji: String)

    /** Removes the current user's emoji reaction from a message. */
    suspend fun removeReaction(chatId: Long, messageId: Long, emoji: String)

    /** Current reactions of a message in TDLib order. */
    suspend fun reactions(chatId: Long, messageId: Long): List<MessageReactionSummary>

    /** Sender name and text of a message, for the reply/edit bar. */
    suspend fun replyPreview(chatId: Long, messageId: Long): ReplyPreview?

    /** Plain text of a message, for the Copy action. */
    suspend fun copyText(chatId: Long, messageId: Long): String
}
