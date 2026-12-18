package com.beykus.beygram.kmp.interactions

import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Per-action native capability checks; never fall back to permissions inferred from outgoing status. */
internal class TdMessageInteractions(private val td: TdClient) : MessageInteractionsGateway {
    override suspend fun capabilities(chatId: Long, messageId: Long): MessageActionCapabilities = checked {
        val scope = load(chatId, messageId)
        val ordinary = try {
            ordinaryOptions(scope.message)
        } catch (_: TdException) {
            // Reaction availability is independent of the other permissions.
            emptyList()
        }
        active()
        MessageActionCapabilities(
            canReply = scope.properties.canBeReplied,
            canEdit = scope.properties.canBeEdited && scope.message.content.editable(),
            canForward = scope.properties.canBeForwarded && scope.canExport(),
            canCopyText = scope.properties.canBeCopied && scope.canExport() && scope.message.content.copyableText() != null,
            deleteScopes = scope.deleteScopes(),
            ordinaryReactions = ordinary,
        )
    }

    override suspend fun sendReply(chatId: Long, replyToMessageId: Long, text: String): Long = checked {
        if (text.isBlank() || text.length > 4096) fail(MessageActionError.InvalidInput)
        val scope = load(chatId, replyToMessageId)
        permit(scope.properties.canBeReplied)
        active()
        val message = td.send(SendMessage(
            chatId = chatId,
            topicId = scope.message.topicId,
            replyTo = InputMessageReplyToMessage(messageId = replyToMessageId),
            options = unpaidOptions(),
            inputMessageContent = InputMessageText(text = FormattedText(text = text)),
        ))
        active()
        if (message.id <= 0L || message.chatId != chatId || message.sendingState is MessageSendingStateFailed) {
            fail(MessageActionError.NotAccepted)
        }
        message.id
    }

    override suspend fun editMessage(chatId: Long, messageId: Long, text: String) = checked {
        if (text.length > 4096) fail(MessageActionError.InvalidInput)
        val scope = load(chatId, messageId)
        permit(scope.properties.canBeEdited && scope.message.content.editable())
        active()
        when (val content = scope.message.content) {
            is MessageText -> {
                if (text.isBlank()) fail(MessageActionError.InvalidInput)
                td.send(EditMessageText(
                    chatId = chatId,
                    messageId = messageId,
                    inputMessageContent = InputMessageText(text = FormattedText(text = text)),
                ))
            }
            is MessagePhoto -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageVideo -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageAnimation -> td.send(editCaption(chatId, messageId, text, content.showCaptionAboveMedia))
            is MessageAudio, is MessageDocument, is MessageVoiceNote ->
                td.send(editCaption(chatId, messageId, text, false))
            else -> fail(MessageActionError.PermissionDenied)
        }
        active()
    }

    override suspend fun deleteMessages(chatId: Long, messageIds: List<Long>, scope: MessageDeleteScope) = checked {
        if (messageIds.isEmpty() || messageIds.size > 50) fail(MessageActionError.InvalidInput)
        val ids = messageIds.distinct().sorted()
        for (id in ids) permit(scope in load(chatId, id).deleteScopes())
        active()
        td.send(DeleteMessages(chatId = chatId, messageIds = ids, revoke = scope == MessageDeleteScope.Everyone))
        active()
    }

    override suspend fun forwardMessage(
        fromChatId: Long,
        messageId: Long,
        toChatId: Long,
        asCopy: Boolean,
    ): ForwardQueued = checked {
        if (toChatId == 0L) fail(MessageActionError.InvalidInput)
        active()
        val target = td.send(GetChat(chatId = toChatId))
        if (target.id != toChatId) fail(MessageActionError.NotFound)
        // The destination picker accepts chats, not thread IDs. Do not silently use the wrong topic.
        permit(target.type.knownNonSecret())
        (target.type as? ChatTypeSupergroup)?.let { type ->
            val group = td.send(GetSupergroup(supergroupId = type.supergroupId))
            permit(group.id == type.supergroupId && !group.isForum && !group.isDirectMessagesGroup)
        }
        val source = load(fromChatId, messageId)
        permit(source.canExport() && source.properties.canBeForwarded && (!asCopy || source.properties.canBeCopied))
        active()
        val messages = td.send(ForwardMessages(
            chatId = toChatId,
            fromChatId = fromChatId,
            messageIds = listOf(messageId),
            options = unpaidOptions(),
            sendCopy = asCopy,
            removeCaption = false,
        )).messages
        active()
        val result = messages.singleOrNull { it != null }?.takeIf { messages.size == 1 }
            ?: fail(MessageActionError.NotAccepted)
        if (result.chatId != toChatId || result.id <= 0L || result.sendingState is MessageSendingStateFailed) {
            fail(MessageActionError.NotAccepted)
        }
        ForwardQueued(result.chatId, result.id)
    }

    override suspend fun addReaction(chatId: Long, messageId: Long, emoji: String) = checked {
        if (emoji.isBlank() || emoji.length > 32) fail(MessageActionError.InvalidInput)
        val scope = load(chatId, messageId)
        permit(emoji in ordinaryOptions(scope.message))
        active()
        td.send(AddMessageReaction(
            chatId = chatId,
            messageId = messageId,
            reactionType = ReactionTypeEmoji(emoji),
            isBig = false,
            updateRecentReactions = true,
        ))
        active()
    }

    override suspend fun removeReaction(chatId: Long, messageId: Long, emoji: String) = checked {
        if (emoji.isBlank() || emoji.length > 32) fail(MessageActionError.InvalidInput)
        val scope = load(chatId, messageId)
        permit(scope.message.interactionInfo?.reactions?.reactions.orEmpty().any {
            it.isChosen && (it.type as? ReactionTypeEmoji)?.emoji == emoji
        })
        active()
        td.send(RemoveMessageReaction(
            chatId = chatId,
            messageId = messageId,
            reactionType = ReactionTypeEmoji(emoji),
        ))
        active()
    }

    override suspend fun reactions(chatId: Long, messageId: Long): List<MessageReactionSummary> = checked {
        val message = message(chatId, messageId)
        active()
        message.interactionInfo?.reactions?.reactions.orEmpty().mapNotNull { reaction ->
            if (reaction.totalCount <= 0) return@mapNotNull null
            when (val type = reaction.type) {
                is ReactionTypeEmoji -> MessageReactionSummary(type.emoji, reaction.totalCount, reaction.isChosen)
                is ReactionTypeCustomEmoji -> MessageReactionSummary(
                    "", reaction.totalCount, reaction.isChosen, type.customEmojiId, MessageReactionKind.Custom,
                )
                is ReactionTypePaid -> MessageReactionSummary(
                    "", reaction.totalCount, reaction.isChosen, kind = MessageReactionKind.Paid,
                )
                else -> null
            }
        }
    }

    override suspend fun replyPreview(chatId: Long, messageId: Long): ReplyPreview = checked {
        val scope = load(chatId, messageId)
        permit(scope.properties.canBeReplied || scope.properties.canBeEdited)
        // Preview text is never exported. Avoid caching protected content in the composer.
        val content = scope.message.content
        val preview = if (scope.canExport() || scope.properties.canBeEdited) content.copyableText().orEmpty() else ""
        val senderName = when (val sender = scope.message.senderId) {
            is MessageSenderUser -> {
                val user = td.send(GetUser(userId = sender.userId))
                listOf(user.firstName, user.lastName).filter(String::isNotBlank).joinToString(" ")
            }
            is MessageSenderChat -> td.send(GetChat(chatId = sender.chatId)).title
            else -> ""
        }
        active()
        ReplyPreview(scope.message.id, senderName, preview)
    }

    override suspend fun copyText(chatId: Long, messageId: Long): String = checked {
        val scope = load(chatId, messageId)
        permit(scope.properties.canBeCopied && scope.canExport())
        active()
        scope.message.content.copyableText() ?: fail(MessageActionError.InvalidInput)
    }

    private data class Scope(val message: Message, val chat: Chat, val properties: MessageProperties) {
        fun canExport(): Boolean = chat.type.knownNonSecret() && !chat.hasProtectedContent &&
            message.canBeSaved && properties.canBeSaved &&
            !properties.hasProtectedContentByCurrentUser && !properties.hasProtectedContentByOtherUser &&
            message.selfDestructType == null && message.selfDestructIn <= 0.0 &&
            message.ephemeralContent == null && message.ephemeralMessageId == 0 &&
            message.restrictionInfo == null

        fun deleteScopes(): Set<MessageDeleteScope> = buildSet {
            // TDLib always revokes in supergroups, channels and secret chats regardless of this flag.
            if (properties.canBeDeletedOnlyForSelf &&
                (chat.type is ChatTypePrivate || chat.type is ChatTypeBasicGroup)) add(MessageDeleteScope.LocalOnly)
            if (properties.canBeDeletedForAllUsers) add(MessageDeleteScope.Everyone)
        }
    }

    private suspend fun load(chatId: Long, messageId: Long): Scope {
        val message = message(chatId, messageId)
        val chat = td.send(GetChat(chatId = chatId))
        if (chat.id != chatId) fail(MessageActionError.NotFound)
        val properties = td.send(GetMessageProperties(chatId = chatId, messageId = messageId))
        active()
        return Scope(message, chat, properties)
    }

    private suspend fun message(chatId: Long, messageId: Long): Message {
        if (chatId == 0L || messageId <= 0L) fail(MessageActionError.InvalidInput)
        active()
        val message = td.send(GetMessage(chatId = chatId, messageId = messageId))
        if (message.chatId != chatId || message.id != messageId) fail(MessageActionError.NotFound)
        return message
    }

    private suspend fun ordinaryOptions(message: Message): List<String> {
        val options = td.send(GetMessageAvailableReactions(chatId = message.chatId, messageId = message.id, rowSize = 8))
        return (options.topReactions + options.recentReactions + options.popularReactions).asSequence()
            .filter { !it.needsPremium }
            .mapNotNull { (it.type as? ReactionTypeEmoji)?.emoji?.takeIf { value -> value.isNotBlank() && value.length <= 32 } }
            .distinct().take(24).toList()
    }

    private suspend fun active() {
        currentCoroutineContext().ensureActive()
        if (td.authorizationState.value !is AuthorizationStateReady) fail(MessageActionError.PermissionDenied)
    }

    private suspend inline fun <T> checked(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: TdException) {
        fail(when (e.code) {
            401, 403 -> MessageActionError.PermissionDenied
            404 -> MessageActionError.NotFound
            400 -> MessageActionError.InvalidInput
            else -> MessageActionError.Unavailable
        })
    }

    private fun editCaption(chatId: Long, messageId: Long, text: String, above: Boolean) =
        EditMessageCaption(chatId = chatId, messageId = messageId, caption = FormattedText(text = text), showCaptionAboveMedia = above)
}

private fun unpaidOptions() = MessageSendOptions(paidMessageStarCount = 0, allowPaidBroadcast = false)
private fun permit(allowed: Boolean) { if (!allowed) fail(MessageActionError.PermissionDenied) }
private fun fail(reason: MessageActionError): Nothing = throw MessageActionException(reason)

private fun ChatType.knownNonSecret(): Boolean =
    this is ChatTypePrivate || this is ChatTypeBasicGroup || this is ChatTypeSupergroup

private fun MessageContent.editable(): Boolean =
    this is MessageText || this is MessagePhoto || this is MessageVideo || this is MessageAnimation ||
        this is MessageAudio || this is MessageDocument || this is MessageVoiceNote

private fun MessageContent.copyableText(): String? = when (this) {
    is MessageText -> text.text
    is MessagePhoto -> caption.text
    is MessageVideo -> caption.text
    is MessageAnimation -> caption.text
    is MessageAudio -> caption.text
    is MessageDocument -> caption.text
    is MessageVoiceNote -> caption.text
    else -> null
}?.takeIf(String::isNotBlank)
