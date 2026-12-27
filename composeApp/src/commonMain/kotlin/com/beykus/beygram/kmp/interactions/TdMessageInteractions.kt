package com.beykus.beygram.kmp.interactions

import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.hasConcealedDisplayText
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException

/** TDLib adapter for message actions. Raw TDLib objects never leave this class. */
internal class TdMessageInteractions(
    private val td: TdClient,
    private val loadChat: suspend (Long) -> Chat = { id -> td.send(GetChat(chatId = id)) },
) : MessageInteractionsGateway {
    override suspend fun sendReply(chatId: Long, replyToMessageId: Long, text: String): Long {
        require(text.isNotBlank() && text.length <= 4096)
        require(replyToMessageId > 0L)
        val message = td.send(
            SendMessage(
                chatId = chatId,
                replyTo = InputMessageReplyToMessage(messageId = replyToMessageId),
                inputMessageContent = InputMessageText(text = FormattedText(text = text)),
            ),
        )
        return message.id
    }

    override suspend fun editMessage(chatId: Long, messageId: Long, text: String) =
        editMessage(chatId, messageId, text) { true }

    override suspend fun editMessage(chatId: Long, messageId: Long, text: String, canDispatch: () -> Boolean) {
        require(text.length <= 4096)
        check(canDispatch())
        val message = td.send(GetMessage(chatId = chatId, messageId = messageId))
        // An editor opened before a concealed update must not overwrite native
        // text using the redacted projection (or an obsolete plain-text body).
        require(!message.content.hasConcealedDisplayText()) { "Concealed text is not editable here" }
        check(canDispatch())
        when (val content = message.content) {
            is MessageText -> {
                require(text.isNotBlank())
                td.send(
                    EditMessageText(
                        chatId = chatId,
                        messageId = messageId,
                        inputMessageContent = InputMessageText(text = FormattedText(text = text)),
                    ),
                )
            }
            is MessagePhoto -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageVideo -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageAnimation -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageAudio -> td.send(editCaption(chatId, messageId, text, false))
            is MessageDocument -> td.send(editCaption(chatId, messageId, text, false))
            is MessageVoiceNote -> td.send(editCaption(chatId, messageId, text, false))
            else -> error("This message cannot be edited")
        }
    }

    private fun editCaption(chatId: Long, messageId: Long, text: String, above: Boolean) =
        EditMessageCaption(
            chatId = chatId,
            messageId = messageId,
            caption = FormattedText(text = text),
            showCaptionAboveMedia = above,
        )

    override suspend fun deleteMessage(chatId: Long, messageId: Long, forEveryone: Boolean) {
        deleteMessages(chatId, listOf(messageId), forEveryone)
    }

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>, forEveryone: Boolean) {
        val ids = messageIds.distinct().sorted()
        require(ids.isNotEmpty())
        td.send(DeleteMessages(chatId = chatId, messageIds = ids, revoke = forEveryone))
    }

    override suspend fun forwardMessage(fromChatId: Long, messageId: Long, toChatId: Long, asCopy: Boolean) {
        require(messageId > 0L && toChatId != 0L)
        td.send(
            ForwardMessages(
                chatId = toChatId,
                fromChatId = fromChatId,
                messageIds = listOf(messageId),
                options = MessageSendOptions(),
                sendCopy = asCopy,
                removeCaption = false,
            ),
        )
    }

    override suspend fun addReaction(chatId: Long, messageId: Long, emoji: String) {
        require(emoji.isNotBlank())
        td.send(
            AddMessageReaction(
                chatId = chatId,
                messageId = messageId,
                reactionType = ReactionTypeEmoji(emoji),
                isBig = false,
                updateRecentReactions = true,
            ),
        )
    }

    override suspend fun removeReaction(chatId: Long, messageId: Long, emoji: String) {
        require(emoji.isNotBlank())
        td.send(
            RemoveMessageReaction(
                chatId = chatId,
                messageId = messageId,
                reactionType = ReactionTypeEmoji(emoji),
            ),
        )
    }

    override suspend fun reactions(chatId: Long, messageId: Long): List<MessageReactionSummary> {
        val message = td.send(GetMessage(chatId = chatId, messageId = messageId))
        return message.interactionInfo?.reactions?.reactions.orEmpty().mapNotNull { reaction ->
            val summary = when (val type = reaction.type) {
                is ReactionTypeEmoji -> MessageReactionSummary(type.emoji, reaction.totalCount, reaction.isChosen)
                is ReactionTypeCustomEmoji -> MessageReactionSummary(
                    emoji = "",
                    count = reaction.totalCount,
                    chosen = reaction.isChosen,
                    customEmojiId = type.customEmojiId,
                )
                is ReactionTypePaid -> MessageReactionSummary(emoji = "⭐", count = reaction.totalCount, chosen = reaction.isChosen, isPaid = true)
                else -> null
            }
            summary?.takeIf { it.count > 0 }?.let { it.copy(canListParticipants = !it.isPaid &&
                message.chatId == chatId && message.id == messageId && message.canListReactionParticipants()) }
        }
    }

    override suspend fun replyPreview(chatId: Long, messageId: Long): ReplyPreview? {
        val message = loadMessage(chatId, messageId) ?: return null
        return ReplyPreview(messageId = message.id, senderName = senderName(message), text = message.chatBody())
    }

    override suspend fun copyText(chatId: Long, messageId: Long): String =
        loadMessage(chatId, messageId)?.chatBody().orEmpty()

    private suspend fun loadMessage(chatId: Long, messageId: Long): Message? = try {
        td.send(GetMessage(chatId = chatId, messageId = messageId))
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun senderName(message: Message): String = when (val sender = message.senderId) {
        is MessageSenderUser -> try {
            val user = td.send(GetUser(userId = sender.userId))
            listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        is MessageSenderChat -> try {
            loadChat(sender.chatId).title
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        else -> ""
    }
}
