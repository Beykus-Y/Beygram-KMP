package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

data class ChatLabels(
    val chats: String,
    val back: String,
    val select: String,
    val noChats: String,
    val noMessages: String,
    val message: String,
    val send: String,
    val play: String,
    val pause: String,
    val loading: String,
    val failedSend: String,
    val pending: String,
    val failed: String,
    val unread: (Int) -> String,
) {
    companion object {
        val English = ChatLabels(
            "Chats", "Back", "Select a chat", "No chats yet", "No messages yet",
            "Message...", "Send", "Play", "Pause", "Loading",
            "Could not send. The text stayed in the field.", "Sending…", "Not sent",
        ) { "Unread: $it" }

        val Russian = ChatLabels(
            "Чаты", "Назад", "Выберите чат", "Чатов пока нет", "Сообщений пока нет",
            "Сообщение...", "Отправить", "Воспроизвести", "Пауза", "Загрузка",
            "Не удалось отправить. Текст остался в поле.", "Отправляется…", "Не отправлено",
        ) { "Непрочитанных: $it" }
    }
}

@Composable
fun ChatWorkspace(
    state: ChatWorkspaceState,
    actions: ChatWorkspaceActions,
    modifier: Modifier = Modifier,
    labels: ChatLabels = ChatLabels.Russian,
    hooks: ChatWorkspaceHooks = ChatWorkspaceHooks(),
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val drafts = remember { mutableStateMapOf<Long, String>() }
    val pending = remember { mutableStateMapOf<Long, Boolean>() }
    val failed = remember { mutableStateMapOf<Long, Boolean>() }
    LaunchedEffect(hooks.draftOverride) {
        val override = hooks.draftOverride ?: return@LaunchedEffect
        drafts[override.first] = override.second
        failed.remove(override.first)
        hooks.onConsumeDraftOverride?.invoke()
    }
    val localChrome = LocalDesktopChrome.current
    val railTop = hooks.folderRailTopSlot ?: localChrome.railTop
    val railBottom = hooks.folderRailBottomSlot ?: localChrome.railBottom
    val chatTopPlayer = hooks.chatTopPlayerSlot ?: localChrome.chatTopPlayer
    val chatListBottomDock = localChrome.chatListBottomDock
    val activeRightPanel = hooks.rightInspectorSlot ?: localChrome.rightPanel
    val activeRightWidth = if (hooks.rightInspectorSlot != null) DesktopMetrics.inspectorWidth else localChrome.rightPanelWidth
    val hasRail = hooks.folderRailSlot != null || railTop != null || railBottom != null

    BoxWithConstraints(modifier.fillMaxSize()) {
        if (geometry.glass) LiquidGlassBackdrop(Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().background(p.feed))
        val split = isTwoPane(maxWidth.value)
        // The 3rd (inspector) column only appears when there is real room left for the chat feed.
        val showRightPanel = activeRightPanel != null && maxWidth >= 1120.dp
        val gap = geometry.panelGap
        val panelShape = RoundedCornerShape(geometry.panelRadius)
        val listWidth = if (showRightPanel) 300.dp else DesktopMetrics.chatListWidth
        Column(Modifier.fillMaxSize().padding(if (gap > 0.dp) gap else 0.dp)) {
            state.errorText?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().padding(bottom = if (gap > 0.dp) gap else 0.dp)
                        .then(if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.panel, outline = false) else Modifier.background(p.panel))
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                )
            }
            Row(
                Modifier.weight(1f).fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                if (hasRail) {
                    val railContainer = if (gap > 0.dp) Modifier.width(DesktopMetrics.railWidth).fillMaxHeight().workspaceSurface(panelShape, p.rail, elevated = true)
                    else Modifier.width(DesktopMetrics.railWidth).fillMaxHeight().background(p.rail)
                    Box(railContainer) {
                        DesktopRail(
                            topSlot = railTop,
                            folders = hooks.folderRailSlot,
                            bottomSlot = railBottom,
                        )
                    }
                    if (gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                }
                if (split || state.selectedChatId == null) {
                    val baseModifier = if (split) Modifier.width(listWidth) else Modifier.weight(1f)
                    Column(
                        baseModifier.fillMaxHeight().then(
                            if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.panel, elevated = true)
                            else Modifier.background(p.panel),
                        ),
                    ) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            val override = hooks.chatListOverride
                            if (override != null) override(Modifier.fillMaxSize())
                            else ChatList(
                                state = state,
                                open = actions.openChat,
                                loadMore = actions.loadMoreChats,
                                labels = labels,
                                modifier = Modifier.fillMaxSize(),
                                hooks = hooks,
                                showFolderTabs = !hasRail,
                            )
                        }
                        if (chatListBottomDock != null) {
                            chatListBottomDock.invoke()
                        }
                    }
                    if (split && gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                }
                if (split) {
                    Box(
                        Modifier.weight(1f).fillMaxHeight().then(
                            if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.feed, elevated = true)
                            else Modifier.background(p.feed),
                        ),
                    ) {
                        val id = state.selectedChatId
                        if (id != null) {
                            key(id) {
                                ChatThreadSlot(
                                    id = id,
                                    state = state,
                                    actions = actions,
                                    labels = labels,
                                    hooks = hooks,
                                    back = false,
                                    drafts = drafts,
                                    pending = pending,
                                    failed = failed,
                                    chatTopPlayer = chatTopPlayer,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text(labels.select, color = p.muted, fontSize = 13.sp)
                            }
                        }
                    }
                    if (showRightPanel && activeRightPanel != null) {
                        if (gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                        Box(Modifier.width(activeRightWidth).fillMaxHeight()) {
                            activeRightPanel.invoke()
                        }
                    }
                } else {
                    val id = state.selectedChatId
                    if (id != null) {
                        key(id) {
                            ChatThreadSlot(
                                id = id,
                                state = state,
                                actions = actions,
                                labels = labels,
                                hooks = hooks,
                                back = true,
                                drafts = drafts,
                                pending = pending,
                                failed = failed,
                                chatTopPlayer = chatTopPlayer,
                                modifier = Modifier.weight(1f).fillMaxHeight().then(
                                    if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.feed, elevated = true)
                                    else Modifier.background(p.feed),
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopRail(
    topSlot: (@Composable () -> Unit)?,
    folders: (@Composable () -> Unit)?,
    bottomSlot: (@Composable () -> Unit)?,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    Column(
        Modifier
            .width(DesktopMetrics.railWidth)
            .fillMaxHeight(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (topSlot != null) {
            Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) { topSlot() }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) { folders?.invoke() }
        if (bottomSlot != null) {
            if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
            Box(
                Modifier.fillMaxWidth().padding(vertical = 7.dp),
                contentAlignment = Alignment.Center,
            ) { bottomSlot() }
        }
    }
}

@Composable
private fun ChatThreadSlot(
    id: Long,
    state: ChatWorkspaceState,
    actions: ChatWorkspaceActions,
    labels: ChatLabels,
    hooks: ChatWorkspaceHooks,
    back: Boolean,
    drafts: MutableMap<Long, String>,
    pending: MutableMap<Long, Boolean>,
    failed: MutableMap<Long, Boolean>,
    chatTopPlayer: (@Composable () -> Unit)?,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    val controlled = hooks.textDraft?.takeIf { it.chatId == id }
    val draft = if (hooks.draftManaged) controlled?.text.orEmpty() else drafts[id].orEmpty()
    val enabled = state.sendEnabled && pending[id] != true &&
        (!hooks.draftManaged || controlled?.isCurrent() == true)
    fun submit() {
        if (!canSubmit(draft, enabled) || pending[id] == true ||
            (hooks.draftManaged && controlled?.isCurrent() != true)) return
        pending[id] = true
        failed.remove(id)
        scope.launch {
            try {
                if (hooks.draftManaged && controlled?.isCurrent() != true) return@launch
                if (controlled != null) controlled.submit(controlled.revision, draft)
                else {
                    actions.sendMessage(id, draft)
                    if (drafts[id] == draft) drafts.remove(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (if (controlled != null) controlled.isUnchanged() else drafts[id] == draft) failed[id] = true
            } finally {
                pending.remove(id)
            }
        }
    }
    ThreadPane(
        id = id,
        state = state,
        labels = labels,
        back = back,
        draft = draft,
        enabled = enabled,
        failed = failed[id] == true,
        hooks = hooks,
        edit = edit@{
            if (!enabled) return@edit
            if (hooks.draftManaged) {
                if (controlled?.isCurrent() == true) controlled.edit(it)
            } else drafts[id] = it
            failed.remove(id)
        },
        goBack = actions.closeChat,
        attach = actions.attachDocument,
        loadOlder = actions.loadOlder,
        searchChat = actions.searchInChat?.let { callback -> { callback(id) } },
        callChat = actions.callChat?.let { callback -> { callback(id) } },
        startVoice = actions.startVoiceMessage?.let { callback -> { callback(id) } },
        chatTopPlayer = chatTopPlayer,
        trackPlayer = state.track?.let { track -> { SlimTrackPlayer(track, actions.togglePlayback, labels) } },
        send = ::submit,
        modifier = modifier,
    )
}

@Composable
private fun ChatList(
    state: ChatWorkspaceState,
    open: (Long) -> Unit,
    loadMore: () -> Unit,
    labels: ChatLabels,
    modifier: Modifier,
    hooks: ChatWorkspaceHooks,
    showFolderTabs: Boolean,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val listState = rememberLazyListState()
    val autoLoad = state.canLoadMoreChats && !state.loadingMoreChats && !state.chatsPaginationError
    val nearEnd by remember(listState, state.chats.size, autoLoad) {
        derivedStateOf {
            if (!autoLoad || state.chats.isEmpty()) return@derivedStateOf false
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= state.chats.size - 3
        }
    }
    LaunchedEffect(nearEnd, autoLoad, state.chats.size) {
        if (nearEnd && autoLoad) loadMore()
    }
    Column(modifier.fillMaxHeight()) {
        Row(
            Modifier.fillMaxWidth().height(DesktopMetrics.listHeaderHeight).padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopSearchField(
                placeholder = "Поиск",
                onClick = { hooks.onOpenSearch?.invoke() },
                modifier = Modifier.weight(1f),
            )
            hooks.chatListHeaderTrailing?.invoke()
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        if (showFolderTabs) hooks.folderTabsSlot?.invoke()
        hooks.chatListLeadingSlot?.invoke()
        if (state.chats.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                when {
                    state.chatsPaginationError -> TextButton(onClick = loadMore) {
                        Text("Повторить", color = p.accent)
                    }
                    state.loading || state.loadingMoreChats -> Text(labels.loading, color = p.muted, fontSize = 12.sp)
                    else -> Text(labels.noChats, color = p.muted, fontSize = 12.sp)
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            items(state.chats, key = { it.id }, contentType = { "chat" }) { chat ->
                val active = chat.id == state.selectedChatId
                val interaction = remember(chat.id) { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val pressed by interaction.collectIsPressedAsState()
                val shape = RoundedCornerShape(geometry.rowRadius)
                Box(Modifier.fillMaxWidth().padding(horizontal = geometry.rowInset).height(geometry.rowHeight)) {
                    Row(
                        Modifier
                            .fillMaxSize()
                            .clip(shape)
                            .background(
                                when {
                                    active -> p.activeRow
                                    pressed -> p.line
                                    hovered -> p.hover
                                    else -> Color.Transparent
                                },
                                shape,
                            )
                            .hoverable(interaction)
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = chat.title,
                            ) { open(chat.id) }
                            .pointerHoverIcon(PointerIcon.Hand)
                            .semantics { selected = active }
                            .testTag("chatListRow-${chat.id}")
                            .padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WorkspaceAvatar(chat.title, chat.avatar, 44.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = chat.title,
                                    modifier = Modifier.weight(1f),
                                    color = p.text,
                                    fontSize = 14.sp,
                                    lineHeight = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (chat.lastMessageTime.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = chat.lastMessageTime,
                                        color = p.muted,
                                        fontSize = 11.sp,
                                        lineHeight = 13.sp,
                                        maxLines = 1,
                                    )
                                }
                                if (chat.lastMessageOutgoing) {
                                    Spacer(Modifier.width(3.dp))
                                    DesktopGlyphIcon(
                                        glyph = if (chat.lastMessageRead) DesktopGlyph.CheckDouble else DesktopGlyph.Check,
                                        tint = if (chat.lastMessageRead) p.accent else p.muted,
                                        modifier = Modifier
                                            .size(13.dp)
                                            .clearAndSetSemantics {
                                                contentDescription = if (chat.lastMessageRead) "Прочитано" else "Отправлено"
                                            },
                                        strokeScale = 1.1f,
                                    )
                                }
                            }
                            Spacer(Modifier.height(2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (chat.isPinned) {
                                    DesktopGlyphIcon(
                                        glyph = DesktopGlyph.Pin,
                                        tint = p.muted,
                                        modifier = Modifier
                                            .size(12.dp)
                                            .semantics { contentDescription = "Закреплено" },
                                        strokeScale = 1.2f,
                                    )
                                    Spacer(Modifier.width(4.dp))
                                }
                                Text(
                                    text = chat.lastMessage,
                                    modifier = Modifier.weight(1f),
                                    color = p.muted,
                                    fontSize = 13.sp,
                                    lineHeight = 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (chat.unreadCount > 0) {
                                    val unread = labels.unread(chat.unreadCount)
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        Modifier
                                            .height(18.dp)
                                            .widthIn(min = 18.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(p.accent)
                                            .clearAndSetSemantics { contentDescription = unread }
                                            .padding(horizontal = 5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                            color = p.onAccent,
                                            fontSize = 11.sp,
                                            lineHeight = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                    }
                                }
                            }
                        }
                        hooks.chatRowTrailingSlot?.invoke(chat)
                    }
                }
            }
            if (state.chats.isNotEmpty() && (state.loadingMoreChats || state.chatsPaginationError)) {
                item(key = "chats-pagination") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (state.loadingMoreChats) {
                            Text(labels.loading, color = p.muted, fontSize = 11.sp)
                        } else {
                            TextButton(onClick = loadMore) {
                                Text("Повторить", color = p.accent)
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class TimelineItem(
    val message: UiMessage,
    val isFirstInGroup: Boolean,
    val isLastInGroup: Boolean,
    val isVeryFirst: Boolean,
    val isVeryLast: Boolean,
)

@Composable
private fun ThreadPane(
    id: Long,
    state: ChatWorkspaceState,
    labels: ChatLabels,
    back: Boolean,
    draft: String,
    enabled: Boolean,
    failed: Boolean,
    hooks: ChatWorkspaceHooks,
    edit: (String) -> Unit,
    goBack: () -> Unit,
    attach: (() -> Unit)?,
    loadOlder: () -> Unit,
    searchChat: (() -> Unit)?,
    callChat: (() -> Unit)?,
    startVoice: (() -> Unit)?,
    chatTopPlayer: (@Composable () -> Unit)?,
    trackPlayer: (@Composable () -> Unit)?,
    send: () -> Unit,
    modifier: Modifier,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val listedChat = state.chats.firstOrNull { it.id == id }
    val chat = listedChat ?: state.selectedChat?.takeIf { it.id == id }
    val openProfile = hooks.onOpenProfile
    Column(modifier.fillMaxSize()) {
        // 52dp chat header: avatar/title/status + Search/Call/Profile icons.
        Row(
            Modifier.fillMaxWidth().height(DesktopMetrics.chatHeaderHeight).background(p.panel).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Back,
                    contentDescription = labels.back,
                    onClick = goBack,
                    size = 36.dp,
                    glyphSize = 18.dp,
                    tint = p.text,
                    tooltip = labels.back,
                    modifier = Modifier.testTag("chatBackButton"),
                )
            }
            val anchorInteraction = remember(id) { MutableInteractionSource() }
            val anchorHovered by anchorInteraction.collectIsHoveredAsState()
            val anchorShape = RoundedCornerShape(geometry.rowRadius.coerceAtMost(10.dp))
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(anchorShape)
                    .background(if (anchorHovered) p.hover else Color.Transparent, anchorShape)
                    .hoverable(anchorInteraction)
                    .then(
                        if (openProfile != null) {
                            Modifier
                                .clickable(
                                    interactionSource = anchorInteraction,
                                    indication = null,
                                    role = Role.Button,
                                    onClickLabel = "Открыть профиль",
                                ) { openProfile(id) }
                                .pointerHoverIcon(PointerIcon.Hand)
                        } else Modifier
                    )
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (chat != null) {
                    WorkspaceAvatar(chat.title, chat.avatar, 36.dp)
                    Spacer(Modifier.width(9.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        text = chat?.title.orEmpty(),
                        color = p.text,
                        fontSize = 14.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val online = chat?.isOnline == true || chat?.statusText.equals("online", ignoreCase = true)
                    val status = when {
                        chat == null -> ""
                        listedChat == null && chat.statusText.isBlank() -> ""
                        online -> "в сети"
                        chat.statusText.isNotBlank() -> chat.statusText
                        else -> "был(а) недавно"
                    }
                    if (status.isNotBlank()) {
                        Text(
                            text = status,
                            color = p.muted,
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            DesktopIconButton(
                glyph = DesktopGlyph.Search,
                contentDescription = "Поиск по сообщениям",
                onClick = { searchChat?.invoke() },
                enabled = searchChat != null,
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Поиск",
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Phone,
                contentDescription = "Позвонить",
                onClick = { callChat?.invoke() },
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Позвонить",
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Info,
                contentDescription = "Профиль",
                onClick = { openProfile?.invoke(id) },
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Профиль",
            )
        }
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))

        hooks.historyContextSlot?.invoke()

        // Slim 36dp flat player strip directly under the header.
        val player: (@Composable () -> Unit)? = chatTopPlayer ?: trackPlayer
        if (player != null) player()
        hooks.pinnedMessagesSlot?.invoke()

        val scroll = rememberLazyListState()
        val grouped = remember(state.messages) {
            val all = state.messages
            all.mapIndexed { index, msg ->
                TimelineItem(
                    message = msg,
                    isFirstInGroup = index == 0 || all[index - 1].outgoing != msg.outgoing,
                    isLastInGroup = index == all.lastIndex || all[index + 1].outgoing != msg.outgoing,
                    isVeryFirst = index == 0,
                    isVeryLast = index == all.lastIndex,
                )
            }.asReversed()
        }
        val atNewest = scroll.firstVisibleItemIndex == 0
        LaunchedEffect(grouped.firstOrNull()?.message?.id) {
            if (hooks.historyContextSlot == null && atNewest && grouped.isNotEmpty()) scroll.scrollToItem(0)
        }
        LaunchedEffect(state.scrollToMessageId, state.historyScrollRevision, grouped.isNotEmpty()) {
            val target = state.scrollToMessageId
            if (target == null) {
                if (state.historyScrollRevision > 0 && grouped.isNotEmpty()) scroll.scrollToItem(0)
            } else {
                val index = grouped.indexOfFirst { it.message.id == target }
                if (index >= 0) scroll.scrollToItem(index)
            }
        }
        if (grouped.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(if (state.loading) labels.loading else labels.noMessages, color = p.muted, fontSize = 13.sp)
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("chatTimeline"),
                state = scroll,
                reverseLayout = true,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (geometry.glass) 3.dp else 2.dp),
            ) {
                items(grouped, key = { it.message.id }) { item ->
                    TimelineMessageRow(item, hooks, labels)
                }
                if (state.canLoadOlder || state.loadingOlder) {
                    item(key = "older") {
                        Box(Modifier.fillMaxWidth().padding(vertical = 4.dp), contentAlignment = Alignment.Center) {
                            TextButton(onClick = loadOlder, enabled = !state.loadingOlder) {
                                Text(
                                    text = if (state.loadingOlder) "Загрузка старых сообщений…"
                                    else if (state.paginationError) "Повторить загрузку старых"
                                    else "Загрузить старые сообщения",
                                    color = p.accent,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }
        hooks.composerTopSlot?.invoke()
        hooks.textDraft?.let { binding ->
            binding.statusText?.let { status ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(status, modifier = Modifier.weight(1f).testTag("draftSyncStatus"), color = p.muted, fontSize = 11.sp)
                    binding.retry?.let { retry ->
                        TextButton(onClick = retry, modifier = Modifier.testTag("draftRetry")) { Text("Повторить") }
                    }
                }
            }
        }
        MessageComposer(
            draft = draft,
            onDraftChange = edit,
            enabled = enabled,
            failed = failed,
            labels = labels,
            attach = attach,
            startVoice = startVoice,
            send = send,
            voiceActive = hooks.composerVoiceActive,
            voiceSlot = hooks.voiceRecorderSlot,
            voiceError = hooks.composerVoiceError,
            onClearVoiceError = hooks.onClearComposerVoiceError,
        )
    }
}

@Composable
private fun TimelineMessageRow(item: TimelineItem, hooks: ChatWorkspaceHooks, labels: ChatLabels) {
    val msg = item.message
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (item.isFirstInGroup && !item.isVeryFirst) 6.dp else 0.dp),
        horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        val bubbleContent: @Composable () -> Unit = { TimelineBubble(item, hooks, labels) }
        val decorator = hooks.messageBubbleDecorator
        if (decorator != null) decorator(msg, bubbleContent) else bubbleContent()
    }
}

@Composable
private fun TimelineBubble(item: TimelineItem, hooks: ChatWorkspaceHooks, labels: ChatLabels) {
    val msg = item.message
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val outgoing = msg.outgoing
    val first = item.isFirstInGroup
    val last = item.isLastInGroup
    val outer = geometry.bubbleRadius
    val inner = geometry.bubbleInnerRadius
    val shape = if (outgoing) {
        RoundedCornerShape(
            topStart = outer,
            topEnd = if (first) outer else inner,
            bottomEnd = if (last) inner else outer,
            bottomStart = outer,
        )
    } else {
        RoundedCornerShape(
            topStart = if (first) outer else inner,
            topEnd = outer,
            bottomEnd = outer,
            bottomStart = if (last) inner else outer,
        )
    }
    val bubbleColor = if (outgoing) p.outgoingBubble else p.incomingBubble
    Column(
        modifier = Modifier
            .widthIn(max = 460.dp)
            .workspaceBubble(shape, bubbleColor)
            .padding(horizontal = 11.dp, vertical = 6.dp),
    ) {
        val handledCustom = hooks.messageCustomMedia?.invoke(msg) ?: false
        val media = msg.media
        if (!handledCustom && media != null) WorkspaceMediaBubble(media)
        val showText = msg.text.isNotBlank() && (!handledCustom || msg.text != "[Media]")
        val hasAttachment = media != null || handledCustom
        if (hasAttachment && showText) Spacer(Modifier.height(4.dp))
        val hasExtra = msg.deleted || msg.edited || (msg.outgoing && msg.status != UiMessageStatus.Sent) || handledCustom
        val inlineMeta = showText && !hasExtra && msg.media == null && !msg.text.contains('\n') && msg.text.length <= 46
        if (inlineMeta) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = msg.text,
                    modifier = Modifier.weight(1f, fill = false),
                    color = p.text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                )
                Spacer(Modifier.width(8.dp))
                WorkspaceMessageMetaRow(msg, Modifier.padding(bottom = 1.dp))
            }
        } else {
            if (showText) {
                Text(
                    text = msg.text,
                    color = p.text,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                )
            }
        }
        // Stickers, unsupported message types and still-loading custom media arrive without text or a
        // standard media summary; render a compact fallback so the bubble never collapses to an empty box.
        if (!hasAttachment && !showText) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DesktopGlyphIcon(
                    glyph = DesktopGlyph.File,
                    tint = p.muted,
                    modifier = Modifier.size(16.dp),
                    strokeScale = 1f,
                )
                Text(
                    text = "Вложение",
                    color = p.muted,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        if (msg.deleted) {
            Text("Удалено (сохранено)", color = MaterialTheme.colorScheme.error, fontSize = 11.sp, lineHeight = 14.sp)
        } else if (msg.edited) {
            Text(
                if (!msg.originalText.isNullOrBlank()) "Изменено · исходный текст: ${msg.originalText}" else "Изменено",
                color = p.muted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
        if (msg.outgoing && msg.status != UiMessageStatus.Sent) {
            val wasRejected = msg.status == UiMessageStatus.Failed
            Text(
                if (wasRejected) labels.failed else labels.pending,
                modifier = Modifier
                    .testTag(if (wasRejected) "messageFailed" else "messagePending")
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = if (wasRejected) MaterialTheme.colorScheme.error else p.muted,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
        if (!inlineMeta) WorkspaceMessageMeta(msg)
        hooks.messageFooterSlot?.invoke(msg)
    }
}

@Composable
private fun MessageComposer(
    draft: String,
    onDraftChange: (String) -> Unit,
    enabled: Boolean,
    failed: Boolean,
    labels: ChatLabels,
    attach: (() -> Unit)?,
    startVoice: (() -> Unit)?,
    send: () -> Unit,
    voiceActive: Boolean = false,
    voiceSlot: (@Composable () -> Unit)? = null,
    voiceError: String? = null,
    onClearVoiceError: (() -> Unit)? = null,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    Column(Modifier.fillMaxWidth().background(p.panel)) {
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        if (voiceActive && voiceSlot != null) {
            // Recording replaces the composer contents in place inside the same panel.
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = DesktopMetrics.composerMinHeight)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                voiceSlot()
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = DesktopMetrics.composerMinHeight).padding(horizontal = 6.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (attach != null) {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Paperclip,
                        contentDescription = "Прикрепить файл",
                        onClick = attach,
                        enabled = enabled,
                        size = 36.dp,
                        glyphSize = 18.dp,
                        tooltip = "Прикрепить файл",
                    )
                } else {
                    Spacer(Modifier.width(4.dp))
                }
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = enabled,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 34.dp, max = 120.dp)
                        .testTag("composerField")
                        .padding(horizontal = 6.dp)
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && it.key == Key.Enter &&
                                (it.isCtrlPressed || it.isMetaPressed) && canSubmit(draft, enabled)
                            ) {
                                send(); true
                            } else false
                        },
                    textStyle = TextStyle(color = p.text, fontSize = 14.sp, lineHeight = 19.sp),
                    cursorBrush = SolidColor(p.accent),
                    maxLines = 5,
                    decorationBox = { innerTextField ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(labels.message, color = p.muted, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 1)
                            }
                            innerTextField()
                        }
                    },
                )
                Spacer(Modifier.width(2.dp))
                if (draft.isNotEmpty()) {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Send,
                        contentDescription = labels.send,
                        onClick = send,
                        enabled = canSubmit(draft, enabled),
                        filled = true,
                        size = 34.dp,
                        glyphSize = 16.dp,
                        tooltip = labels.send,
                        modifier = Modifier.testTag("composerSend"),
                    )
                } else {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Mic,
                        contentDescription = "Голосовое сообщение",
                        onClick = { startVoice?.invoke() },
                        enabled = enabled,
                        size = 36.dp,
                        glyphSize = 18.dp,
                        tooltip = "Голосовое сообщение",
                    )
                }
            }
        }
        if (failed) {
            Text(
                labels.failedSend,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
        if (!voiceActive && !voiceError.isNullOrBlank()) {
            Text(
                voiceError,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 6.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.error,
                fontSize = 11.sp,
                lineHeight = 14.sp,
            )
        }
    }
}

@Composable
private fun SlimTrackPlayer(track: UiTrack, toggle: () -> Unit, labels: ChatLabels) {
    SlimMusicPlayerBar(
        title = track.title,
        artist = track.artist,
        playing = track.playing,
        progress = track.progress,
        onToggle = toggle,
        toggleEnabled = true,
        tags = SlimPlayerTags(
            root = "miniPlayer",
            previous = "miniPrev",
            playPause = "miniPlayPause",
            next = "miniNext",
            close = "miniClose",
            progress = "musicClock",
        ),
        onPrevious = null,
        onNext = null,
        onExpand = null,
        onClose = null,
    )
}

/** Standalone compact player kept for previews/tests; renders the same 36dp flat strip. */
@Composable
fun MiniPlayer(track: UiTrack, toggle: () -> Unit, labels: ChatLabels = ChatLabels.Russian) {
    SlimTrackPlayer(track, toggle, labels)
}
