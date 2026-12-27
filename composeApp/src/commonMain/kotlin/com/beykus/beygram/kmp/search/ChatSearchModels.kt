package com.beykus.beygram.kmp.search

import com.beykus.beygram.kmp.HistoryPage
import kotlinx.coroutines.flow.StateFlow

/** The same TDLib attachment kinds the Android reference supports in a chat. */
enum class ChatSearchKind { Media, Files, Links, Voice, Music }

data class ChatSearchCriteria(val query: String = "", val kind: ChatSearchKind? = null) {
    val active: Boolean get() = query.isNotBlank() || kind != null
}

data class ChatSearchHit(val chatId: Long, val messageId: Long, val text: String, val dateSeconds: Long)
data class ChatSearchPage(val hits: List<ChatSearchHit>, val nextFromMessageId: Long, val totalCount: Int)
data class ChatSearchWindow(val chatId: Long, val targetId: Long, val page: HistoryPage, val previewVersion: Long = 0L)

interface ChatSearchGateway {
    val chatSearchIdentityVerified: StateFlow<Boolean>
    val chatSearchOwnerRevision: StateFlow<Long>
    suspend fun openChatSearch(chatId: Long): ChatSearchSession?
    /** A global hit has no selected-chat authority yet. Native implementations
     * must bind the current positive owner and the exact search probe. */
    suspend fun openGlobalMessageSearch(chatId: Long, ownerRevision: Long): ChatSearchSession? = null
}

interface ChatSearchSession {
    val chatId: Long
    val ownerRevision: Long
    fun isCurrent(): Boolean
    suspend fun search(criteria: ChatSearchCriteria, fromMessageId: Long = 0): ChatSearchPage
    /** Missing/revoked targets return null; never claim an adjacent message is the requested hit. */
    suspend fun window(messageId: Long): ChatSearchWindow?
    /** A cross-chat handoff may wait for a route/draft transition after the read. */
    suspend fun isWindowCurrent(window: ChatSearchWindow): Boolean =
        isCurrent() && window.chatId == chatId && window.page.rows.any { it.id == window.targetId }
    /** Sticky native revocation for an admitted global historical context. */
    val privacyRevoked: StateFlow<Boolean>? get() = null
    fun closeGlobalContext() {}
    val supportsHistoricalPaging: Boolean get() = false
    suspend fun olderPage(before: Long): HistoryPage = HistoryPage(emptyList())
    suspend fun refreshRow(messageId: Long): com.beykus.beygram.kmp.TextRow? = null
}

internal class ChatSearchOwnerChanged : IllegalStateException("Аккаунт изменился")

/** Preserve the native continuation even when a filtered page has no visible matches. */
internal fun nextChatSearchCursor(previous: Long, next: Long, seen: Set<Long>): Long =
    next.takeIf { it > 0 && it != previous && it !in seen } ?: 0L
