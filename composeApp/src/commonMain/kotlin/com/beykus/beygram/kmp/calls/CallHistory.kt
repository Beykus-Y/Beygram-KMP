package com.beykus.beygram.kmp.calls

import kotlinx.coroutines.flow.StateFlow

enum class CallHistoryStatus { Answered, Missed, Declined, NoAnswer }

/** Read-only metadata; neither a file reference nor permission to initiate a call. */
data class CallHistoryRow(
    val chatId: Long,
    val messageId: Long,
    val title: String,
    val outgoing: Boolean,
    val video: Boolean,
    val status: CallHistoryStatus,
    val durationSeconds: Int,
    val dateSeconds: Long,
) {
    override fun toString() = "CallHistoryRow(redacted)"
}

data class CallHistoryState(
    val rows: List<CallHistoryRow> = emptyList(),
    val loading: Boolean = false,
    val loadedOnce: Boolean = false,
    val canLoadMore: Boolean = false,
    val failed: Boolean = false,
    val limitReached: Boolean = false,
) {
    override fun toString() = "CallHistoryState(count=${rows.size}, loading=$loading, failed=$failed)"
}

interface CallHistoryGateway {
    val callHistoryOwner: StateFlow<Long?>
    /** Advances on every authorization probe, including Ready-to-Ready. */
    val callHistoryProbe: StateFlow<Long>
    /** A privacy receipt invalidates the displayed snapshot before any suspending handler. */
    val callHistoryRevision: StateFlow<Long>
    suspend fun openCallHistory(ownerProbe: Long): CallHistorySession?
}

interface CallHistorySession {
    val state: StateFlow<CallHistoryState>
    fun isCurrent(): Boolean
    /** Fetches the first page or the exact continuation previously returned by TDLib. */
    suspend fun loadMore()
    fun close()
}

internal class CallHistoryChanged : IllegalStateException("История звонков изменилась")
