package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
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
    val markedUnread: String get() = if (this === English) "Marked unread" else "Отмечен непрочитанным"

    companion object {
        val English = ChatLabels(
            "Chats", "Back", "Select a chat", "No chats yet", "No messages yet",
            "Message...", "Send", "Play", "Pause", "Loading",
            "Could not send. The text stayed in the field.", "Sending…", "Not sent",
        ) { "Unread: $it" }

        val Russian = ChatLabels(
            "Сообщения", "Назад", "Выберите чат", "Чатов пока нет", "Сообщений пока нет",
            "Сообщение...", "Отправить", "Воспроизвести", "Пауза", "Загрузка",
            "Не удалось отправить. Текст остался в поле.", "Отправляется…", "Не отправлено",
        ) { "Непрочитанных: $it" }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ChatWorkspace(
    state: ChatWorkspaceState,
    actions: ChatWorkspaceActions,
    modifier: Modifier = Modifier,
    labels: ChatLabels = ChatLabels.Russian,
    hooks: ChatWorkspaceHooks = ChatWorkspaceHooks(),
) {
    val desktopPalette = workspacePalette.current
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
    val desktop = localChrome.desktopWorkspace
    val currentAuxiliaryOverride by rememberUpdatedState(hooks.chatListOverride)
    val currentCallsSelected by rememberUpdatedState(hooks.compactCallsSelected)
    // Move the existing destination between the wide list and narrow feed, rather
    // than destroying its scroll/search/session state as the window is resized.
    val desktopAuxiliaryContent = remember {
        movableContentOf {
            key(currentCallsSelected) { currentAuxiliaryOverride?.invoke(Modifier.fillMaxSize()) }
        }
    }
    val musicPane = localChrome.desktopMusicPane.takeIf { desktop }
    val inspectorSelected = musicPane == null && hooks.rightInspectorSlot != null
    val activeRightPanel = if (inspectorSelected) hooks.rightInspectorSlot else localChrome.rightPanel
    val activeRightWidth = if (inspectorSelected) DesktopMetrics.inspectorWidth else localChrome.rightPanelWidth
    val hasRail = hooks.folderRailSlot != null || railTop != null || railBottom != null

    BoxWithConstraints(modifier.fillMaxSize()) {
        val split = if (desktop) desktopTwoPane(maxWidth.value) else isTwoPane(maxWidth.value)
        val desktopChrome = desktop || split
        val p = if (desktopChrome) desktopPalette else compactChatPalette(desktopPalette)
        val bubbleMaxWidth = (maxWidth.value * 0.7f).coerceIn(292f, 480f).dp
        // The original uses a 32dp avatar in its compressed header. At a phone
        // width or enlarged font, prioritize title/status without shrinking the
        // 48dp action targets or the 17/13sp typography.
        val fontScale = LocalDensity.current.fontScale
        val tightHeader = maxWidth < 360.dp || fontScale >= 1.3f
        // For genuinely narrow or accessibility-sized headers, give identity its
        // own row instead of stealing the space needed by the three 48dp actions.
        val stackedHeader = maxWidth < 300.dp || fontScale >= 1.6f
        val shortCompact = maxHeight < 480.dp
        CompositionLocalProvider(workspacePalette provides p) {
        if (desktopChrome && geometry.glass) LiquidGlassBackdrop(Modifier.fillMaxSize())
        else Box(Modifier.fillMaxSize().background(p.feed))
        // A compact chat must never sacrifice 68dp to the wide navigation rail.
        // Legacy hook-only list clients without a folder strip retain their rail on the list.
        val showRail = hasRail && (desktopChrome || (state.selectedChatId == null && hooks.folderRailSlot != null && hooks.folderTabsSlot == null))
        val showRightPanel = activeRightPanel != null &&
            (if (desktop) desktopSidePanelFits(maxWidth.value, musicPane != null) else maxWidth >= 1120.dp)
        // A selected thread remains mounted when the narrow desktop drawer opens
        // Contacts/Calls. Its draft and attachment state remain owned by that thread.
        val desktopAuxiliarySelected = desktop && hooks.chatListOverride != null &&
            (hooks.compactContactsSelected || hooks.compactCallsSelected)
        val auxiliaryInMain = desktopAuxiliarySelected && !split && musicPane == null && state.selectedChatId != null
        val profileInMain = desktop && !auxiliaryInMain && inspectorSelected && !showRightPanel && !hooks.composerVoiceActive
        val compactProfile = !desktop && !split && hooks.rightInspectorSlot != null && !hooks.composerVoiceActive
        val compactProfileNow by rememberUpdatedState(compactProfile)
        val primaryCovered = musicPane != null || profileInMain || auxiliaryInMain
        val primaryCoveredNow by rememberUpdatedState(primaryCovered)
        val showChatList = if (desktop && musicPane != null) desktopMusicKeepsChatList(maxWidth.value)
            else split || (state.selectedChatId == null && !profileInMain)
        val showMainPane = split || state.selectedChatId != null || primaryCovered
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        LaunchedEffect(compactProfile, profileInMain, auxiliaryInMain) {
            if (compactProfile || profileInMain || auxiliaryInMain) {
                focus.clearFocus(force = true)
                keyboard?.hide()
            }
        }
        // Desktop single-pane still uses desktop surfaces; Android retains its full-bleed canvas.
        val gap = if (desktopChrome) geometry.panelGap else 0.dp
        val panelShape = RoundedCornerShape(geometry.panelRadius)
        // Use the existing desktop width range only where the actual window
        // has room. A narrow split preserves its former list/feed allocation;
        // a genuinely wide window can show longer chat names without wasting
        // feed width on a permanent archive button.
        val baseListWidth = if (desktop && maxWidth < 880.dp) 232.dp
            else if (showRightPanel) DesktopMetrics.chatListMinWidth else DesktopMetrics.chatListWidth
        val panelCount = 2 + (if (showRail) 1 else 0) + (if (showRightPanel) 1 else 0)
        val roomForList = maxWidth - (if (showRail) DesktopMetrics.railWidth else 0.dp) -
            (if (showRightPanel) activeRightWidth else 0.dp) - 540.dp - gap * (panelCount + 1).toFloat()
        val listWidth = roomForList.coerceIn(baseListWidth, DesktopMetrics.chatListMaxWidth)
        // Only the compact profile overlays the main pane. Keep the composed
        // editor/voice state while making the covered pane unplaced.
        val profileCover = if (compactProfile) Modifier.layout { measurable, constraints ->
            val child = measurable.measure(constraints)
            layout(child.width, child.height) {}
        } else Modifier
        Column(Modifier.fillMaxSize().padding(if (gap > 0.dp) gap else 0.dp).then(profileCover)) {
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
                if (showRail) {
                    val railContainer = if (gap > 0.dp) Modifier.width(DesktopMetrics.railWidth).fillMaxHeight().workspaceSurface(panelShape, p.rail, elevated = true)
                    else Modifier.width(DesktopMetrics.railWidth).fillMaxHeight().background(p.rail)
                    Box(railContainer.testTag("workspaceDesktopRail")) {
                        DesktopRail(
                            topSlot = railTop,
                            folders = hooks.folderRailSlot,
                            bottomSlot = railBottom,
                        )
                    }
                    if (gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                }
                if (showChatList) {
                    val baseModifier = if (split) Modifier.width(listWidth) else Modifier.weight(1f)
                    Column(
                        baseModifier.fillMaxHeight().then(if (split) Modifier.testTag("workspaceWideChatList") else if (desktop) Modifier.testTag("workspaceDesktopChatList") else Modifier).then(
                            if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.panel, elevated = true)
                            else Modifier.background(if (desktopChrome) p.panel else p.feed),
                        ),
                    ) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            val override = hooks.chatListOverride
                            if (desktopAuxiliarySelected) desktopAuxiliaryContent()
                            else if (override != null) override(Modifier.fillMaxSize())
                            else ChatList(
                                state = state,
                                open = actions.openChat,
                                loadMore = actions.loadMoreChats,
                                labels = labels,
                                modifier = Modifier.fillMaxSize(),
                                hooks = hooks,
                                showFolderTabs = !showRail,
                                compact = !desktopChrome && !showRail,
                                shortCompact = shortCompact,
                                compactHeaderActions = localChrome.compactHeaderActions,
                            )
                        }
                        val compactFullHeightOverride = !desktopChrome && hooks.fullHeightCompactListOverride && hooks.chatListOverride != null
                        if (chatListBottomDock != null && !compactFullHeightOverride) {
                            chatListBottomDock.invoke()
                        }
                        if (!desktopChrome && !showRail && !compactFullHeightOverride && (localChrome.compactListNavigation != null || localChrome.compactNavigation != null || railTop != null || railBottom != null)) {
                            if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
                            Box(Modifier.fillMaxWidth().testTag("workspaceCompactNavigation")) {
                                if (localChrome.compactListNavigation != null) localChrome.compactListNavigation.invoke(
                                    hooks.compactContactsAvailable, hooks.compactContactsSelected,
                                    hooks.compactCallsAvailable, hooks.compactCallsSelected, hooks.onCompactChats ?: {},
                                )
                                else if (localChrome.compactNavigation != null) localChrome.compactNavigation.invoke()
                                else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    railTop?.invoke()
                                    railBottom?.invoke()
                                }
                            }
                        }
                    }
                    if (split && gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                }
                if (if (desktop) showMainPane else split) {
                    Box(
                        Modifier.weight(1f).fillMaxHeight().then(
                            if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.feed, elevated = true)
                            else Modifier.background(p.feed),
                        ),
                    ) {
                        Column(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                        // Keep the thread composed on the desktop destination change. Not placing
                        // it removes its pointer/semantics surface while retaining draft, scrolling
                        // and playback ownership. The music/profile destination is a sibling pane.
                        Box(Modifier.fillMaxSize().then(if (desktop) Modifier.layout { measurable, constraints ->
                            val child = measurable.measure(constraints)
                            layout(child.width, child.height) { if (!primaryCovered) child.place(0, 0) }
                        } else Modifier)) {
                        val id = state.selectedChatId
                        if (id != null) {
                            key(id) {
                                ChatThreadSlot(
                                    id = id,
                                    state = state,
                                    actions = actions,
                                    labels = labels,
                                    hooks = hooks,
                                    back = desktop && !split,
                                    compactChrome = false,
                                    tightHeader = desktop && tightHeader,
                                    stackedHeader = desktop && stackedHeader,
                                    actionAllowed = { !primaryCoveredNow },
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
                        if (musicPane != null) {
                            Box(Modifier.fillMaxSize().testTag("workspaceDesktopMusicPane")) { musicPane() }
                        } else if (auxiliaryInMain) {
                            val routeTag = if (hooks.compactCallsSelected) "workspaceDesktopCallsPane" else "workspaceDesktopContactsPane"
                            Box(Modifier.fillMaxSize().testTag(routeTag)) {
                                desktopAuxiliaryContent()
                            }
                        } else if (profileInMain) {
                            Box(Modifier.fillMaxSize().testTag("workspaceDesktopProfilePane")) { hooks.rightInspectorSlot?.invoke() }
                        }
                        }
                        // When only one desktop content pane fits, controls belong below that
                        // pane, not in an absent chat list or a full-window overlay.
                        if (desktop && !showChatList && chatListBottomDock != null) chatListBottomDock()
                        }
                    }
                    if (showRightPanel && activeRightPanel != null) {
                        if (gap == 0.dp) Box(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                        Box(Modifier.width(activeRightWidth).fillMaxHeight()) {
                            activeRightPanel.invoke()
                        }
                    }
                } else if (!desktop) {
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
                                compactBubbleMaxWidth = bubbleMaxWidth,
                                tightHeader = tightHeader,
                                stackedHeader = stackedHeader,
                                actionAllowed = { !compactProfileNow },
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
        if (compactProfile) {
            Box(Modifier.fillMaxSize().padding(if (gap > 0.dp) gap else 0.dp)
                .then(if (gap > 0.dp) Modifier.workspaceSurface(panelShape, p.panel, elevated = true) else Modifier.background(p.panel))
                .testTag("workspaceCompactProfile")) {
                hooks.rightInspectorSlot?.invoke()
            }
        }
        }
    }
}

/** Warm role values ported from Android 0.0.9.0 Color.kt (LightTokens/DarkTokens).
 * Desktop palettes stay intact; AMOLED is already an explicitly selected black canvas.
 * The style's existing geometry, classic/tonal/glass control treatments remain distinct. */
internal fun compactChatPalette(base: WorkspacePalette): WorkspacePalette {
    if (base.feed == Color.Black) return base
    val dark = base.feed.luminance() < 0.5f
    val canvas = if (dark) Color(0xFF161417) else Color(0xFFFAF8F5)
    val panel = if (dark) Color(0xFF1F1C21) else Color.White
    val raised = if (dark) Color(0xFF2A262C) else Color(0xFFF3EFEA)
    val line = if (dark) Color(0xFF2E2A30) else Color(0xFFECE7E0)
    val text = if (dark) Color(0xFFF3EFEA) else Color(0xFF1E1B18)
    val muted = if (dark) Color(0xFFA39C95) else Color(0xFF67625B)
    val accent = if (dark) Color(0xFFA894FF) else Color(0xFF6A4FDC)
    val selection = if (dark) Color(0xFF2D2750) else Color(0xFFEEE9FE)
    val outgoing = if (dark) Color(0xFF2E2952) else Color(0xFFE6DEFD)
    return base.copy(
        background = canvas, feed = canvas, rail = canvas,
        panel = panel, surface = panel, soft = raised, card = raised, line = line,
        text = text, muted = muted, accent = accent, focus = accent,
        accentInk = if (dark) Color(0xFFCFC4FF) else Color(0xFF4B33B5),
        onAccent = if (dark) Color(0xFF16131F) else Color.White,
        selection = selection, activeRow = selection, outgoing = outgoing,
        incomingBubble = panel, outgoingBubble = outgoing, outgoingMuted = muted,
        hover = raised, searchField = raised, playerBar = panel,
    )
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
    compactChrome: Boolean = back,
    compactBubbleMaxWidth: Dp? = null,
    tightHeader: Boolean = false,
    stackedHeader: Boolean = false,
    actionAllowed: () -> Boolean = { true },
) {
    val scope = rememberCoroutineScope()
    val messageEdit = hooks.messageEdit?.takeIf { it.chatId == id }
    var editFailed by remember(messageEdit?.sessionKey) { mutableStateOf(false) }
    val controlled = hooks.textDraft?.takeIf { it.chatId == id }
    // A native message edit has its own text and authority. Never put its
    // auto-filled body in the ordinary local/managed chat draft.
    val draft = messageEdit?.text ?: if (hooks.draftManaged) controlled?.text.orEmpty() else drafts[id].orEmpty()
    fun editorCurrent() = actionAllowed() && (messageEdit?.isCurrent()
        ?: (!hooks.draftManaged || controlled?.isCurrent() == true))
    val enabled = editorCurrent() && state.sendEnabled && pending[id] != true
    val attachment = hooks.attachmentComposer?.takeIf { it.active && messageEdit == null }
    fun submit() {
        val valid = if (attachment != null) enabled && attachment.canSend && attachmentCaptionLength(draft) <= ATTACHMENT_CAPTION_LIMIT
            else canSubmit(draft, enabled)
        if (!editorCurrent() || !valid || pending[id] == true) return
        pending[id] = true
        if (messageEdit != null) editFailed = false else failed.remove(id)
        scope.launch {
            try {
                if (!editorCurrent()) return@launch
                if (messageEdit != null) {
                    // A stale edit closure can only attempt its bound edit,
                    // never fall through to ordinary send after cancellation.
                    if (messageEdit.isUnchanged()) messageEdit.submit(draft)
                } else if (attachment != null) {
                    val stillMatches = { actionAllowed() && if (controlled != null) controlled.isCurrent() && controlled.isUnchanged()
                        else drafts[id].orEmpty() == draft }
                    if (!stillMatches()) return@launch
                    attachment.submit(draft, stillMatches) {
                        if (controlled != null) {
                            // False means another revision/owner owns the editor now. Never clear it.
                            val consumed = controlled.consumeAttachmentCaption?.invoke(controlled.revision, draft) == true
                            if (!consumed && controlled.isUnchanged()) error("Attachment caption remains unconfirmed locally")
                        } else if (drafts[id].orEmpty() == draft) drafts.remove(id)
                    }
                } else if (controlled != null) controlled.submit(controlled.revision, draft)
                else {
                    actions.sendMessage(id, draft)
                    if (drafts[id] == draft) drafts.remove(id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (messageEdit != null) {
                    if (messageEdit.isUnchanged()) editFailed = true
                } else if (if (controlled != null) controlled.isUnchanged() else drafts[id] == draft) failed[id] = true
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
        compactChrome = compactChrome,
        compactBubbleMaxWidth = compactBubbleMaxWidth,
        tightHeader = tightHeader,
        stackedHeader = stackedHeader,
        draft = draft,
        enabled = enabled,
        failed = if (messageEdit != null) editFailed else failed[id] == true,
        hooks = hooks,
        edit = edit@{
            if (!enabled || !editorCurrent()) return@edit
            if (messageEdit != null) messageEdit.edit(it)
            else if (hooks.draftManaged) {
                if (controlled?.isCurrent() == true) controlled.edit(it)
            } else drafts[id] = it
            if (messageEdit != null) editFailed = false else failed.remove(id)
        },
        goBack = actions.closeChat,
        attach = actions.attachDocument?.let { action -> { if (actionAllowed()) action() } },
        loadOlder = actions.loadOlder,
        searchChat = actions.searchInChat?.let { callback -> { callback(id) } },
        callChat = actions.callChat?.let { callback -> { callback(id) } },
        startVoice = actions.startVoiceMessage?.let { callback -> { if (actionAllowed()) callback(id) } },
        chatTopPlayer = chatTopPlayer,
        trackPlayer = state.track?.let { track -> { SlimTrackPlayer(track, actions.togglePlayback, labels) } },
        send = ::submit,
        modifier = modifier,
    )
}

/** Retained row menu actions must stop when the row/list scope is disposed. */
private class WideChatMenuLifetime(var mounted: Boolean = true)
private class WideChatMenuSelection(val chatId: Long)

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChatList(
    state: ChatWorkspaceState,
    open: (Long) -> Unit,
    loadMore: () -> Unit,
    labels: ChatLabels,
    modifier: Modifier,
    hooks: ChatWorkspaceHooks,
    showFolderTabs: Boolean,
    compact: Boolean,
    shortCompact: Boolean,
    compactHeaderActions: (@Composable () -> Unit)?,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val listState = rememberLazyListState()
    val leadingItems = if (compact && hooks.chatListLeadingSlot != null) 1 else 0
    // Original ChatsListPaging: LoadChats may succeed before the visible list
    // grows. Do not auto-request the same row count again; offer manual continuation.
    val pagingKey = state.chatListPagingKey
    val menuScope = hooks.chatRowMenuScope ?: pagingKey
    var wideMenu by remember(menuScope, hooks.chatRowTrailingSlot != null) { mutableStateOf<WideChatMenuSelection?>(null) }
    var requestedRows by remember(pagingKey) { mutableStateOf<Int?>(null) }
    val guardPaging = pagingKey != null
    val stalled = guardPaging && requestedRows == state.chats.size &&
        state.canLoadMoreChats && !state.loadingMoreChats && !state.chatsPaginationError
    val autoLoad = state.canLoadMoreChats && !state.loadingMoreChats && !state.chatsPaginationError &&
        (!guardPaging || requestedRows != state.chats.size)
    val nearEnd by remember(listState, state.chats.size, autoLoad, leadingItems, guardPaging) {
        derivedStateOf {
            if (!autoLoad) return@derivedStateOf false
            if (state.chats.isEmpty()) return@derivedStateOf guardPaging
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= leadingItems + state.chats.size - 3
        }
    }
    fun requestMore() {
        if (guardPaging) requestedRows = state.chats.size
        loadMore()
    }
    LaunchedEffect(pagingKey, nearEnd, autoLoad, state.chats.size) {
        if (nearEnd && autoLoad) requestMore()
    }
    Column(modifier.fillMaxHeight()) {
        if (compact) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = 6.dp, top = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(labels.chats, Modifier.weight(1f).testTag("compactChatListTitle"),
                    color = p.text, fontSize = if (geometry.classic) 22.sp else if (geometry.tonal) 24.sp else 26.sp,
                    fontWeight = if (geometry.classic) FontWeight.Medium else if (geometry.tonal) FontWeight.Normal else FontWeight.SemiBold,
                    style = workspaceChatTextStyle(),
                    lineHeight = if (geometry.classic) 25.sp else if (geometry.tonal) 27.sp else 29.sp,
                    letterSpacing = if (geometry.glass) (-0.2).sp else 0.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                compactHeaderActions?.invoke()
            }
            val searchField: @Composable (Modifier) -> Unit = { searchModifier ->
                Row(
                    searchModifier.heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(if (geometry.classic) 6.dp else 24.dp))
                        .background(p.searchField)
                        .clickable(enabled = hooks.onOpenSearch != null, role = Role.Button, onClickLabel = "Поиск") { hooks.onOpenSearch?.invoke() }
                        .semantics { contentDescription = "Поиск" }
                        .testTag("compactChatListSearch")
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopGlyphIcon(DesktopGlyph.Search, p.muted, Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Поиск", color = p.muted, fontSize = 15.sp, style = workspaceChatTextStyle())
                }
            }
            val ownProfile = LocalCompactOwnProfileSlot.current
            if (ownProfile == null) searchField(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp))
            else Row(
                Modifier.fillMaxWidth().padding(horizontal=10.dp,vertical=6.dp),
                verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(6.dp),
            ) {
                ownProfile()
                searchField(Modifier.weight(1f))
            }
        } else {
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
        }
        if (showFolderTabs) CompositionLocalProvider(LocalCompactChatList provides compact) { hooks.folderTabsSlot?.invoke() }
        if (!compact) hooks.chatListLeadingSlot?.invoke()
        if (!compact && state.chats.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                when {
                    state.chatsPaginationError || stalled -> TextButton(onClick = ::requestMore) {
                        Text(if (state.chatsPaginationError) "Повторить" else "Загрузить ещё", color = p.accent)
                    }
                    state.loading || state.loadingMoreChats || (guardPaging && state.canLoadMoreChats) ->
                        Text(labels.loading, color = p.muted, fontSize = 12.sp)
                    else -> Text(labels.noChats, color = p.muted, fontSize = 12.sp)
                }
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(vertical = 4.dp),
        ) {
            if (compact && hooks.chatListLeadingSlot != null) item(key = "compact-list-leading") {
                hooks.chatListLeadingSlot?.invoke()
            }
            if (compact && state.chats.isEmpty()) item(key = "compact-list-empty") {
                Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
                    when {
                        state.chatsPaginationError || stalled -> TextButton(onClick = ::requestMore) {
                            Text(if (state.chatsPaginationError) "Повторить" else "Загрузить ещё", color = p.accent)
                        }
                        state.loading || state.loadingMoreChats || (guardPaging && state.canLoadMoreChats) ->
                            Text(labels.loading, color = p.muted, fontSize = 12.sp)
                        else -> Text(labels.noChats, color = p.muted, fontSize = 12.sp)
                    }
                }
            }
            items(state.chats, key = { it.id }, contentType = { "chat" }) { chat ->
                if (compact) {
                    CompactChatListRow(chat, chat.id == state.selectedChatId, shortCompact, labels, open, hooks.chatRowTrailingSlot, menuScope)
                    return@items
                }
                val active = chat.id == state.selectedChatId
                val interaction = remember(chat.id) { MutableInteractionSource() }
                val hovered by interaction.collectIsHoveredAsState()
                val pressed by interaction.collectIsPressedAsState()
                val shape = RoundedCornerShape(geometry.rowRadius)
                val trailingAction = hooks.chatRowTrailingSlot
                val hasActions = trailingAction != null
                val lifetime = remember(chat.id, menuScope, hasActions) { WideChatMenuLifetime() }
                DisposableEffect(lifetime) {
                    onDispose {
                        lifetime.mounted = false
                        if (wideMenu?.chatId == chat.id) wideMenu = null
                    }
                }
                val openedMenu = wideMenu?.takeIf { it.chatId == chat.id }
                fun openActions() { if (hasActions && lifetime.mounted) wideMenu = WideChatMenuSelection(chat.id) }
                val avatarSize = if (!compact) 44.dp else if (geometry.classic) 48.dp else if (geometry.tonal) 52.dp else 54.dp
                val rowModifier = if (compact) Modifier.fillMaxWidth().heightIn(min = avatarSize + 16.dp)
                    else Modifier.fillMaxWidth().padding(horizontal = geometry.rowInset).height(geometry.rowHeight)
                Box(rowModifier) {
                    Row(
                        Modifier
                            .then(if (compact) Modifier.fillMaxWidth().heightIn(min = avatarSize + 16.dp) else Modifier.fillMaxSize())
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
                            .pointerInput(chat.id, menuScope, hasActions) {
                                if (!hasActions) return@pointerInput
                                awaitPointerEventScope {
                                    var secondaryDown = false
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                                            secondaryDown = true
                                            event.changes.forEach { it.consume() }
                                        } else if (secondaryDown && !event.buttons.isSecondaryPressed) {
                                            secondaryDown = false
                                            event.changes.forEach { it.consume() }
                                            // Open after the secondary release, so that
                                            // the same gesture cannot select the popup item.
                                            if (event.type == PointerEventType.Release && event.changes.any {
                                                it.position.x >= 0f && it.position.x < size.width &&
                                                    it.position.y >= 0f && it.position.y < size.height
                                            }) openActions()
                                        }
                                    }
                                }
                            }
                            .onPreviewKeyEvent {
                                val menuKey = it.key == Key.Menu || (it.key == Key.F10 && it.isShiftPressed)
                                if (hasActions && menuKey) {
                                    if (it.type == KeyEventType.KeyDown) openActions()
                                    true
                                } else false
                            }
                            .combinedClickable(
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Button,
                                onClickLabel = chat.title,
                                onLongClickLabel = if (hasActions) "Действия с чатом" else null,
                                onLongClick = if (hasActions) ({ openActions() }) else null,
                                onClick = { open(chat.id) },
                            )
                            .pointerHoverIcon(PointerIcon.Hand)
                            .semantics { selected = active }
                            .testTag("chatListRow-${chat.id}")
                            .padding(horizontal = if (compact) 20.dp else 10.dp, vertical = if (compact) 8.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        WorkspaceAvatar(chat.title, chat.avatar, avatarSize)
                        Spacer(Modifier.width(if (compact) 14.dp else 10.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = chat.title,
                                    modifier = Modifier.weight(1f).testTag("wideListTitle-${chat.id}"),
                                    color = p.text,
                                    fontSize = if (compact) 16.sp else 14.sp,
                                    lineHeight = if (compact) 20.sp else 18.sp,
                                    fontWeight = if (compact && !geometry.classic) FontWeight.SemiBold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (chat.lastMessageTime.isNotBlank()) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = chat.lastMessageTime,
                                        modifier = Modifier.testTag("wideListTime-${chat.id}"),
                                        color = if (chat.unreadCount > 0 || chat.isMarkedAsUnread) p.accent else p.muted,
                                        fontSize = if (compact) 12.sp else 11.sp,
                                        lineHeight = if (compact) 15.sp else 13.sp,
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
                            Spacer(Modifier.height(if (compact) 3.dp else 2.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (chat.nativeMuted == true) {
                                    DesktopGlyphIcon(DesktopGlyph.BellOff, p.muted,
                                        Modifier.padding(end = 6.dp).size(16.dp)
                                            .testTag("chatMuted-${chat.id}").semantics { contentDescription = "Без уведомлений" })
                                }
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
                                    modifier = Modifier.weight(1f).testTag("wideListPreview-${chat.id}"),
                                    color = p.muted,
                                    fontSize = if (compact) 14.sp else 13.sp,
                                    lineHeight = if (compact) 18.sp else 16.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (chat.unreadCount > 0) {
                                    val unread = labels.unread(chat.unreadCount)
                                    Spacer(Modifier.width(6.dp))
                                    Box(
                                        Modifier
                                            .then(if (compact) Modifier.heightIn(min = 22.dp).widthIn(min = 22.dp) else Modifier.height(18.dp).widthIn(min = 18.dp))
                                            .clip(RoundedCornerShape(if (compact) 11.dp else 9.dp))
                                            .background(if (chat.nativeMuted == true) p.muted else p.accent)
                                            .clearAndSetSemantics { contentDescription = unread }
                                            .padding(horizontal = if (compact) 7.dp else 5.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                            color = if (chat.nativeMuted == true) p.panel else p.onAccent,
                                            fontSize = if (compact) 12.sp else 11.sp,
                                            lineHeight = if (compact) 15.sp else 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 1,
                                        )
                                    }
                                } else if (chat.isMarkedAsUnread) {
                                    Spacer(Modifier.width(6.dp))
                                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (chat.nativeMuted == true) p.muted else p.accent)
                                        .testTag("wideListMarkedUnread-${chat.id}")
                                        .clearAndSetSemantics { contentDescription = labels.markedUnread })
                                }
                            }
                        }
                    }
                    // Anchor the real action to its chat row without reserving
                    // title/preview width or sending on right-click/long-click.
                    if (trailingAction != null) DropdownMenu(
                        expanded = openedMenu != null,
                        onDismissRequest = { if (wideMenu === openedMenu) wideMenu = null },
                        modifier = Modifier.testTag("wideListActions-${chat.id}"),
                    ) {
                        CompositionLocalProvider(LocalChatRowActionContext provides ChatRowActionContext(
                            close = {
                                val canRun = lifetime.mounted && openedMenu != null && wideMenu === openedMenu
                                if (canRun) wideMenu = null
                                canRun
                            },
                            directAccessibleAction = true,
                        )) { trailingAction(chat) }
                    }
                }
            }
            if (state.chats.isNotEmpty() && (state.loadingMoreChats || state.chatsPaginationError || stalled)) {
                item(key = "chats-pagination") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (state.loadingMoreChats) {
                            Text(labels.loading, color = p.muted, fontSize = 11.sp)
                        } else {
                            TextButton(onClick = ::requestMore) {
                                Text(if (state.chatsPaginationError) "Повторить" else "Загрузить ещё", color = p.accent)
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
    val dayBefore: UiMessageDay? = null,
    val compactDirectionChanged: Boolean = false,
)

@Composable
private fun ThreadPane(
    id: Long,
    state: ChatWorkspaceState,
    labels: ChatLabels,
    back: Boolean,
    compactChrome: Boolean,
    compactBubbleMaxWidth: Dp?,
    tightHeader: Boolean,
    stackedHeader: Boolean,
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
    val profileAllowed by rememberUpdatedState(!back || !hooks.composerVoiceActive)
    val openProfile: ((Long) -> Unit)? = if (profileAllowed) hooks.onOpenProfile?.let { action ->
        { chatId -> if (profileAllowed) action(chatId) }
    } else null
    Column(modifier.fillMaxSize()) {
        WorkspaceThreadHeader(
            id = id, chat = chat, listed = listedChat != null, labels = labels,
            back = back, compactChrome = compactChrome, tightHeader = tightHeader, stackedHeader = stackedHeader,
            goBack = goBack, searchChat = searchChat, callChat = callChat, openProfile = openProfile,
            openChatSettings = hooks.onOpenChatSettings?.let { action -> { action(id) } },
        )
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))

        hooks.historyContextSlot?.invoke()

        // Slim 36dp flat player strip directly under the header.
        val player: (@Composable () -> Unit)? = chatTopPlayer ?: trackPlayer
        if (player != null) player()
        hooks.pinnedMessagesSlot?.invoke()

        val scroll = rememberLazyListState()
        val grouped = remember(state.messages, state.historyStartKnown, compactChrome) {
            val all = state.messages
            val days = if (compactChrome) timelineDaySeparators(all, state.historyStartKnown) else emptyMap()
            fun sameGroup(a: UiMessage, b: UiMessage) =
                a.outgoing == b.outgoing && (!compactChrome || a.day?.key == b.day?.key)
            all.mapIndexed { index, msg ->
                TimelineItem(
                    message = msg,
                    isFirstInGroup = index == 0 || !sameGroup(all[index - 1], msg),
                    isLastInGroup = index == all.lastIndex || !sameGroup(msg, all[index + 1]),
                    isVeryFirst = index == 0,
                    isVeryLast = index == all.lastIndex,
                    dayBefore = days[msg.id],
                    // Original date chapters are neutral cadence boundaries;
                    // a date/unknown break is not a fabricated sender change.
                    compactDirectionChanged = index > 0 && all[index - 1].outgoing != msg.outgoing && days[msg.id] == null,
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
                contentPadding = PaddingValues(horizontal = if (compactChrome) 0.dp else 14.dp, vertical = if (compactChrome) 16.dp else 10.dp),
                verticalArrangement = if (compactChrome) Arrangement.spacedBy(0.dp, Alignment.Bottom)
                    else Arrangement.spacedBy(if (geometry.glass) 3.dp else 2.dp),
            ) {
                items(grouped, key = { it.message.id }) { item ->
                    if (compactChrome) {
                        // Same native message key; chapters never change scroll-to-id indices,
                        // paging or actions. Only the bubble keeps the compact message inset.
                        Column(Modifier.fillMaxWidth()) {
                            item.dayBefore?.let { WorkspaceHistoryDateLabel(it, item.message.id) }
                            Box(Modifier.fillMaxWidth().padding(horizontal = 14.dp)) {
                                TimelineMessageRow(item, hooks, labels, compactBubbleMaxWidth)
                            }
                        }
                    } else TimelineMessageRow(item, hooks, labels, compactBubbleMaxWidth)
                }
                if (state.canLoadOlder || state.loadingOlder) {
                    item(key = "older") {
                        Box(Modifier.fillMaxWidth().padding(horizontal = if (compactChrome) 14.dp else 0.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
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
        CompositionLocalProvider(LocalCompactReplyChrome provides compactChrome) { hooks.composerTopSlot?.invoke() }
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
            botCommandSlot = hooks.botCommandSlot.takeIf { hooks.messageEdit == null && hooks.attachmentComposer?.active != true },
            failed = failed,
            labels = labels,
            attach = attach,
            startVoice = startVoice,
            send = send,
            attachmentReview = hooks.attachmentReviewSlot,
            attachmentActive = hooks.attachmentComposer?.active == true,
            attachmentCanSend = hooks.attachmentComposer?.canSend == true,
            voiceActive = hooks.composerVoiceActive,
            voiceSlot = hooks.voiceRecorderSlot,
            voiceError = hooks.composerVoiceError,
            onClearVoiceError = hooks.onClearComposerVoiceError,
            compact = compactChrome,
        )
    }
}

/** Compact identity always receives its full allocated width. At accessibility font sizes or
 * exceptionally narrow widths, its own row keeps the title legible without reducing action targets. */
@Composable
private fun WorkspaceThreadHeader(
    id: Long,
    chat: UiChat?,
    listed: Boolean,
    labels: ChatLabels,
    back: Boolean,
    compactChrome: Boolean,
    tightHeader: Boolean,
    stackedHeader: Boolean,
    goBack: () -> Unit,
    searchChat: (() -> Unit)?,
    callChat: (() -> Unit)?,
    openProfile: ((Long) -> Unit)?,
    openChatSettings: (() -> Unit)?,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val backAction: @Composable () -> Unit = {
        DesktopIconButton(
            glyph = DesktopGlyph.Back,
            contentDescription = labels.back,
            onClick = goBack,
            size = if (compactChrome) 48.dp else 36.dp,
            glyphSize = 18.dp,
            tint = p.text,
            tooltip = labels.back,
            modifier = Modifier.testTag("chatBackButton"),
        )
    }
    val identity: @Composable (Modifier) -> Unit = { anchorModifier ->
        val anchorInteraction = remember(id) { MutableInteractionSource() }
        val anchorHovered by anchorInteraction.collectIsHoveredAsState()
        val anchorShape = RoundedCornerShape(geometry.rowRadius.coerceAtMost(10.dp))
        Row(
            modifier = anchorModifier
                .then(if (compactChrome) Modifier.heightIn(min = 48.dp) else Modifier)
                .testTag("chatHeaderProfile")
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
                .padding(
                    horizontal = if (stackedHeader) 8.dp else if (tightHeader) 0.dp else if (compactChrome) 2.dp else 6.dp,
                    vertical = 3.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (chat != null) {
                WorkspaceAvatar(chat.title, chat.avatar, if (tightHeader) 32.dp else if (compactChrome) 40.dp else 36.dp)
                Spacer(Modifier.width(if (tightHeader) 6.dp else if (compactChrome) 8.dp else 9.dp))
            }
            Column(Modifier.weight(1f)) {
                // In Compose 1.13 String Text semantics reconstructs MultiParagraph
                // at the max constraint but keeps the actual intrinsic layout size.
                // Measure the compact labels at the allocated width, not wrap-content:
                // real line wrapping/ellipsis and GetTextLayoutResult agree.
                val labelWidth = if (compactChrome) Modifier.fillMaxWidth() else Modifier
                Text(
                    text = chat?.title.orEmpty(),
                    modifier = labelWidth.testTag("chatHeaderTitle"),
                    color = p.text,
                    fontSize = if (compactChrome) 17.sp else 14.sp,
                    lineHeight = if (compactChrome) 21.sp else 17.sp,
                    style = workspaceChatTextStyle(compactChrome),
                    fontWeight = FontWeight.SemiBold,
                    maxLines = if (tightHeader) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val online = chat?.isOnline == true || chat?.statusText.equals("online", ignoreCase = true)
                val status = when {
                    chat == null -> ""
                    !listed && chat.statusText.isBlank() -> ""
                    online -> "в сети"
                    chat.statusText.isNotBlank() -> chat.statusText
                    else -> "был(а) недавно"
                }
                if (status.isNotBlank()) {
                    Text(
                        text = status,
                        modifier = labelWidth.testTag("chatHeaderStatus"),
                        color = p.muted,
                        fontSize = if (compactChrome) 13.sp else 12.sp,
                        lineHeight = if (compactChrome) 16.sp else 14.sp,
                        style = workspaceChatTextStyle(compactChrome),
                        maxLines = if (tightHeader) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
    val searchAction: @Composable () -> Unit = {
        DesktopIconButton(
            glyph = DesktopGlyph.Search,
            contentDescription = "Поиск по сообщениям",
            onClick = { searchChat?.invoke() },
            enabled = searchChat != null,
            size = if (compactChrome) 48.dp else 36.dp,
            glyphSize = 18.dp,
            tooltip = "Поиск",
        )
    }
    val secondaryActions: @Composable () -> Unit = {
        if (compactChrome || stackedHeader) {
            CompactChatActions(callChat, openProfile?.let { action -> { action(id) } }, openChatSettings)
        } else {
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
            if (openChatSettings != null) DesktopIconButton(
                glyph = DesktopGlyph.Settings,
                contentDescription = "Настройки чата",
                onClick = openChatSettings,
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Настройки чата",
                modifier = Modifier.testTag("chatGhostSettings"),
            )
        }
    }
    if ((back || compactChrome) && stackedHeader) {
        Column(Modifier.fillMaxWidth().background(p.panel).testTag("chatHeader")) {
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                backAction()
                Spacer(Modifier.weight(1f))
                searchAction()
                secondaryActions()
            }
            identity(Modifier.fillMaxWidth())
        }
    } else {
        Row(
            Modifier.fillMaxWidth().then(if (compactChrome) Modifier.heightIn(min = 56.dp) else Modifier.height(DesktopMetrics.chatHeaderHeight))
                .background(p.panel).padding(horizontal = if (tightHeader) 0.dp else if (compactChrome) 4.dp else 6.dp)
                .testTag("chatHeader"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (back) backAction()
            identity(Modifier.weight(1f))
            searchAction()
            secondaryActions()
        }
    }
}

/** Narrow headers keep direct Search and one overflow for secondary actions.
 * Profile remains available both via the title/avatar and the explicit menu item. */
@Composable
private fun CompactChatActions(callChat: (() -> Unit)?, openProfile: (() -> Unit)?, openChatSettings: (() -> Unit)?) {
    val p = workspacePalette.current
    var open by remember { mutableStateOf(false) }
    Box {
        Box(
            Modifier.size(48.dp).clip(CircleShape)
                .clickable(role = Role.Button, onClickLabel = "Действия чата") { open = true }
                .semantics { contentDescription = "Действия чата" }
                .testTag("chatHeaderOverflow"),
            contentAlignment = Alignment.Center,
        ) {
            Text("⋮", color = p.text, fontSize = 26.sp)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Позвонить") },
                enabled = callChat != null,
                onClick = { open = false; callChat?.invoke() },
                modifier = Modifier.testTag("chatOverflowCall"),
            )
            DropdownMenuItem(
                text = { Text("Профиль") },
                enabled = openProfile != null,
                onClick = { open = false; openProfile?.invoke() },
                modifier = Modifier.testTag("chatOverflowProfile"),
            )
            if (openChatSettings != null) DropdownMenuItem(
                text = { Text("Настройки чата") },
                onClick = { open = false; openChatSettings() },
                modifier = Modifier.testTag("chatGhostSettings"),
            )
        }
    }
}

@Composable
private fun TimelineMessageRow(item: TimelineItem, hooks: ChatWorkspaceHooks, labels: ChatLabels, compactBubbleMaxWidth: Dp?) {
    val msg = item.message
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = if (compactBubbleMaxWidth != null) compactThreadCadence(item.isVeryFirst,item.compactDirectionChanged)
                else if (item.isFirstInGroup && !item.isVeryFirst) 6.dp else 0.dp),
        horizontalArrangement = if (msg.outgoing) Arrangement.End else Arrangement.Start,
    ) {
        val bubbleContent: @Composable () -> Unit = { TimelineBubble(item, hooks, labels, compactBubbleMaxWidth) }
        val decorator = hooks.messageBubbleDecorator
        if (decorator != null) decorator(msg, bubbleContent) else bubbleContent()
    }
}

@Composable
private fun TimelineBubble(item: TimelineItem, hooks: ChatWorkspaceHooks, labels: ChatLabels, compactBubbleMaxWidth: Dp?) {
    val msg = item.message
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val outgoing = msg.outgoing
    val first = item.isFirstInGroup
    val last = item.isLastInGroup
    val outer = geometry.bubbleRadius
    val inner = geometry.bubbleInnerRadius
    val compact = compactBubbleMaxWidth != null
    val shape = if (compact) compactThreadBubbleShape(outgoing,geometry) else if (outgoing) {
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
            .widthIn(max = compactBubbleMaxWidth ?: 460.dp)
            .then(if (compact) Modifier.compactThreadBubble(shape,bubbleColor).testTag("compactMessageBubble-${msg.id}")
                else Modifier.workspaceBubble(shape,bubbleColor))
            .padding(start = if (compact) 12.dp else 11.dp, end = if (compact) 12.dp else 11.dp,
                top = if (compact) 8.dp else 6.dp, bottom = 6.dp),
    ) {
        val handledCustom = hooks.messageCustomMedia?.invoke(msg) ?: false
        val media = msg.media
        if (!handledCustom && media != null) WorkspaceMediaBubble(media)
        hooks.messageReplySlot?.invoke(msg, compact)
        val showText = msg.text.isNotBlank() && (!handledCustom || msg.text != "[Media]")
        val annotatedText = remember(msg.text, msg.textStyles) { buildTimelineAnnotatedText(msg.text, msg.textStyles) }
        val hasAttachment = media != null || handledCustom
        if (hasAttachment && showText) Spacer(Modifier.height(4.dp))
        val linkPreview = msg.linkPreview?.takeIf {
            !msg.deleted && !msg.hasConcealedText && msg.status == UiMessageStatus.Sent
        }
        val hasExtra = msg.deleted || msg.edited || (msg.outgoing && msg.status != UiMessageStatus.Sent) || handledCustom || linkPreview != null
        val compactPlain = compact && showText && !hasExtra && msg.media == null
        val inlineMeta = !compact && showText && !hasExtra && msg.media == null && !msg.text.contains('\n') && msg.text.length <= 46
        if (compactPlain) {
            CompactThreadText(msg, annotatedText)
        } else if (inlineMeta) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = annotatedText,
                    modifier = Modifier.weight(1f, fill = false).testTag("messageText-${msg.id}"),
                    color = p.text,
                    fontSize = if (compactBubbleMaxWidth != null) 16.sp else 14.sp,
                    lineHeight = if (compactBubbleMaxWidth != null) 22.sp else 19.sp,
                )
                Spacer(Modifier.width(8.dp))
                WorkspaceMessageMetaRow(msg, Modifier.padding(bottom = 1.dp))
            }
        } else {
            if (showText) {
                Text(
                    text = annotatedText,
                    modifier = Modifier.testTag("messageText-${msg.id}"),
                    color = p.text,
                    fontSize = if (compactBubbleMaxWidth != null) 16.sp else 14.sp,
                    lineHeight = if (compactBubbleMaxWidth != null) 22.sp else 19.sp,
                    style = workspaceChatTextStyle(compact),
                )
            }
        }
        if (linkPreview != null) WorkspaceTimelineLinkPreview(msg.id, linkPreview, p, compact)
        // Stickers, unsupported message types and still-loading custom media arrive without text or a
        // standard media summary; render a compact fallback so the bubble never collapses to an empty box.
        if (!hasAttachment && !showText && linkPreview == null) {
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
        if (!inlineMeta && !compactPlain) WorkspaceMessageMeta(msg,compact=compact)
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
    attachmentReview: (@Composable () -> Unit)? = null,
    attachmentActive: Boolean = false,
    attachmentCanSend: Boolean = false,
    voiceActive: Boolean = false,
    voiceSlot: (@Composable () -> Unit)? = null,
    voiceError: String? = null,
    onClearVoiceError: (() -> Unit)? = null,
    compact: Boolean = false,
    botCommandSlot: (@Composable (Boolean, Boolean, (String) -> Unit) -> Unit)? = null,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val botFocus = remember { FocusRequester() }
    var botFocusRequest by remember { mutableIntStateOf(0) }
    val latestEnabled by rememberUpdatedState(enabled)
    val latestDraftChange by rememberUpdatedState(onDraftChange)
    LaunchedEffect(botFocusRequest, voiceActive, attachmentActive) {
        if (botFocusRequest > 0 && latestEnabled && !voiceActive && !attachmentActive && botCommandSlot != null) {
            botFocusRequest = 0
            runCatching { botFocus.requestFocus() }
        }
    }
    Column(Modifier.fillMaxWidth().background(p.panel)) {
        if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
        attachmentReview?.invoke()
        val validSend = if (attachmentActive) enabled && attachmentCanSend && attachmentCaptionLength(draft) <= ATTACHMENT_CAPTION_LIMIT
            else canSubmit(draft, enabled)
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
            val editor: @Composable (Modifier) -> Unit = { fieldModifier ->
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    enabled = enabled,
                    modifier = fieldModifier
                        .then(if (botCommandSlot != null) Modifier.focusRequester(botFocus) else Modifier)
                        .heightIn(min = if (compact) 48.dp else 34.dp, max = 120.dp)
                        .testTag("composerField")
                        .padding(start = if (compact) 16.dp else 6.dp, end = if (compact) 12.dp else 6.dp)
                        .onPreviewKeyEvent {
                            if (it.type == KeyEventType.KeyDown && it.key == Key.Enter &&
                                (it.isCtrlPressed || it.isMetaPressed) && validSend
                            ) {
                                send(); true
                            } else false
                        },
                    textStyle = if (compact) {
                        // Original FormattingTextField uses a fresh 16/24sp editor
                        // style, not the Material body tracking of the placeholder.
                        TextStyle(color = p.text, fontFamily = FontFamily.Default, fontWeight = FontWeight.Normal,
                            fontSize = 16.sp, lineHeight = 24.sp, letterSpacing = 0.sp)
                    } else TextStyle(color = p.text, fontSize = 14.sp, lineHeight = 19.sp),
                    cursorBrush = SolidColor(p.accent),
                    maxLines = 5,
                    decorationBox = { innerTextField ->
                        Box(Modifier.fillMaxWidth().padding(vertical = if (compact) 12.dp else 6.dp), contentAlignment = Alignment.CenterStart) {
                            if (draft.isEmpty()) {
                                Text(if (attachmentActive) "Подпись" else labels.message, color = p.muted, fontSize = if (compact) 16.sp else 14.sp,
                                    lineHeight = if (compact) 24.sp else 19.sp, maxLines = 1,
                                    style = workspaceChatTextStyle(compact))
                            }
                            innerTextField()
                        }
                    },
                )
            }
            val attachAction: @Composable () -> Unit = {
                if (attach != null) {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Paperclip,
                        contentDescription = "Прикрепить файл",
                        onClick = attach,
                        enabled = enabled,
                        size = if (compact) 48.dp else 36.dp,
                        glyphSize = if (compact) 24.dp else 18.dp,
                        tooltip = "Прикрепить файл",
                        shape = if (compact) CircleShape else null,
                        modifier = if (compact) Modifier.testTag("compactComposerAttach") else Modifier,
                    )
                } else {
                    Spacer(Modifier.width(4.dp))
                }
            }
            val action: @Composable () -> Unit = {
                if (draft.isNotEmpty() || attachmentActive) {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Send,
                        contentDescription = labels.send,
                        onClick = send,
                        enabled = validSend,
                        filled = !compact || validSend,
                        size = if (compact) 48.dp else 34.dp,
                        glyphSize = if (compact) 24.dp else 16.dp,
                        tooltip = labels.send,
                        shape = if (compact) CircleShape else null,
                        modifier = Modifier.testTag(if (attachmentActive) "attachmentSendBatch" else "composerSend"),
                    )
                } else {
                    DesktopIconButton(
                        glyph = DesktopGlyph.Mic,
                        contentDescription = "Голосовое сообщение",
                        onClick = { startVoice?.invoke() },
                        enabled = enabled && (!compact || startVoice != null),
                        filled = compact && enabled && startVoice != null,
                        size = if (compact) 48.dp else 36.dp,
                        glyphSize = if (compact) 24.dp else 18.dp,
                        tooltip = "Голосовое сообщение",
                        shape = if (compact) CircleShape else null,
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = DesktopMetrics.composerMinHeight)
                    .padding(horizontal = if (compact) 10.dp else 6.dp, vertical = if (compact) (if (geometry.glass) 4.dp else 8.dp) else 5.dp),
                verticalAlignment = if (compact) Alignment.Bottom else Alignment.CenterVertically,
            ) {
                if (botCommandSlot != null && !attachmentActive) {
                    botCommandSlot(enabled, compact) { text ->
                        if (latestEnabled) {
                            latestDraftChange(text)
                            botFocusRequest++
                        }
                    }
                }
                if (compact) {
                    if (attach != null) {
                        attachAction()
                        Spacer(Modifier.width(8.dp))
                    }
                    Box(
                        Modifier.weight(1f).heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(if (geometry.classic) 4.dp else 20.dp))
                            .background(p.searchField).testTag("compactComposerPill"),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        editor(Modifier.fillMaxWidth())
                    }
                    Spacer(Modifier.width(8.dp))
                } else {
                    attachAction()
                    editor(Modifier.weight(1f))
                    Spacer(Modifier.width(2.dp))
                }
                action()
            }
        }
        if (attachmentActive && attachmentCaptionLength(draft) * 10 >= ATTACHMENT_CAPTION_LIMIT * 9) {
            Text("${attachmentCaptionLength(draft)} / $ATTACHMENT_CAPTION_LIMIT", modifier = Modifier.padding(horizontal = 12.dp),
                color = if (attachmentCaptionLength(draft) > ATTACHMENT_CAPTION_LIMIT) MaterialTheme.colorScheme.error else p.muted,
                fontSize = 11.sp)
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
