package com.beykus.beygram.kmp.search

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.PreviewConcealmentSource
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

    // Stamp the actual published page, not merely the currently typed query.
    // A previous page or retained UI row cannot authorize a different query,
    // including leave-and-return to the identical text/filter.
    internal var messageRequestVersion by mutableLongStateOf(0L)
    internal var publishedMessageVersion by mutableLongStateOf(-1L)
    internal var messagePublication by mutableLongStateOf(0L)
        private set
    var messagePreviewVersion by mutableLongStateOf(0L)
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

    internal fun invalidateMessageRows() {
        messagesMoreJob?.cancel()
        messageRequestVersion++
        publishedMessageVersion = -1L
        messagePublication++
        messageHits = emptyList()
        messageChats = emptyMap()
        messagesNextOffset = ""
    }

    internal fun publishMessages(page: GlobalMessageSearchPage, requestVersion: Long, append: Boolean = false) {
        if (requestVersion != messageRequestVersion) return
        if (!append) { messagesMoreJob?.cancel(); messagesLoadingMore = false; messagesMoreFailed = false }
        messageHits = if (append) appendDistinctBy(messageHits, page.messages) { it.chatId to it.messageId } else page.messages
        messageChats = if (append) messageChats + page.chats else page.chats
        messagesNextOffset = page.nextOffset
        publishedMessageVersion = requestVersion
        messagePublication++
    }

    internal fun selectMessage(chatId: Long, messageId: Long, publication: Long = messagePublication): GlobalSearchSelection? {
        if (chatId == 0L || messageId <= 0L || publication != messagePublication || publishedMessageVersion != messageRequestVersion) return null
        val chat = messageChats[chatId]?.takeIf { it.id == chatId && !it.isSecret } ?: return null
        val hit = messageHits.firstOrNull { it.chatId == chatId && it.messageId == messageId && it.navigationAllowed } ?: return null
        return GlobalSearchSelection(hit, chat, generation, query, filter, messageRequestVersion, messagePublication, messagePreviewVersion)
    }

    internal fun isCurrent(selection: GlobalSearchSelection): Boolean =
        generation == selection.generation && query == selection.query && filter == selection.filter &&
            selection.version == messageRequestVersion && publishedMessageVersion == selection.version &&
            selection.publication == messagePublication && selection.previewVersion == messagePreviewVersion &&
            messageHits.any { it == selection.hit } && messageChats[selection.hit.chatId] == selection.chat

    fun reset(newQuery: String = "") {
        chatsMoreJob?.cancel()
        messagesMoreJob?.cancel()
        generation++
        invalidateMessageRows()
        query = newQuery
        category = UiSearchCategory.All
        filter = GlobalSearchFilter()
        filtersExpanded = false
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
        messagePreviewVersion = 0L
        messageHits = emptyList()
        messageChats = emptyMap()
        messagesNextOffset = ""
        messagesLoading = false
        messagesFailed = false
        messagesLoadingMore = false
        messagesMoreFailed = false
    }
}

internal data class GlobalSearchSelection(
    val hit: GlobalSearchMessageHit, val chat: GlobalSearchChatItem,
    val generation: Long, val query: String, val filter: GlobalSearchFilter, val version: Long, val publication: Long,
    val previewVersion: Long,
)

/**
 * Drop-in Compose host wiring [GlobalSearchGateway] to [GlobalSearchPane].
 */
@Composable
fun GlobalSearchWorkspaceHost(
    gateway: GlobalSearchGateway,
    modifier: Modifier = Modifier,
    session: GlobalSearchSessionState = remember { GlobalSearchSessionState() },
    recentChats: List<GlobalSearchChatItem> = emptyList(),
    offline: Boolean = false,
    labels: UiGlobalSearchLabels = UiGlobalSearchLabels.Russian,
    onOpenChat: (GlobalSearchChatItem) -> Unit = {},
    onOpenPublicChat: (GlobalSearchChatItem) -> Unit = {},
    onOpenMessage: (chatId: Long, messageId: Long) -> Unit = { _, _ -> },
    onClose: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val parsedQuery = remember(session.query) { parseGlobalSearchQuery(session.query) }
    val previews = (gateway as? PreviewConcealmentSource)?.previewConcealment
    val previewVersion = previews?.collectAsState()?.value?.version ?: 0L
    fun previewsCurrent(version: Long) = (previews?.value?.version ?: 0L) == version
    val previewsVisible = session.messagePreviewVersion == previewVersion

    // Debounced local+server chat search
    LaunchedEffect(session, session.query, session.generation, session.chatsRetryVersion) {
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
        val isCurrent = {
            !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)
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
    LaunchedEffect(session, session.query, session.generation, session.publicRetryVersion) {
        session.publicFailed = false
        val reqQuery = session.query
        val reqGen = session.generation
        if (reqQuery.isBlank()) {
            session.publicChats = emptyList()
            session.publicLoading = false
            return@LaunchedEffect
        }
        val isCurrent = {
            !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation)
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
    LaunchedEffect(session, session.query, session.filter, session.generation, session.messagesRetryVersion, session.messageRequestVersion, previewVersion) {
        if (!previewsCurrent(previewVersion)) return@LaunchedEffect
        session.messagesMoreJob?.cancel()
        session.messagesLoadingMore = false
        session.messagesMoreFailed = false
        session.messagesFailed = false
        if (session.messagePreviewVersion != previewVersion) {
            session.invalidateMessageRows()
            session.messagePreviewVersion = previewVersion
            return@LaunchedEffect
        }
        val reqQuery = session.query
        val reqFilter = session.filter
        val reqGen = session.generation
        val reqVersion = session.messageRequestVersion
        if (reqQuery.isBlank()) {
            session.messageHits = emptyList()
            session.messageChats = emptyMap()
            session.messagesNextOffset = ""
            session.messagesLoading = false
            return@LaunchedEffect
        }
        val isCurrent = {
            !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                session.filter == reqFilter && session.messageRequestVersion == reqVersion && previewsCurrent(previewVersion)
        }
        session.messagesLoading = true
        try {
            delay(SEARCH_DEBOUNCE_MILLIS)
            if (!isCurrent()) return@LaunchedEffect
            gateway.searchGlobalMessages(reqQuery, offset = "", filter = reqFilter, limit = SEARCH_PAGE_SIZE)
                .onSuccess { page ->
                    if (isCurrent()) {
                        session.publishMessages(page, reqVersion)
                    }
                }
                .onFailure { if (isCurrent()) session.messagesFailed = true }
        } finally {
            if (isCurrent()) session.messagesLoading = false
        }
    }

    val immediateLocalChats = remember(session.query, parsedQuery, recentChats, session.chats) {
        if (session.query.isBlank()) emptyList()
        else {
            val cachedMatches = recentChats.filter {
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
        recentChats = recentChats.map { it.toUiSearchChat() },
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
        messages = session.messageHits.takeIf { previewsVisible && session.publishedMessageVersion == session.messageRequestVersion }.orEmpty().mapNotNull { hit ->
            val chat = session.messageChats[hit.chatId]?.takeIf { it.id == hit.chatId && !it.isSecret } ?: return@mapNotNull null
            if (hit.messageId <= 0L || hit.chatId == 0L) return@mapNotNull null
            UiSearchMessageResult(
                chatId = hit.chatId,
                messageId = hit.messageId,
                chatTitle = chat.title,
                chatAvatar = chat.avatar?.workspaceRef(),
                senderName = hit.senderName,
                preview = hit.text,
                dateLabel = "",
                mediaLabel = hit.mediaKind?.toUiMediaLabel(),
                navigationAllowed = hit.navigationAllowed,
            )
        },
        messagesStatus = UiSearchSourceStatus(
            loading = session.messagesLoading || (!previewsVisible && session.query.isNotBlank()),
            failed = previewsVisible && session.messagesFailed,
            hasMore = previewsVisible && session.messagesNextOffset.isNotEmpty(),
            loadingMore = previewsVisible && session.messagesLoadingMore,
            moreFailed = previewsVisible && session.messagesMoreFailed,
        ),
    )

    val chatItemById = remember(immediateLocalChats, session.publicChats) {
        (immediateLocalChats + session.publicChats).associateBy { it.id }
    }

    val displayedMessagePublication = session.messagePublication
    val displayedMessagePreview = session.messagePreviewVersion
    val openRenderedMessage: (Long, Long) -> Boolean = { chatId, messageId ->
        if (previewsCurrent(displayedMessagePreview) && session.messagePreviewVersion == displayedMessagePreview &&
            session.selectMessage(chatId, messageId, displayedMessagePublication) != null) {
            onOpenMessage(chatId, messageId)
            true
        } else false
    }
    val actions = UiGlobalSearchActions(
        onQueryChange = {
            if (session.query != it) { session.invalidateMessageRows(); session.query = it }
        },
        onSelectCategory = { session.category = it },
        onFilterChange = { ui ->
            val filter = ui.toDomainFilter()
            if (session.filter != filter) { session.invalidateMessageRows(); session.filter = filter }
        },
        onToggleFiltersExpanded = { session.filtersExpanded = !session.filtersExpanded },
        onOpenChat = { ui ->
            val match = chatItemById[ui.id] ?: recentChats.firstOrNull { it.id == ui.id }
            if (match != null) onOpenChat(match)
        },
        onOpenPublicChat = { ui ->
            val match = session.publicChats.firstOrNull { it.id == ui.id }
            if (match != null) onOpenPublicChat(match)
        },
        onOpenMessage = { chatId, messageId -> openRenderedMessage(chatId, messageId) },
        tryOpenMessage = openRenderedMessage,
        onLoadMoreChats = {
            if (!session.chatsLoadingMore && session.chatsHasMore) {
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
            if (previewsCurrent(session.messagePreviewVersion) && !session.messagesLoadingMore && session.messagesNextOffset.isNotEmpty() &&
                session.publishedMessageVersion == session.messageRequestVersion) {
                val reqPreview = session.messagePreviewVersion
                val reqQuery = session.query
                val reqFilter = session.filter
                val reqGen = session.generation
                val reqVersion = session.messageRequestVersion
                val reqPublication = session.messagePublication
                val reqOffset = session.messagesNextOffset
                session.messagesLoadingMore = true
                session.messagesMoreFailed = false
                session.messagesMoreJob?.cancel()
                session.messagesMoreJob = scope.launch {
                    try {
                        gateway.searchGlobalMessages(reqQuery, reqOffset, reqFilter, SEARCH_PAGE_SIZE)
                            .onSuccess { page ->
                                val same = !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                                    session.filter == reqFilter && previewsCurrent(reqPreview) && session.messageRequestVersion == reqVersion &&
                                    session.publishedMessageVersion == reqVersion && session.messagePublication == reqPublication
                                if (same) { session.messagesLoadingMore = false; session.publishMessages(page, reqVersion, append = true) }
                            }
                            .onFailure {
                                if (previewsCurrent(reqPreview) && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                                    session.filter == reqFilter && session.messageRequestVersion == reqVersion && session.publishedMessageVersion == reqVersion && session.messagePublication == reqPublication) {
                                    session.messagesMoreFailed = true
                                }
                            }
                    } finally {
                        if (previewsCurrent(reqPreview) && !isStaleGlobalSearchRequest(GlobalSearchRequest(reqQuery, reqGen), session.query, session.generation) &&
                                    session.filter == reqFilter && session.messageRequestVersion == reqVersion && session.publishedMessageVersion == reqVersion && session.messagePublication == reqPublication) {
                            session.messagesLoadingMore = false
                        }
                    }
                }
            }
        },
        onRetryChats = { session.chatsRetryVersion++ },
        onRetryPublic = { session.publicRetryVersion++ },
        onRetryMessages = { session.invalidateMessageRows(); session.messagesRetryVersion++ },
        onSubmitSearch = {
            val raw = session.query
            val submitted = raw.trim()
            if (submitted.isNotBlank()) {
                val reqGen = session.generation
                val reqFilter = session.filter
                val reqVersion = session.messageRequestVersion
                val reqPreview = previews?.value?.version ?: 0L
                scope.launch {
                    val parsed = parseGlobalSearchQuery(raw)
                    fun stillCurrent() = session.query.trim() == submitted && session.generation == reqGen &&
                        session.filter == reqFilter && session.messageRequestVersion == reqVersion && previewsCurrent(reqPreview)
                    if (!stillCurrent()) return@launch
                    val cached = if (parsed.publicText.isNotBlank()) recentChats.firstOrNull {
                        it.title.contains(parsed.publicText, ignoreCase = true)
                    } else null
                    val chat = cached ?: if (parsed.publicText.isNotBlank()) {
                        gateway.searchGlobalChats(parsed.publicText, 10).getOrNull()?.items?.firstOrNull()
                    } else null
                    if (!stillCurrent()) return@launch
                    if (chat != null) {
                        session.chats = mergeGlobalChatResults(listOfNotNull(cached), listOf(chat))
                        onOpenChat(chat)
                        return@launch
                    }
                    val messagePage = gateway.searchGlobalMessages(submitted, offset = "", filter = reqFilter, limit = 10).getOrNull()
                    if (!stillCurrent()) return@launch
                    if (messagePage != null) {
                        val firstMessage = messagePage.messages.firstOrNull { hit ->
                            hit.navigationAllowed && hit.messageId > 0L && messagePage.chats[hit.chatId]?.let { it.id == hit.chatId && !it.isSecret } == true
                        }
                        if (messagePage.messages.isNotEmpty()) {
                            session.messagePreviewVersion = reqPreview
                            session.publishMessages(messagePage, reqVersion)
                            if (firstMessage != null && session.selectMessage(firstMessage.chatId, firstMessage.messageId) != null)
                                onOpenMessage(firstMessage.chatId, firstMessage.messageId)
                            // A redacted result isn't an instruction to open another chat.
                            return@launch
                        }
                    }
                    val publicChat = gateway.searchGlobalPublicChats(submitted).getOrNull()?.items?.firstOrNull()
                    if (publicChat != null && stillCurrent()) onOpenPublicChat(publicChat)
                }
            }
        },
        onClose = onClose,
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
    ChatMediaKind.Photo -> "Фото"
    ChatMediaKind.Voice -> "Голосовое сообщение"
    ChatMediaKind.Audio -> "Аудио"
    ChatMediaKind.Document -> "Документ"
    ChatMediaKind.Avatar, ChatMediaKind.Thumbnail -> "Медиа"
}
