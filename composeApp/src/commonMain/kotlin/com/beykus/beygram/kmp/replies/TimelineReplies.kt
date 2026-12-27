package com.beykus.beygram.kmp.replies

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Metadata-only, same-chat reply. No media reference or navigation capability. */
class TimelineReplyQuote internal constructor(
    val title: String,
    val text: String,
    internal val proof: ReplyQuoteProof,
) {
    override fun toString() = "TimelineReplyQuote(redacted)"
}

internal data class ReplyQuoteProof(
    val token: Any,
    val source: Long,
    val target: Long,
    val sourceRevision: Long,
    val targetRevision: Long,
    val sharedDenialsAt: Long,
)

data class ReplyViewRevision(val receipt: Long, val media: Long, val sharedDenials: Long)

sealed interface ReplyPreviewFetch {
    data class Found(val quote: TimelineReplyQuote) : ReplyPreviewFetch
    data object Omit : ReplyPreviewFetch
    data object Retry : ReplyPreviewFetch
}

interface TimelineReplyGateway {
    val replyOwner: StateFlow<Long?>
    val replyProbe: StateFlow<Long>
    suspend fun openTimelineReplies(chatId: Long, ownerProbe: Long): TimelineReplySession?
}

interface TimelineReplySession {
    val changes: Flow<ReplyViewRevision>
    fun revisionNow(): ReplyViewRevision
    fun isCurrent(): Boolean
    fun isStable(): Boolean
    /** Privacy and exact native row revisions still authorize this metadata. */
    fun retains(quote: TimelineReplyQuote): Boolean
    suspend fun preview(source: Long, target: Long): ReplyPreviewFetch
    suspend fun close()
}
