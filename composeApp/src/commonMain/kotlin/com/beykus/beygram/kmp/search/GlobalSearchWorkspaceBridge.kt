package com.beykus.beygram.kmp.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ui.search.GlobalSearchPane
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchActions
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchFilter
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchLabels
import com.beykus.beygram.kmp.ui.search.UiGlobalSearchState
import com.beykus.beygram.kmp.ui.search.UiSearchCategory
import com.beykus.beygram.kmp.ui.search.UiSearchChatResult
import com.beykus.beygram.kmp.ui.search.UiSearchChatType
import com.beykus.beygram.kmp.ui.search.UiSearchMediaKind
import com.beykus.beygram.kmp.ui.search.UiSearchMessageResult
import com.beykus.beygram.kmp.ui.search.UiSearchPeriod
import com.beykus.beygram.kmp.ui.search.UiSearchSourceStatus
import com.beykus.beygram.kmp.workspaceRef
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val SEARCH_DEBOUNCE_MILLIS = 350L
private const val SEARCH_PAGE_SIZE = 20

/**
 * Stateful session holder for [GlobalSearchWorkspaceHost].
 * Keeps query, generation guard, independent source paging, and message offsets across recompositions.
 */
class GlobalSearchSessionState(initialQuery: String = "") {
    var query by mutableStateOf(initialQuery)
    var category by mutableStateOf(UiSearchCategory.All)
    var filter by mutableStateOf(GlobalSearchFilter())
    var filtersExpanded by mutableStateOf(false)
    var generation by mutableLongStateOf(0L)

    var chats by mutableStateOf<List<GlobalSearchChatItem>>(emptyList())
    var chatsLoading by mutableStateOf(false)
    var chatsFailed by mutableStateOf(false)
    var chatsLimit by mutableIntStateOf(SEARCH_PAGE_SIZE)
    var chatsHasMore by mutableStateOf(false)
    var chatsLoadingMore by mutableStateOf(false)
    var chatsMoreFailed by mutableStateOf(false)
    var chatsRetryVersion by mutableIntStateOf(0)

    var publicChats by mutableStateOf<List<GlobalSearchChatItem>>(emptyList())
    var publicLoading by mutableStateOf(false)
    var publicFailed by mutableStateOf(false)
    var publicRetryVersion by mutableIntStateOf(0)

    var messageHits by mutableStateOf<List<GlobalSearchMessageHit>>(emptyList())
    var messageChats by mutableStateOf<Map<Long, GlobalSearchChatItem>>(emptyMap())
    var messagesNextOffset by mutableStateOf("")
    var messagesLoading by mutableStateOf(false)
    var messagesFailed by mutableStateOf(false)
    var messagesLoadingMore by mutableStateOf(false)
    var messagesMoreFailed by mutableStateOf(false)
    var messagesRetryVersion by mutableIntStateOf(0)

    internal var chatsMoreJob: Job? = null
    internal var messagesMoreJob: Job? = null

    fun reset(newQuery: String = "") {
        generation++
        query = newQuery.take(GLOBAL_SEARCH_QUERY_LIMIT)
        category = UiSearchCategory.All
        filter = GlobalSearchFilter()
        filtersExpanded = false
        clearResults()
    }
    fun setVisibleQuery(value: String) {
        val next = value.take(GLOBAL_SEARCH_QUERY_LIMIT)
        if (next == query) return
        generation++
        query = next
        clearResults()
    }
    fun setVisibleFilter(value: GlobalSearchFilter) {
        if (value == filter) return
        filter = value
        messagesRetryVersion++
        clearMessages()
    }
    private fun clearResults() {
        chatsMoreJob?.cancel()
        chats = emptyList()
        chatsLoading = false
        chatsFailed = false
        chatsLimit = SEARCH_PAGE_SIZE
        chatsHasMore = false
        chatsLoadingMore = false
        chatsMoreFailed = false
        publicChats = emptyList()
        publicLoading = false
        publicFailed = false
        clearMessages()
    }
    private fun clearMessages() {
        messagesMoreJob?.cancel()
        messageHits = emptyList()
        messageChats = emptyMap()
        messagesNextOffset = ""
        messagesLoading = false
        messagesFailed = false
        messagesLoadingMore = false
        messagesMoreFailed = false
    }
}

/**
 * Drop-in Compose host wiring [GlobalSearchGateway] to [GlobalSearchPane].
 */
@Composable
fun GlobalSearchWorkspaceHost(
    gateway: GlobalSearchGateway,
    modifier: Modifier = Modifier,
    session: GlobalSearchSessionState = remember(gateway) { GlobalSearchSessionState() },
    recentChats: List<GlobalSearchChatItem> = emptyList(),
    offline: Boolean = false,
    labels: UiGlobalSearchLabels = UiGlobalSearchLabels.English,
    onOpenChat: (GlobalSearchChatItem) -> Unit = {},
    onOpenPublicChat: (GlobalSearchChatItem) -> Unit = {},
    onOpenMessage: (chatId: Long, messageId: Long) -> Unit = { _, _ -> },
    onClose: (() -> Unit)? = null,
    visible: Boolean = true,
) {
    if (!visible) return
    DisposableEffect(gateway, session) { onDispose { session.reset() } }
    val scope = rememberCoroutineScope()
    val offlineNow by rememberUpdatedState(offline)
    val safeRecent = remember(recentChats) { recentChats.filter { !it.isSecret }.take(GLOBAL_SEARCH_CHAT_LIMIT_MAX) }
    fun chatSource() = !offlineNow && session.category in listOf(UiSearchCategory.All, UiSearchCategory.Chats)
    fun publicSource() = !offlineNow && session.category in listOf(UiSearchCategory.All, UiSearchCategory.Public)
    fun messageSource() = !offlineNow && session.category in listOf(UiSearchCategory.All, UiSearchCategory.Messages, UiSearchCategory.Media)
    val parsedQuery = remember(session.query) { parseGlobalSearchQuery(session.query) }

    // Debounced local+server chat search
    LaunchedEffect(gateway, offline, session.category, session.query, session.generation, session.chatsRetryVersion) {
        session.chatsMoreJob?.cancel()
        session.chatsLoadingMore = false
        session.chatsMoreFailed = false
        session.chatsLimit = SEARCH_PAGE_SIZE
        session.chatsHasMore = false
        session.chatsFailed = false
        val reqQuery = session.query
        val reqGen = session.generation
        if (reqQuery.isBlank()) {
            session.chats = emptyList()
            session.chatsLoading = false
            return@LaunchedEffect
        }
        if (!chatSource()) { session.chats = emptyList(); session.chatsLoading = false; return@LaunchedEffect }
        val isCurrent = {
            chatSource() && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)
        }
        session.chatsLoading = true
        try {
            delay(SEARCH_DEBOUNCE_MILLIS)
            if (!isCurrent()) return@LaunchedEffect
            gateway.searchGlobalChats(parsedQuery.publicText, SEARCH_PAGE_SIZE)
                .onSuccess { page ->
                    if (isCurrent()) {
                        session.chats = page.items
                        session.chatsHasMore = maxOf(page.totalCount, page.items.size) > SEARCH_PAGE_SIZE
                    }
                }
                .onFailure { if (isCurrent()) session.chatsFailed = true }
        } finally {
            if (isCurrent()) session.chatsLoading = false
        }
    }

    // Debounced public chat search
    LaunchedEffect(gateway, offline, session.category, session.query, session.generation, session.publicRetryVersion) {
        session.publicFailed = false
        val reqQuery = session.query
        val reqGen = session.generation
        if (reqQuery.isBlank()) {
            session.publicChats = emptyList()
            session.publicLoading = false
            return@LaunchedEffect
        }
        if (!publicSource()) { session.publicChats = emptyList(); session.publicLoading = false; return@LaunchedEffect }
        val isCurrent = {
            publicSource() && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)
        }
        session.publicLoading = true
        try {
            delay(SEARCH_DEBOUNCE_MILLIS)
            if (!isCurrent()) return@LaunchedEffect
            gateway.searchGlobalPublicChats(reqQuery)
                .onSuccess { page -> if (isCurrent()) session.publicChats = page.items }
                .onFailure { if (isCurrent()) session.publicFailed = true }
        } finally {
            if (isCurrent()) session.publicLoading = false
        }
    }

    // Debounced global message search
    LaunchedEffect(gateway, offline, session.category, session.query, session.filter, session.generation, session.messagesRetryVersion) {
        session.messagesMoreJob?.cancel()
        session.messagesLoadingMore = false
        session.messagesMoreFailed = false
        session.messagesFailed = false
        val reqQuery = session.query
        val reqFilter = session.filter
        val reqVersion = session.messagesRetryVersion
        val reqGen = session.generation
        if (reqQuery.isBlank() || !messageSource()) {
            session.messageHits = emptyList()
            session.messageChats = emptyMap()
            session.messagesNextOffset = ""
            session.messagesLoading = false
            return@LaunchedEffect
        }
        val isCurrent = {
            messageSource() && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                session.filter == reqFilter && reqVersion == session.messagesRetryVersion
        }
        session.messagesLoading = true
        try {
            delay(SEARCH_DEBOUNCE_MILLIS)
            if (!isCurrent()) return@LaunchedEffect
            gateway.searchGlobalMessages(reqQuery, offset = "", filter = reqFilter, limit = SEARCH_PAGE_SIZE)
                .onSuccess { page ->
                    if (isCurrent()) {
                        session.messageHits = page.messages
                        session.messageChats = page.chats
                        session.messagesNextOffset = page.nextOffset
                    }
                }
                .onFailure { if (isCurrent()) session.messagesFailed = true }
        } finally {
            if (isCurrent()) session.messagesLoading = false
        }
    }

    val immediateLocalChats = remember(session.query, parsedQuery, safeRecent, session.chats) {
        if (session.query.isBlank()) emptyList()
        else {
            val cachedMatches = safeRecent.filter {
                parsedQuery.publicText.isNotBlank() && it.title.contains(parsedQuery.publicText, ignoreCase = true)
            }
            mergeGlobalChatResults(cachedMatches, session.chats)
        }
    }

    val uiState = UiGlobalSearchState(
        query = session.query,
        category = session.category,
        filter = session.filter.toUiFilter(),
        filtersExpanded = session.filtersExpanded,
        offline = offline,
        recentChats = safeRecent.map { it.toUiSearchChat() },
        chats = immediateLocalChats.map { it.toUiSearchChat() },
        chatsStatus = UiSearchSourceStatus(
            loading = session.chatsLoading,
            failed = session.chatsFailed,
            hasMore = session.chatsHasMore && session.chatsLimit < GLOBAL_SEARCH_CHAT_LIMIT_MAX,
            loadingMore = session.chatsLoadingMore,
            moreFailed = session.chatsMoreFailed,
        ),
        publicChats = session.publicChats.map { it.toUiSearchChat() },
        publicStatus = UiSearchSourceStatus(
            loading = session.publicLoading,
            failed = session.publicFailed,
        ),
        messages = session.messageHits.map { hit ->
            val chat = session.messageChats[hit.chatId]
            UiSearchMessageResult(
                chatId = hit.chatId,
                messageId = hit.messageId,
                chatTitle = chat?.title ?: "Chat #${hit.chatId}",
                chatAvatar = chat?.avatar?.workspaceRef(),
                senderName = hit.senderName,
                preview = hit.text,
                dateLabel = "",
                mediaLabel = hit.mediaKind?.toUiMediaLabel(),
            )
        },
        messagesStatus = UiSearchSourceStatus(
            loading = session.messagesLoading,
            failed = session.messagesFailed,
            hasMore = session.messagesNextOffset.isNotEmpty(),
            loadingMore = session.messagesLoadingMore,
            moreFailed = session.messagesMoreFailed,
        ),
    )

     val actions = UiGlobalSearchActions(
        onQueryChange = session::setVisibleQuery,
        onSelectCategory = { session.category = it },
        onFilterChange = { session.setVisibleFilter(it.toDomainFilter()) },
        onToggleFiltersExpanded = { session.filtersExpanded = !session.filtersExpanded },
        onOpenChat = { ui ->
            val match = immediateLocalChats.firstOrNull { it.id == ui.id } ?: safeRecent.firstOrNull { it.id == ui.id }
            if (match != null && !match.isSecret) onOpenChat(match)
        },
        onOpenPublicChat = { ui ->
            val match = session.publicChats.firstOrNull { it.id == ui.id }
            if (publicSource() && match != null && !match.isSecret) onOpenPublicChat(match)
        },
        onOpenMessage = { chatId, messageId ->
            if (messageSource() && session.messageChats[chatId]?.canShowMessagePreview == true &&
                session.messageHits.any { it.chatId == chatId && it.messageId == messageId }) onOpenMessage(chatId, messageId)
        },
        onLoadMoreChats = {
            if (chatSource() && !session.chatsLoadingMore && session.chatsHasMore) {
                val reqQuery = session.query
                val reqGen = session.generation
                val nextLimit = (session.chatsLimit + SEARCH_PAGE_SIZE).coerceAtMost(GLOBAL_SEARCH_CHAT_LIMIT_MAX)
                session.chatsLoadingMore = true
                session.chatsMoreFailed = false
                session.chatsMoreJob?.cancel()
                session.chatsMoreJob = scope.launch {
                    try {
                        gateway.searchGlobalChats(parseGlobalSearchQuery(reqQuery).publicText, nextLimit)
                            .onSuccess { page ->
                                if (!isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)) {
                                    session.chats = mergeGlobalChatResults(session.chats, page.items)
                                    session.chatsLimit = nextLimit
                                    session.chatsHasMore = maxOf(page.totalCount, session.chats.size) > nextLimit &&
                                        nextLimit < GLOBAL_SEARCH_CHAT_LIMIT_MAX
                                }
                            }
                            .onFailure {
                                if (!isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)) {
                                    session.chatsMoreFailed = true
                                }
                            }
                    } finally {
                        if (!isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)) {
                            session.chatsLoadingMore = false
                        }
                    }
                }
            }
        },
        onLoadMoreMessages = {
            if (messageSource() && !session.messagesLoadingMore && session.messagesNextOffset.isNotEmpty() &&
                session.messageHits.size < GLOBAL_SEARCH_HIT_LIMIT) {
                val reqQuery = session.query
                val reqFilter = session.filter
                val reqVersion = session.messagesRetryVersion
                val reqGen = session.generation
                val reqOffset = session.messagesNextOffset
                session.messagesLoadingMore = true
                session.messagesMoreFailed = false
                session.messagesMoreJob?.cancel()
                session.messagesMoreJob = scope.launch {
                    try {
                        gateway.searchGlobalMessages(reqQuery, reqOffset, reqFilter, SEARCH_PAGE_SIZE)
                            .onSuccess { page ->
                                val same = messageSource() && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                                    session.filter == reqFilter && reqVersion == session.messagesRetryVersion
                                if (same) {
                                    session.messageHits = appendDistinctBy(session.messageHits, page.messages) { it.chatId to it.messageId }
                                        .take(GLOBAL_SEARCH_HIT_LIMIT)
                                    val retained = session.messageHits.map { it.chatId }.toSet()
                                    session.messageChats = (session.messageChats + page.chats).filterKeys { it in retained }
                                    session.messagesNextOffset = page.nextOffset.takeIf {
                                        it != reqOffset && session.messageHits.size < GLOBAL_SEARCH_HIT_LIMIT
                                    }.orEmpty()
                                }
                            }
                            .onFailure {
                                if (!isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)) {
                                    session.messagesMoreFailed = true
                                }
                            }
                    } finally {
                        if (!isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)) {
                            session.messagesLoadingMore = false
                        }
                    }
                }
            }
        },
        onRetryChats = { session.chatsRetryVersion++ },
        onRetryPublic = { session.publicRetryVersion++ },
        onRetryMessages = { session.messagesRetryVersion++ },
        onClose = onClose?.let { dismiss -> { session.reset(); dismiss() } },
    )

    GlobalSearchPane(
        state = uiState,
        actions = actions,
        modifier = modifier,
        labels = labels,
    )
}

private fun GlobalSearchChatItem.toUiSearchChat() = UiSearchChatResult(
    id = id,
    title = title,
    avatar = avatar?.workspaceRef(),
    isGroup = isGroup,
    isChannel = isChannel,
    isBot = isBot,
    isPublic = isPublic,
    subtitle = subtitle,
)

private fun GlobalSearchFilter.toUiFilter() = UiGlobalSearchFilter(
    kind = when (kind) {
        GlobalSearchMediaKind.Media -> UiSearchMediaKind.Media
        GlobalSearchMediaKind.Files -> UiSearchMediaKind.Files
        GlobalSearchMediaKind.Links -> UiSearchMediaKind.Links
        GlobalSearchMediaKind.Voice -> UiSearchMediaKind.Voice
        GlobalSearchMediaKind.Music -> UiSearchMediaKind.Music
        null -> null
    },
    chatType = when (chatType) {
        GlobalSearchChatType.Private -> UiSearchChatType.Private
        GlobalSearchChatType.Group -> UiSearchChatType.Group
        GlobalSearchChatType.Channel -> UiSearchChatType.Channel
        null -> null
    },
    period = when (period) {
        GlobalSearchPeriod.Any -> UiSearchPeriod.Any
        GlobalSearchPeriod.Week -> UiSearchPeriod.Week
        GlobalSearchPeriod.Month -> UiSearchPeriod.Month
    },
)

private fun UiGlobalSearchFilter.toDomainFilter() = GlobalSearchFilter(
    kind = when (kind) {
        UiSearchMediaKind.Media -> GlobalSearchMediaKind.Media
        UiSearchMediaKind.Files -> GlobalSearchMediaKind.Files
        UiSearchMediaKind.Links -> GlobalSearchMediaKind.Links
        UiSearchMediaKind.Voice -> GlobalSearchMediaKind.Voice
        UiSearchMediaKind.Music -> GlobalSearchMediaKind.Music
        null -> null
    },
    chatType = when (chatType) {
        UiSearchChatType.Private -> GlobalSearchChatType.Private
        UiSearchChatType.Group -> GlobalSearchChatType.Group
        UiSearchChatType.Channel -> GlobalSearchChatType.Channel
        null -> null
    },
    period = when (period) {
        UiSearchPeriod.Any -> GlobalSearchPeriod.Any
        UiSearchPeriod.Week -> GlobalSearchPeriod.Week
        UiSearchPeriod.Month -> GlobalSearchPeriod.Month
    },
)

private fun ChatMediaKind.toUiMediaLabel(): String = when (this) {
    ChatMediaKind.Photo -> "Photo"
    ChatMediaKind.Voice -> "Voice message"
    ChatMediaKind.Audio -> "Audio"
    ChatMediaKind.Document -> "Document"
    ChatMediaKind.Avatar, ChatMediaKind.Thumbnail -> "Media"
}
