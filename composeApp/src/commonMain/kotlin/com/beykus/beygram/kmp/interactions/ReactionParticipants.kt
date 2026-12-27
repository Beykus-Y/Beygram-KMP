package com.beykus.beygram.kmp.interactions

import kotlinx.coroutines.flow.StateFlow

/** A public, non-paid native reaction type. Null filter means all ordinary reactions. */
sealed interface ParticipantReaction {
    data class Emoji(val value: String) : ParticipantReaction
    data class Custom(val id: Long) : ParticipantReaction
}

data class ReactionParticipantRow(val key: String, val name: String, val reaction: ParticipantReaction)
data class ReactionParticipantsPage(val rows: List<ReactionParticipantRow>, val nextOffset: String)

interface ReactionParticipantsGateway {
    val reactionParticipantsOwner: StateFlow<Long?>
    val reactionParticipantsProbe: StateFlow<Long>
    suspend fun openReactionParticipants(chatId: Long, messageId: Long, probe: Long): ReactionParticipantsSession?
}

/** One native receipt + one chat and message. A changed receipt retires the displayed page. */
interface ReactionParticipantsSession {
    val version: StateFlow<Long>
    fun isCurrent(version: Long): Boolean
    suspend fun page(filter: ParticipantReaction?, offset: String, version: Long): ReactionParticipantsPage?
    suspend fun close()
}
