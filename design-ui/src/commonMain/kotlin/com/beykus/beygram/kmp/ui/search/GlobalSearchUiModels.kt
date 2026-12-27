package com.beykus.beygram.kmp.ui.search

import androidx.compose.runtime.Immutable
import com.beykus.beygram.kmp.ui.UiMediaRef

enum class UiSearchCategory { All, Chats, Public, Messages, Media }

enum class UiSearchMediaKind { Media, Files, Links, Voice, Music }

enum class UiSearchChatType { Private, Group, Channel }

enum class UiSearchPeriod { Any, Week, Month }

@Immutable
data class UiGlobalSearchFilter(
    val kind: UiSearchMediaKind? = null,
    val chatType: UiSearchChatType? = null,
    val period: UiSearchPeriod = UiSearchPeriod.Any,
) {
    fun activeCount(impliedKind: UiSearchMediaKind? = null): Int {
        val explicitKind = kind?.takeIf { it != impliedKind }
        return listOfNotNull(
            explicitKind,
            chatType,
            period.takeIf { it != UiSearchPeriod.Any },
        ).size
    }
}

@Immutable
data class UiSearchChatResult(
    val id: Long,
    val title: String,
    val avatar: UiMediaRef? = null,
    val isGroup: Boolean = false,
    val isChannel: Boolean = false,
    val isBot: Boolean = false,
    val isPublic: Boolean = false,
    val subtitle: String? = null,
)

@Immutable
data class UiSearchMessageResult(
    val chatId: Long,
    val messageId: Long,
    val chatTitle: String,
    val chatAvatar: UiMediaRef? = null,
    val senderName: String = "",
    val preview: String,
    val dateLabel: String = "",
    val mediaLabel: String? = null,
    val navigationAllowed: Boolean = true,
)

@Immutable
data class UiSearchSourceStatus(
    val loading: Boolean = false,
    val failed: Boolean = false,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val moreFailed: Boolean = false,
)

@Immutable
data class UiGlobalSearchState(
    val query: String = "",
    val category: UiSearchCategory = UiSearchCategory.All,
    val filter: UiGlobalSearchFilter = UiGlobalSearchFilter(),
    val filtersExpanded: Boolean = false,
    val offline: Boolean = false,
    val recentChats: List<UiSearchChatResult> = emptyList(),
    val chats: List<UiSearchChatResult> = emptyList(),
    val chatsStatus: UiSearchSourceStatus = UiSearchSourceStatus(),
    val publicChats: List<UiSearchChatResult> = emptyList(),
    val publicStatus: UiSearchSourceStatus = UiSearchSourceStatus(),
    val messages: List<UiSearchMessageResult> = emptyList(),
    val messagesStatus: UiSearchSourceStatus = UiSearchSourceStatus(),
)

data class UiGlobalSearchActions(
    val onQueryChange: (String) -> Unit,
    val onSelectCategory: (UiSearchCategory) -> Unit,
    val onFilterChange: (UiGlobalSearchFilter) -> Unit = {},
    val onToggleFiltersExpanded: (() -> Unit)? = null,
    val onOpenChat: (UiSearchChatResult) -> Unit = {},
    val onOpenPublicChat: (UiSearchChatResult) -> Unit = {},
    val onOpenMessage: (chatId: Long, messageId: Long) -> Unit = { _, _ -> },
    val onLoadMoreChats: () -> Unit = {},
    val onLoadMoreMessages: () -> Unit = {},
    val onRetryChats: () -> Unit = {},
    val onRetryPublic: () -> Unit = {},
    val onRetryMessages: () -> Unit = {},
    /** Enter in the search field: run the search immediately and open the first result. */
    val onSubmitSearch: (() -> Unit)? = null,
    val onClose: (() -> Unit)? = null,
    /** Optional shared guarded action for pointer and accessibility invocation. */
    val tryOpenMessage: ((chatId: Long, messageId: Long) -> Boolean)? = null,
)

@Immutable
data class UiGlobalSearchLabels(
    val title: String,
    val searchPlaceholder: String,
    val clear: String,
    val close: String,
    val filters: String,
    val resetFilters: String,
    val offlineBanner: String,
    val recentSection: String,
    val idleHint: String,
    val chatsSection: String,
    val publicSection: String,
    val messagesSection: String,
    val mediaSection: String,
    val categoryAll: String,
    val categoryChats: String,
    val categoryPublic: String,
    val categoryMessages: String,
    val categoryMedia: String,
    val allTypes: String,
    val allChats: String,
    val anyPeriod: String,
    val kindLabels: Map<UiSearchMediaKind, String>,
    val chatTypeLabels: Map<UiSearchChatType, String>,
    val periodLabels: Map<UiSearchPeriod, String>,
    val privateChat: String,
    val groupChat: String,
    val channelChat: String,
    val botChat: String,
    val publicScope: String,
    val loading: String,
    val emptyChats: String,
    val emptyPublic: String,
    val emptyMessages: String,
    val failedSource: String,
    val failedMore: String,
    val retry: String,
    val showAll: String,
    val showMore: String,
    val attachmentFallback: String,
    val openMessageAction: String = "Open message",
) {
    companion object {
        val English = UiGlobalSearchLabels(
            title = "Search",
            searchPlaceholder = "Search chats, @username, messages",
            clear = "Clear",
            close = "Back",
            filters = "Filters",
            resetFilters = "Reset",
            offlineBanner = "Waiting for network — showing local results",
            recentSection = "Recent",
            idleHint = "Enter a name, @username, t.me link, or message text.",
            chatsSection = "Chats",
            publicSection = "Global results",
            messagesSection = "Messages",
            mediaSection = "Media",
            categoryAll = "All",
            categoryChats = "Chats",
            categoryPublic = "Global",
            categoryMessages = "Messages",
            categoryMedia = "Media",
            allTypes = "All types",
            allChats = "All chats",
            anyPeriod = "Any time",
            kindLabels = mapOf(
                UiSearchMediaKind.Media to "Media",
                UiSearchMediaKind.Files to "Files",
                UiSearchMediaKind.Links to "Links",
                UiSearchMediaKind.Voice to "Voice",
                UiSearchMediaKind.Music to "Music",
            ),
            chatTypeLabels = mapOf(
                UiSearchChatType.Private to "Private",
                UiSearchChatType.Group to "Groups",
                UiSearchChatType.Channel to "Channels",
            ),
            periodLabels = mapOf(
                UiSearchPeriod.Any to "Any time",
                UiSearchPeriod.Week to "Past week",
                UiSearchPeriod.Month to "Past month",
            ),
            privateChat = "Private chat",
            groupChat = "Group",
            channelChat = "Channel",
            botChat = "Bot",
            publicScope = "Public",
            loading = "Searching…",
            emptyChats = "No matching chats",
            emptyPublic = "No public results",
            emptyMessages = "No matching messages",
            failedSource = "Search failed",
            failedMore = "Couldn't load more results",
            retry = "Retry",
            showAll = "Show all",
            showMore = "Show more",
            attachmentFallback = "Attachment",
        )

        val Russian = UiGlobalSearchLabels(
            title = "Поиск",
            searchPlaceholder = "Поиск чатов, @username, сообщений",
            clear = "Очистить",
            close = "Назад",
            filters = "Фильтры",
            resetFilters = "Сбросить",
            offlineBanner = "Нет сети — показаны локальные результаты",
            recentSection = "Недавние",
            idleHint = "Введите имя, @username, ссылку t.me или текст сообщения.",
            chatsSection = "Чаты",
            publicSection = "Глобальный поиск",
            messagesSection = "Сообщения",
            mediaSection = "Медиа",
            categoryAll = "Все",
            categoryChats = "Чаты",
            categoryPublic = "Глобальные",
            categoryMessages = "Сообщения",
            categoryMedia = "Медиа",
            allTypes = "Все типы",
            allChats = "Все чаты",
            anyPeriod = "За всё время",
            kindLabels = mapOf(
                UiSearchMediaKind.Media to "Медиа",
                UiSearchMediaKind.Files to "Файлы",
                UiSearchMediaKind.Links to "Ссылки",
                UiSearchMediaKind.Voice to "Голосовые",
                UiSearchMediaKind.Music to "Музыка",
            ),
            chatTypeLabels = mapOf(
                UiSearchChatType.Private to "Личные",
                UiSearchChatType.Group to "Группы",
                UiSearchChatType.Channel to "Каналы",
            ),
            periodLabels = mapOf(
                UiSearchPeriod.Any to "За всё время",
                UiSearchPeriod.Week to "За неделю",
                UiSearchPeriod.Month to "За месяц",
            ),
            privateChat = "Личный чат",
            groupChat = "Группа",
            channelChat = "Канал",
            botChat = "Бот",
            publicScope = "Публичный",
            loading = "Поиск…",
            emptyChats = "Чаты не найдены",
            emptyPublic = "Публичные чаты не найдены",
            emptyMessages = "Сообщений не найдено",
            failedSource = "Не удалось выполнить поиск",
            failedMore = "Не удалось загрузить ещё",
            retry = "Повторить",
            showAll = "Показать все",
            showMore = "Показать ещё",
            attachmentFallback = "Вложение",
            openMessageAction = "Открыть найденное сообщение",
        )
    }
}
