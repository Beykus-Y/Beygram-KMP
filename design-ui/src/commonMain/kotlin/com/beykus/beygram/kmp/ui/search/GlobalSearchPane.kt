package com.beykus.beygram.kmp.ui.search

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.WorkspaceAvatar
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.workspaceSurface

private const val PREVIEW_ROWS_IN_ALL = 3

internal fun searchFiltersApplyTo(category: UiSearchCategory): Boolean = when (category) {
    UiSearchCategory.All, UiSearchCategory.Messages, UiSearchCategory.Media -> true
    UiSearchCategory.Chats, UiSearchCategory.Public -> false
}

/**
 * Highlights matching occurrences of [query] inside [preview] without altering text casing.
 */
fun highlightedSearchPreview(preview: String, query: String, accent: Color): AnnotatedString {
    val needle = query.trim()
    if (needle.isEmpty()) return AnnotatedString(preview)
    return buildAnnotatedString {
        var cursor = 0
        while (cursor < preview.length) {
            val found = preview.indexOf(needle, cursor, ignoreCase = true)
            if (found < 0) break
            append(preview.substring(cursor, found))
            withStyle(SpanStyle(color = accent, fontWeight = FontWeight.Bold)) {
                append(preview.substring(found, found + needle.length))
            }
            cursor = found + needle.length
        }
        append(preview.substring(cursor))
    }
}

/**
 * Isolated global search screen/panel supporting local & server chat search, public chat discovery,
 * global message search with media/type/period filters, and pagination.
 */
@Composable
fun GlobalSearchPane(
    state: UiGlobalSearchState,
    actions: UiGlobalSearchActions,
    modifier: Modifier = Modifier,
    labels: UiGlobalSearchLabels = UiGlobalSearchLabels.Russian,
) {
    val p = workspacePalette.current
    val listState = rememberLazyListState()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var localFiltersExpanded by remember { mutableStateOf(state.filtersExpanded) }
    val filtersExpanded = if (actions.onToggleFiltersExpanded != null) state.filtersExpanded else localFiltersExpanded

    val inAll = state.category == UiSearchCategory.All
    val showChats = inAll || state.category == UiSearchCategory.Chats
    val showPublic = inAll || state.category == UiSearchCategory.Public
    val showMessages = inAll || state.category == UiSearchCategory.Messages || state.category == UiSearchCategory.Media

    val impliedKind = if (state.category == UiSearchCategory.Media) UiSearchMediaKind.Media else null
    val activeFilterCount = state.filter.activeCount(impliedKind)
    val filterBarVisible = state.query.isNotBlank() && searchFiltersApplyTo(state.category)

    fun openFirstResult() {
        state.chats.firstOrNull()?.let { actions.onOpenChat(it); return }
        state.messages.firstOrNull()?.let { actions.onOpenMessage(it.chatId, it.messageId); return }
        state.publicChats.firstOrNull()?.let { actions.onOpenPublicChat(it) }
    }

    fun submitSearch(dismissKeyboard: Boolean = false) {
        if (state.query.isBlank()) return
        if (dismissKeyboard) {
            focus.clearFocus(force = true)
            keyboard?.hide()
        }
        val onSubmit = actions.onSubmitSearch
        if (onSubmit != null) onSubmit() else openFirstResult()
    }

    fun clearOrClose() {
        if (state.query.isNotEmpty()) actions.onQueryChange("") else actions.onClose?.invoke()
    }

    BoxWithConstraints(modifier.fillMaxSize().background(p.background)) {
    // When the IME or split screen reduces vertical space, fixed categories,
    // filters and banners must not consume the entire result viewport.
    val scrollControls = maxHeight < 420.dp
    Column(Modifier.fillMaxSize()) {
        // Top search input bar
        Row(
            modifier = Modifier.fillMaxWidth().workspaceBar().padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            actions.onClose?.let { close ->
                TextButton(onClick = close) {
                    Text(labels.close, color = p.accentInk)
                }
            }
            OutlinedTextField(
                value = state.query,
                onValueChange = actions.onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    .testTag("globalSearchField")
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.Enter, Key.NumPadEnter -> {
                                submitSearch()
                                true
                            }
                            Key.Escape -> {
                                clearOrClose()
                                true
                            }
                            else -> false
                        }
                    },
                placeholder = { Text(labels.searchPlaceholder, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                shape = RoundedCornerShape(workspaceGeometry().searchRadius),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitSearch(dismissKeyboard = true) }),
                trailingIcon = if (state.query.isNotEmpty()) {
                    {
                        TextButton(onClick = { actions.onQueryChange("") }) {
                            Text(labels.clear, color = p.accentInk, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                } else null,
            )
        }

        val searchControls: @Composable () -> Unit = {
        // Category chips
        SearchChipRow(
            options = listOf(
                UiSearchCategory.Chats to labels.categoryChats,
                UiSearchCategory.Public to labels.categoryPublic,
                UiSearchCategory.Messages to labels.categoryMessages,
                UiSearchCategory.Media to labels.categoryMedia,
            ),
            selected = state.category.takeIf { it != UiSearchCategory.All },
            allLabel = labels.categoryAll,
            onSelect = { chosen ->
                val next = chosen ?: UiSearchCategory.All
                actions.onSelectCategory(next)
                if (next == UiSearchCategory.Media && state.filter.kind == null) {
                    actions.onFilterChange(state.filter.copy(kind = UiSearchMediaKind.Media))
                }
            },
        )

        // Message filters
        if (filterBarVisible) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = {
                        val toggle = actions.onToggleFiltersExpanded
                        if (toggle != null) toggle() else localFiltersExpanded = !localFiltersExpanded
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    val countSuffix = if (activeFilterCount > 0) " · $activeFilterCount" else ""
                    Text(
                        text = labels.filters + countSuffix + if (filtersExpanded) " ▲" else " ▼",
                        color = p.accentInk,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                if (activeFilterCount > 0) {
                    TextButton(
                        onClick = { actions.onFilterChange(UiGlobalSearchFilter(kind = impliedKind)) },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text(labels.resetFilters, color = p.muted, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
            if (filtersExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SearchChipRow(
                        options = UiSearchMediaKind.entries.map { it to (labels.kindLabels[it] ?: it.name) },
                        selected = state.filter.kind,
                        allLabel = labels.allTypes,
                        onSelect = { actions.onFilterChange(state.filter.copy(kind = it)) },
                    )
                    SearchChipRow(
                        options = UiSearchChatType.entries.map { it to (labels.chatTypeLabels[it] ?: it.name) },
                        selected = state.filter.chatType,
                        allLabel = labels.allChats,
                        onSelect = { actions.onFilterChange(state.filter.copy(chatType = it)) },
                    )
                    SearchChipRow(
                        options = UiSearchPeriod.entries.filter { it != UiSearchPeriod.Any }
                            .map { it to (labels.periodLabels[it] ?: it.name) },
                        selected = state.filter.period.takeIf { it != UiSearchPeriod.Any },
                        allLabel = labels.anyPeriod,
                        onSelect = { actions.onFilterChange(state.filter.copy(period = it ?: UiSearchPeriod.Any)) },
                    )
                }
            }
        }

        if (state.offline) {
            Text(
                text = labels.offlineBanner,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.soft)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        }
        if (!scrollControls) searchControls()

        // Results surface
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .workspaceSurface(RoundedCornerShape(workspaceGeometry().cardRadius), p.surface, outline = workspaceGeometry().classic, elevated = false)
                .testTag("globalSearchResultsCard"),
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("globalSearchResultsList"),
                state = listState,
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                if (scrollControls) item("compact-search-controls") { searchControls() }
                if (state.query.isBlank()) {
                    item("recent-header") {
                        SectionHeader(labels.recentSection, count = null, loading = false)
                    }
                    if (state.recentChats.isEmpty()) {
                        item("idle-hint") {
                            Text(
                                text = labels.idleHint,
                                color = p.muted,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    } else {
                        val recent = state.recentChats.take(12)
                        itemsIndexed(recent, key = { _, chat -> "recent:${chat.id}" }) { index, chat ->
                            SearchChatRow(chat, labels) { actions.onOpenChat(chat) }
                            if (index < recent.lastIndex) RowDivider(p.line)
                        }
                    }
                } else {
                    if (showChats) {
                        val chatRows = if (inAll) state.chats.take(PREVIEW_ROWS_IN_ALL) else state.chats
                        val hasMoreInAll = state.chats.size > PREVIEW_ROWS_IN_ALL || state.chatsStatus.hasMore
                        item("chats-header") {
                            SectionHeader(
                                title = labels.chatsSection,
                                count = settledCount(state.chats.size, state.chatsStatus),
                                loading = state.chatsStatus.loading && state.chats.isNotEmpty(),
                            )
                        }
                        itemsIndexed(chatRows, key = { _, chat -> "chat:${chat.id}" }) { index, chat ->
                            SearchChatRow(chat, labels) { actions.onOpenChat(chat) }
                            if (index < chatRows.lastIndex) RowDivider(p.line)
                        }
                        if (state.chats.isEmpty() || state.chatsStatus.failed) {
                            item("chats-state") {
                                SourceStatusRow(
                                    status = state.chatsStatus,
                                    emptyText = labels.emptyChats,
                                    failedText = labels.failedSource,
                                    loadingText = labels.loading,
                                    retryText = labels.retry,
                                    onRetry = actions.onRetryChats,
                                )
                            }
                        }
                        if (state.chats.isNotEmpty()) {
                            if (inAll && hasMoreInAll) {
                                item("chats-all") {
                                    ShowAllButton(labels.showAll) { actions.onSelectCategory(UiSearchCategory.Chats) }
                                }
                            } else if (!inAll && state.chatsStatus.hasMore) {
                                item("chats-more") {
                                    LoadMoreRow(
                                        loading = state.chatsStatus.loadingMore,
                                        failed = state.chatsStatus.moreFailed,
                                        loadingText = labels.loading,
                                        moreText = labels.showMore,
                                        failedText = labels.failedMore,
                                        onClick = actions.onLoadMoreChats,
                                    )
                                }
                            }
                        }
                    }

                    if (showPublic) {
                        val publicRows = if (inAll) state.publicChats.take(PREVIEW_ROWS_IN_ALL) else state.publicChats
                        item("public-header") {
                            SectionHeader(
                                title = labels.publicSection,
                                count = settledCount(state.publicChats.size, state.publicStatus),
                                loading = state.publicStatus.loading && state.publicChats.isNotEmpty(),
                            )
                        }
                        itemsIndexed(publicRows, key = { _, chat -> "public:${chat.id}" }) { index, chat ->
                            SearchChatRow(chat, labels) { actions.onOpenPublicChat(chat) }
                            if (index < publicRows.lastIndex) RowDivider(p.line)
                        }
                        if (state.publicChats.isEmpty() || state.publicStatus.failed) {
                            item("public-state") {
                                SourceStatusRow(
                                    status = state.publicStatus,
                                    emptyText = labels.emptyPublic,
                                    failedText = labels.failedSource,
                                    loadingText = labels.loading,
                                    retryText = labels.retry,
                                    onRetry = actions.onRetryPublic,
                                )
                            }
                        }
                        if (inAll && state.publicChats.size > PREVIEW_ROWS_IN_ALL) {
                            item("public-all") {
                                ShowAllButton(labels.showAll) { actions.onSelectCategory(UiSearchCategory.Public) }
                            }
                        }
                    }

                    if (showMessages) {
                        val msgRows = if (inAll) state.messages.take(PREVIEW_ROWS_IN_ALL) else state.messages
                        val hasMoreInAll = state.messages.size > PREVIEW_ROWS_IN_ALL || state.messagesStatus.hasMore
                        item("messages-header") {
                            SectionHeader(
                                title = if (state.category == UiSearchCategory.Media) labels.mediaSection else labels.messagesSection,
                                count = settledCount(state.messages.size, state.messagesStatus),
                                loading = state.messagesStatus.loading && state.messages.isNotEmpty(),
                            )
                        }
                        itemsIndexed(msgRows, key = { _, msg -> "msg:${msg.chatId}:${msg.messageId}" }) { index, msg ->
                            SearchMessageRow(
                                message = msg,
                                query = state.query,
                                labels = labels,
                                onClick = {
                                    actions.tryOpenMessage?.invoke(msg.chatId, msg.messageId)
                                        ?: run { actions.onOpenMessage(msg.chatId, msg.messageId); true }
                                },
                            )
                            if (index < msgRows.lastIndex) RowDivider(p.line)
                        }
                        if (state.messages.isEmpty() || state.messagesStatus.failed) {
                            item("messages-state") {
                                SourceStatusRow(
                                    status = state.messagesStatus,
                                    emptyText = labels.emptyMessages,
                                    failedText = labels.failedSource,
                                    loadingText = labels.loading,
                                    retryText = labels.retry,
                                    onRetry = actions.onRetryMessages,
                                )
                            }
                        }
                        if (state.messages.isNotEmpty()) {
                            if (inAll && hasMoreInAll) {
                                item("messages-all") {
                                    ShowAllButton(labels.showAll) { actions.onSelectCategory(UiSearchCategory.Messages) }
                                }
                            } else if (!inAll && state.messagesStatus.hasMore) {
                                item("messages-more") {
                                    LoadMoreRow(
                                        loading = state.messagesStatus.loadingMore,
                                        failed = state.messagesStatus.moreFailed,
                                        loadingText = labels.loading,
                                        moreText = labels.showMore,
                                        failedText = labels.failedMore,
                                        onClick = actions.onLoadMoreMessages,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

private fun settledCount(size: Int, status: UiSearchSourceStatus): Int? =
    if (size > 0 || (!status.loading && !status.failed)) size else null

@Composable
private fun RowDivider(lineColor: Color) {
    HorizontalDivider(
        modifier = Modifier.padding(start = 70.dp, end = 16.dp),
        thickness = 0.5.dp,
        color = lineColor,
    )
}

@Composable
private fun SectionHeader(title: String, count: Int?, loading: Boolean) {
    val p = workspacePalette.current
    val text = if (count == null) title else "$title ($count)"
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            color = p.muted,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.padding(start = 8.dp).size(15.dp),
                color = p.accent,
                strokeWidth = 1.5.dp,
            )
        }
    }
}

@Composable
private fun SourceStatusRow(
    status: UiSearchSourceStatus,
    emptyText: String,
    failedText: String,
    loadingText: String,
    retryText: String,
    onRetry: () -> Unit,
) {
    val p = workspacePalette.current
    val text = when {
        status.loading -> loadingText
        status.failed -> failedText
        else -> emptyText
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (status.loading) {
            CircularProgressIndicator(modifier = Modifier.size(14.dp), color = p.accent, strokeWidth = 1.5.dp)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            color = if (status.failed && !status.loading) MaterialTheme.colorScheme.error else p.muted,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f),
        )
        if (status.failed && !status.loading) {
            TextButton(onClick = onRetry, contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(retryText, color = p.accentInk, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun ShowAllButton(text: String, onClick: () -> Unit) {
    val p = workspacePalette.current
    TextButton(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    ) {
        Text(text, color = p.accentInk)
    }
}

@Composable
private fun LoadMoreRow(
    loading: Boolean,
    failed: Boolean,
    loadingText: String,
    moreText: String,
    failedText: String,
    onClick: () -> Unit,
) {
    val p = workspacePalette.current
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        TextButton(
            enabled = !loading,
            onClick = onClick,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (loading) loadingText else moreText, color = p.accentInk)
        }
        if (failed) {
            Text(
                text = failedText,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun SearchChatRow(
    chat: UiSearchChatResult,
    labels: UiGlobalSearchLabels,
    onClick: () -> Unit,
) {
    val p = workspacePalette.current
    val typeText = when {
        chat.isChannel -> labels.channelChat
        chat.isGroup -> labels.groupChat
        chat.isBot -> labels.botChat
        else -> labels.privateChat
    }
    val subtitle = chat.subtitle?.takeIf { it.isNotBlank() }
        ?: if (chat.isPublic) "${labels.publicScope} · $typeText" else typeText

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WorkspaceAvatar(chat.title, chat.avatar, 42.dp)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                text = chat.title,
                color = p.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                color = if (chat.isPublic) p.accentInk else p.muted,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = if (chat.isPublic) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun SearchMessageRow(
    message: UiSearchMessageResult,
    query: String,
    labels: UiGlobalSearchLabels,
    onClick: () -> Boolean,
) {
    val p = workspacePalette.current
    val preview = message.preview.ifBlank {
        if (message.mediaLabel != null) labels.attachmentFallback else ""
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(enabled = message.navigationAllowed, role = Role.Button, onClick = { onClick() })
            .semantics {
                // A captured action stays callable after this Modifier node is
                // detached; the host's immutable publication/privacy guard decides.
                customActions = if (message.navigationAllowed)
                    listOf(CustomAccessibilityAction(labels.openMessageAction, onClick)) else emptyList()
            }
            .testTag("globalMessageResult-${message.chatId}-${message.messageId}")
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        WorkspaceAvatar(message.chatTitle, message.chatAvatar, 42.dp)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                text = message.chatTitle,
                color = p.text,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (message.senderName.isNotBlank()) {
                Text(
                    text = message.senderName,
                    color = p.accentInk,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (message.mediaLabel != null) {
                Text(
                    text = message.mediaLabel,
                    color = p.accentInk,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (preview.isNotBlank()) {
                Text(
                    text = highlightedSearchPreview(preview, query, p.accentInk),
                    color = p.text,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (message.dateLabel.isNotBlank()) {
                Text(
                    text = message.dateLabel,
                    color = p.muted,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun <T> SearchChipRow(
    options: List<Pair<T, String>>,
    selected: T?,
    allLabel: String,
    onSelect: (T?) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item("all") {
            SearchChip(title = allLabel, selected = selected == null, onClick = { onSelect(null) })
        }
        items(options, key = { it.first.toString() }) { (option, label) ->
            SearchChip(title = label, selected = selected == option, onClick = { onSelect(option) })
        }
    }
}

@Composable
private fun SearchChip(title: String, selected: Boolean, onClick: () -> Unit) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(workspaceGeometry().buttonRadius)
    Box(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(shape)
            .background(if (selected) p.selection else p.soft)
            .border(1.dp, if (selected) p.accent else p.line, shape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = title,
            color = if (selected) p.accentInk else p.text,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
