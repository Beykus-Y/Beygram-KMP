package com.beykus.beygram.kmp.interactions

import io.xbot.tdlib.api.*

internal class ReactionParticipantsChanged : IllegalStateException("Доступ к участникам изменился")

internal fun ParticipantReaction.nativeReaction(): ReactionType = when (this) {
    is ParticipantReaction.Emoji -> { require(value.isNotBlank() && value.length <= 64); ReactionTypeEmoji(value) }
    is ParticipantReaction.Custom -> { require(id > 0L); ReactionTypeCustomEmoji(id) }
}

internal fun ReactionType?.participantReaction(): ParticipantReaction? = when (this) {
    is ReactionTypeEmoji -> emoji.takeIf { it.isNotBlank() && it.length <= 64 }?.let { ParticipantReaction.Emoji(it) }
    is ReactionTypeCustomEmoji -> customEmojiId.takeIf { it > 0L }?.let { ParticipantReaction.Custom(it) }
    else -> null // paid and unknown reactions are never enumerated by this view
}

/** Unlike Ghost Memory this is not restricted to text/media types that can be retained. */
internal fun Message.canExposeReactionParticipants(): Boolean =
    canBeSaved && receiverId == null && selfDestructType == null && ephemeralContent == null &&
        restrictionInfo == null && autoDeleteIn == 0.0 && selfDestructIn == 0.0 &&
        schedulingState == null && sendingState == null &&
        when (val payload = content) {
            is MessagePhoto -> !payload.isSecret
            is MessageVideo -> !payload.isSecret
            is MessageAnimation -> !payload.isSecret
            is MessageVideoNote -> !payload.isSecret
            else -> true
        }

internal fun Message.canListReactionParticipants(): Boolean = canExposeReactionParticipants() &&
    interactionInfo?.reactions?.canGetAddedReactions == true

/** Same native page size and order as Stable Android. No avatar/media leases or mutations. */
internal suspend fun readReactionParticipants(
    chatId: Long, messageId: Long, filter: ParticipantReaction?, offset: String,
    dispatch: suspend (TdFunction<out TdObject>) -> TdObject,
    resolveSender: suspend (TdFunction<out TdObject>) -> TdObject?,
    stillCurrent: () -> Boolean,
    receiptFilters: Set<ParticipantReaction>?,
    chatAllowed: (Chat) -> Boolean,
    rowAllowed: (Message) -> Boolean,
    denyRow: suspend () -> Unit,
    denySummary: suspend (Set<ParticipantReaction>) -> Unit,
): ReactionParticipantsPage? {
    require(chatId != 0L && messageId > 0L && offset.length <= 1024)
    val nativeFilter = filter?.nativeReaction()
    fun checkCurrent() { if (!stillCurrent()) throw ReactionParticipantsChanged() }
    checkCurrent()
    val chat = dispatch(GetChat(chatId = chatId)) as Chat
    if (chat.id != chatId || !chatAllowed(chat)) return null
    val target = dispatch(GetMessage(chatId = chatId, messageId = messageId)) as Message
    if (target.chatId != chatId || target.id != messageId) return null
    if (!target.canExposeReactionParticipants()) { denyRow(); return null }
    if (!rowAllowed(target)) return null
    if (!target.canListReactionParticipants()) { denySummary(emptySet()); return null }
    fun Message.listableFilters(): Set<ParticipantReaction> =
        interactionInfo?.reactions?.reactions.orEmpty().mapNotNull { reaction ->
            if (reaction.totalCount > 0) reaction.type.participantReaction() else null
        }.toSet().let { native -> receiptFilters?.let { native intersect it } ?: native }
    val initialFilters = target.listableFilters()
    if (initialFilters.isEmpty() || (filter != null && filter !in initialFilters) ||
        (receiptFilters != null && !initialFilters.containsAll(receiptFilters))) {
        denySummary(initialFilters)
        return null
    }
    checkCurrent()
    val page = dispatch(GetMessageAddedReactions(chatId = chatId, messageId = messageId,
        reactionType = nativeFilter, offset = offset, limit = 40)) as AddedReactions
    checkCurrent()
    require(page.reactions.size <= 40) { "Unexpected reaction page size" }
    val seen = mutableSetOf<Pair<String, ParticipantReaction>>()
    val names = mutableMapOf<String, String?>()
    val rows = mutableListOf<ReactionParticipantRow>()
    for (added in page.reactions.filterNotNull()) {
        val reaction = added.type.participantReaction() ?: continue
        if (reaction !in initialFilters || (filter != null && reaction != filter)) continue
        val sender = added.senderId
        val key = when (sender) {
            is MessageSenderUser -> sender.userId.takeIf { it > 0L }?.let { "user:$it" }
            is MessageSenderChat -> sender.chatId.takeIf { it != 0L }?.let { "chat:$it" }
            else -> null
        } ?: continue
        if (!seen.add(key to reaction)) continue
        checkCurrent()
        val name = if (names.containsKey(key)) names[key] else {
            val label = when (sender) {
                is MessageSenderUser -> {
                    val user = resolveSender(GetUser(userId = sender.userId)) as? User
                    if (user == null || user.id != sender.userId || !user.haveAccess || user.type is UserTypeDeleted) null
                    else listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ").take(256)
                }
                is MessageSenderChat -> {
                    val source = resolveSender(GetChat(chatId = sender.chatId)) as? Chat
                    if (source == null || source.id != sender.chatId || source.type is ChatTypeSecret || source.hasProtectedContent ||
                        source.messageAutoDeleteTime != 0) null else source.title.take(256)
                }
                else -> null
            }
            names[key] = label
            label
        }
        checkCurrent()
        rows += ReactionParticipantRow(key, name?.takeIf { it.isNotBlank() } ?: "Недоступный участник", reaction)
    }
    // A native capability can change while resolving names, even before an
    // update arrives. Re-check the exact original chat and target, not a nearby row.
    val finalChat = dispatch(GetChat(chatId = chatId)) as Chat
    if (finalChat.id != chatId || !chatAllowed(finalChat)) return null
    val finalMessage = dispatch(GetMessage(chatId = chatId, messageId = messageId)) as Message
    if (finalMessage.chatId != chatId || finalMessage.id != messageId) return null
    if (!finalMessage.canExposeReactionParticipants()) { denyRow(); return null }
    if (!rowAllowed(finalMessage)) return null
    if (!finalMessage.canListReactionParticipants()) { denySummary(emptySet()); return null }
    val finalFilters = finalMessage.listableFilters()
    if (finalFilters != initialFilters || (filter != null && filter !in finalFilters)) {
        denySummary(initialFilters intersect finalFilters)
        return null
    }
    checkCurrent()
    return ReactionParticipantsPage(rows, page.nextOffset.takeIf { it.length <= 1024 && it != offset }.orEmpty())
}
