package com.beykus.beygram.kmp.interactions

enum class MessageReactionKind { Ordinary, Custom, Paid }

data class MessageReactionSummary(
    val emoji: String,
    val count: Int,
    val chosen: Boolean,
    val customEmojiId: Long = 0L,
    val kind: MessageReactionKind = MessageReactionKind.Ordinary,
)

data class ReplyPreview(val messageId: Long, val senderName: String, val text: String)

enum class MessageDeleteScope { LocalOnly, Everyone }

data class MessageActionCapabilities(
    val canReply: Boolean = false,
    val canEdit: Boolean = false,
    val canForward: Boolean = false,
    val canCopyText: Boolean = false,
    val deleteScopes: Set<MessageDeleteScope> = emptySet(),
    val ordinaryReactions: List<String> = emptyList(),
)

enum class MessageActionError { InvalidInput, PermissionDenied, NotFound, Unavailable, NotAccepted }

class MessageActionException(val reason: MessageActionError) : IllegalStateException(reason.name)

/** Acceptance by TDLib is not delivery; send-failure and send-succeeded updates stay authoritative. */
data class ForwardQueued(val chatId: Long, val localMessageId: Long)

/** No Boolean defaults for destructive actions; the user must choose an allowed scope. */
interface MessageInteractionsGateway {
    suspend fun capabilities(chatId: Long, messageId: Long): MessageActionCapabilities
    suspend fun sendReply(chatId: Long, replyToMessageId: Long, text: String): Long
    suspend fun editMessage(chatId: Long, messageId: Long, text: String)
    suspend fun deleteMessage(chatId: Long, messageId: Long, scope: MessageDeleteScope) =
        deleteMessages(chatId, listOf(messageId), scope)
    suspend fun deleteMessages(chatId: Long, messageIds: List<Long>, scope: MessageDeleteScope)
    suspend fun forwardMessage(fromChatId: Long, messageId: Long, toChatId: Long, asCopy: Boolean = false): ForwardQueued
    suspend fun addReaction(chatId: Long, messageId: Long, emoji: String)
    suspend fun removeReaction(chatId: Long, messageId: Long, emoji: String)
    suspend fun reactions(chatId: Long, messageId: Long): List<MessageReactionSummary>
    suspend fun replyPreview(chatId: Long, messageId: Long): ReplyPreview?
    suspend fun copyText(chatId: Long, messageId: Long): String
}
