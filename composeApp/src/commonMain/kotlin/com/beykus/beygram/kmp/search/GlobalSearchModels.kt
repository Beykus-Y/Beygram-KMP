package com.beykus.beygram.kmp.search

import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef

/**
 * Normalized query parsed from a single search input.
 * Supports plain text, `@username`, and `t.me/username` / `telegram.me/username` links.
 */
data class GlobalSearchQuery(
    val raw: String,
    val publicText: String,
    val username: String?,
) {
    val hasText: Boolean get() = raw.isNotBlank()
}

private val AT_USERNAME = Regex("^@([A-Za-z][A-Za-z0-9_]{0,63})$")
private val TELEGRAM_PROFILE_LINK = Regex(
    "(?i)^(?:https?://)?(?:www\\.)?(?:t\\.me|telegram\\.me)/(?:@)?([A-Za-z][A-Za-z0-9_]{0,63})/?$"
)

fun parseGlobalSearchQuery(raw: String): GlobalSearchQuery {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return GlobalSearchQuery(raw = "", publicText = "", username = null)
    val linkCandidate = trimmed.substringBefore('?').substringBefore('#')
    val username = AT_USERNAME.matchEntire(trimmed)?.groupValues?.get(1)
        ?: TELEGRAM_PROFILE_LINK.matchEntire(linkCandidate)?.groupValues?.get(1)
    return GlobalSearchQuery(
        raw = trimmed,
        publicText = username ?: trimmed,
        username = username,
    )
}

enum class GlobalSearchMediaKind { Media, Files, Links, Voice, Music }

enum class GlobalSearchChatType { Private, Group, Channel }

enum class GlobalSearchPeriod(private val seconds: Long?) {
    Any(null),
    Week(7 * 24 * 60 * 60L),
    Month(30 * 24 * 60 * 60L);

    fun minDate(nowSeconds: Long): Int? =
        seconds?.let { (nowSeconds - it).coerceAtLeast(0L).toInt() }
}

data class GlobalSearchFilter(
    val kind: GlobalSearchMediaKind? = null,
    val chatType: GlobalSearchChatType? = null,
    val period: GlobalSearchPeriod = GlobalSearchPeriod.Any,
)

data class GlobalSearchChatItem(
    val id: Long,
    val title: String,
    val avatar: ChatMediaRef? = null,
    val isGroup: Boolean = false,
    val isChannel: Boolean = false,
    val isBot: Boolean = false,
    val isSecret: Boolean = false,
    val isPublic: Boolean = false,
    val subtitle: String? = null,
    val canShowMessagePreview: Boolean = false,
)

data class GlobalSearchMessageHit(
    val chatId: Long,
    val messageId: Long,
    val text: String,
    val senderName: String = "",
    val dateSeconds: Long = 0L,
    val mediaKind: ChatMediaKind? = null,
)

data class GlobalSearchPage<T>(
    val items: List<T>,
    val totalCount: Int,
)

data class GlobalMessageSearchPage(
    val messages: List<GlobalSearchMessageHit>,
    val chats: Map<Long, GlobalSearchChatItem>,
    val nextOffset: String,
)

data class GlobalSearchRequest(val query: String, val generation: Long)

fun isCurrentSearch(requestedQuery: String, currentQuery: String): Boolean =
    requestedQuery.trim() == currentQuery.trim()

fun isStaleGlobalSearchRequest(
    request: GlobalSearchRequest,
    currentQuery: String,
    currentGeneration: Long,
): Boolean = !isCurrentSearch(request.query, currentQuery) || request.generation != currentGeneration

fun <T, K> appendDistinctBy(existing: List<T>, incoming: List<T>, key: (T) -> K): List<T> {
    val seen = existing.mapTo(HashSet()) { key(it) }
    val result = existing.toMutableList()
    for (item in incoming) {
        if (seen.add(key(item))) result.add(item)
    }
    return result
}

fun mergeGlobalChatResults(
    existing: List<GlobalSearchChatItem>,
    incoming: List<GlobalSearchChatItem>,
): List<GlobalSearchChatItem> = appendDistinctBy(existing, incoming) { it.id }

/**
 * Isolated gateway contract for TDLib global search across chats, public chats, and messages.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface GlobalSearchGateway {
    suspend fun searchGlobalChats(query: String, limit: Int = 20): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        Result.failure(UnsupportedOperationException("Global search unavailable"))

    suspend fun searchGlobalPublicChats(query: String): Result<GlobalSearchPage<GlobalSearchChatItem>> =
        Result.failure(UnsupportedOperationException("Global search unavailable"))

    suspend fun searchGlobalMessages(
        query: String,
        offset: String = "",
        filter: GlobalSearchFilter = GlobalSearchFilter(),
        limit: Int = 20,
    ): Result<GlobalMessageSearchPage> =
        Result.failure(UnsupportedOperationException("Global search unavailable"))
}

internal expect fun currentEpochSeconds(): Long
