package com.beykus.beygram.kmp.drafts

import kotlinx.coroutines.flow.StateFlow

enum class TextDraftStatus { Loading, Synced, Pending, Unsupported, Failed }

/** Plain text only. Never include a user's unsent text in diagnostics. */
data class TextDraftView(val text: String = "", val revision: Long = 0, val status: TextDraftStatus = TextDraftStatus.Loading) {
    override fun toString() = "TextDraftView(revision=$revision, status=$status)"
}

interface ChatDraftGateway {
    val draftIdentityVerified: StateFlow<Boolean>
    val draftOwnerRevision: StateFlow<Long>
    suspend fun openTextDraft(chatId: Long, ownerRevision: Long): TextDraftSession?
}

interface TextDraftSession {
    val state: StateFlow<TextDraftView>
    fun isCurrent(): Boolean
    suspend fun setHistoricalHold(held: Boolean): Boolean = !held
    fun edit(text: String)
    /** Explicit user Send/Reply only. Native dispatch is bound to the exact editor snapshot. */
    suspend fun submit(revision: Long, text: String, replyTo: Long? = null)
    fun retry()
    fun close()
}
