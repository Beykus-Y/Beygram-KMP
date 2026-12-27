package com.beykus.beygram.kmp.pinned

import kotlinx.coroutines.flow.StateFlow

/** An account-bound, chat-scoped native pinned-message view. No media or send authority. */
interface PinnedMessagesGateway {
    val pinnedOwner: StateFlow<Long?>
    val pinnedOwnerRevision: StateFlow<Long>
    suspend fun openPinnedMessages(chatId: Long, ownerRevision: Long): PinnedMessagesSession?
}

data class PinnedRow(val id: Long, val preview: String, val outgoing: Boolean, val pinned: Boolean) {
    override fun toString() = "PinnedRow(id=$id, pinned=$pinned)"
}
data class PinnedPage(val rows: List<PinnedRow>, val nextId: Long)
data class PinnedContext(val targetId: Long, val rows: List<PinnedRow>)
data class PinTarget(val row: PinnedRow, val revision: Long)

interface PinnedMessagesSession {
    val chatId: Long
    /** Even revisions are stable, odd revisions hide data during a relevant native update. */
    val revision: StateFlow<Long>
    fun isCurrent(): Boolean
    fun isRevisionCurrent(version: Long): Boolean
    suspend fun page(fromId: Long = 0L, query: String = ""): PinnedPage?
    suspend fun context(messageId: Long): PinnedContext?
    suspend fun inspect(messageId: Long): PinTarget?
    /** Explicit confirmation only; rechecks the expected pin state and native right before dispatch. */
    suspend fun setPinned(target: PinTarget)
    suspend fun close()
}

class PinnedViewChanged : IllegalStateException("Pinned-message context changed")
