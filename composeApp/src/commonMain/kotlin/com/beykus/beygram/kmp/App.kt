package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.contacts.ContactDirectoryGateway
import com.beykus.beygram.kmp.contacts.ContactsHost
import com.beykus.beygram.kmp.folders.ChatFoldersGateway
import com.beykus.beygram.kmp.folders.FoldersWorkspaceRail
import com.beykus.beygram.kmp.folders.FoldersWorkspaceStrip
import com.beykus.beygram.kmp.folders.toUiChat
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.NotificationsController
import com.beykus.beygram.kmp.notifications.NotificationsWorkspaceHost
import com.beykus.beygram.kmp.proxy.ProxyAuthControl
import com.beykus.beygram.kmp.search.ChatSearchGateway
import com.beykus.beygram.kmp.search.ChatSearchHost
import com.beykus.beygram.kmp.search.GlobalSearchChatItem
import com.beykus.beygram.kmp.search.GlobalSearchGateway
import com.beykus.beygram.kmp.search.GlobalSearchSessionState
import com.beykus.beygram.kmp.search.GlobalSearchWorkspaceHost
import com.beykus.beygram.kmp.stickers.RichChatMediaSlot
import com.beykus.beygram.kmp.stickers.RichMediaMessage
import com.beykus.beygram.kmp.stickers.StickerAndVideoNoteGateway
import com.beykus.beygram.kmp.stickers.rawMediaLoader
import com.beykus.beygram.kmp.ui.*
import com.beykus.beygram.kmp.ui.interactions.*
import com.beykus.beygram.kmp.ui.stickers.LocalRawMediaLoader
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderInlineDock
import com.beykus.beygram.kmp.voicerecorder.VoiceRecorderGateway
import com.beykus.beygram.kmp.voicerecorder.rememberVoiceRecorderBinding
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
fun App(
    gateway: Telegram,
    documentChooser: DocumentChooser? = null,
    appearanceStore: AppearanceStore? = null,
    onLightChrome: ((Boolean, Int) -> Unit)? = null,
    enableNotifications: Boolean = true,
    onOpenWindow: () -> Unit = {},
    onExitApplication: () -> Unit = {},
    onCheckUpdates: (() -> Unit)? = null,
) {
    val login by gateway.login.collectAsState(LoginStep.Loading)
    val authEpochState = gateway.authEpoch?.collectAsState() ?: remember { mutableStateOf(0L) }
    val authEpoch = authEpochState.value
    var settingsOpen by remember(gateway, authEpoch) { mutableStateOf(false) }
    var notificationPreferences by remember(gateway, authEpoch) { mutableStateOf(NotificationPreferences()) }
    var selfProfile by remember(gateway, authEpoch) { mutableStateOf<SelfProfile?>(null) }
    val drawerNavigation = remember(gateway, authEpoch) { DesktopDrawerNavigation() }
    var playerPanelOpenSignal by remember(gateway, authEpoch) { mutableIntStateOf(0) }
    var playerPanelCloseSignal by remember(gateway, authEpoch) { mutableIntStateOf(0) }

    LaunchedEffect(gateway, authEpoch, login) {
        selfProfile = if (login == LoginStep.Ready) {
            try { gateway.selfProfile() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        } else null
    }

    if (enableNotifications && gateway is NotificationsController) {
        key(gateway, authEpoch) {
            NotificationsWorkspaceHost(
                controller = gateway,
                authorized = login == LoginStep.Ready,
                mediaGateway = gateway as? ChatMediaGateway,
                preferences = notificationPreferences,
                onOpenWindow = onOpenWindow,
                onExitApplication = onExitApplication,
                authEpoch = authEpoch,
            )
        }
    }

    AppearanceHost(appearanceStore, onLightChrome) { openAppearance ->
        key(gateway, authEpoch) {
            // Android UI Automator (uiautomator dump) only sees testTag values as resource-id when
            // the app root opts in to testTagsAsResourceId. Inert on Desktop/iOS.
            Box(Modifier.fillMaxSize().appTestTagsAsResourceId()) {
                MusicFrame(
                    sessionKey = login == LoginStep.Ready,
                    telegramMusic = (gateway as? TdGateway)?.telegramMusicGateway,
                    openAppearance = openAppearance,
                    openSettings = if (login == LoginStep.Ready) ({ settingsOpen = true }) else null,
                    drawerProfile = selfProfile?.let { profile ->
                        DesktopDrawerProfile(
                            name = profile.name.ifBlank { "BeyGram" },
                            username = profile.username,
                            phone = profile.phone,
                            avatar = profile.avatar?.workspaceRef(),
                        )
                    },
                    onOpenSaved = { drawerNavigation.requestSaved() },
                    onOpenContacts = { drawerNavigation.requestContacts() },
                    onPlayerPanelOpened = { playerPanelOpenSignal++ },
                    playerPanelCloseSignal = playerPanelCloseSignal,
                ) {
                    TelegramSurface(
                        gateway,
                        documentChooser,
                        login,
                        onOpenSettings = { settingsOpen = true },
                        onOpenAppearance = openAppearance,
                        drawerNavigation = drawerNavigation,
                        playerPanelOpenSignal = playerPanelOpenSignal,
                        onOpenProfile = { playerPanelCloseSignal++ },
                    )
                }
                if (settingsOpen && login == LoginStep.Ready) {
                    WorkspaceSettingsDialog(
                        gateway = gateway,
                        notificationPreferences = notificationPreferences,
                        onNotificationPreferencesChange = { notificationPreferences = it },
                        openAppearance = openAppearance,
                        onCheckUpdates = onCheckUpdates,
                        onDismiss = { settingsOpen = false },
                    )
                }
            }
        }
    }
}

@Composable
private fun TelegramSurface(
    gateway: Telegram,
    documentChooser: DocumentChooser?,
    login: LoginStep,
    onOpenSettings: () -> Unit = {},
    onOpenAppearance: () -> Unit,
    drawerNavigation: DesktopDrawerNavigation? = null,
    playerPanelOpenSignal: Int = 0,
    onOpenProfile: () -> Unit = {},
) {
    var nativeVersion by remember { mutableStateOf("") }
    val qrState by (gateway.qrLogin?.collectAsState() ?: remember { mutableStateOf<QrLoginState>(QrLoginState.None) })
    val qrVisible = login == LoginStep.Qr || qrState != QrLoginState.None
    var selected by remember { mutableStateOf<ChatRow?>(null) }
    var rows by remember { mutableStateOf(emptyList<ChatRow>()) }
    var messages by remember { mutableStateOf(emptyList<TextRow>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val timeline = remember(selected?.id) { ChatTimeline() }
    val visibleTimeline by rememberUpdatedState(timeline)
    var paging by remember(selected?.id) { mutableStateOf(false) }
    var canPage by remember(selected?.id) { mutableStateOf(false) }
    var pageError by remember(selected?.id) { mutableStateOf(false) }
    var readThrough by remember(selected?.id) { mutableStateOf<Long?>(null) }
    val chatSearchGateway = gateway as? ChatSearchGateway
    val searchIdentityVerified = chatSearchGateway?.chatSearchIdentityVerified?.collectAsState()?.value != false
    val searchOwnerRevision = chatSearchGateway?.chatSearchOwnerRevision?.collectAsState()?.value ?: 0L
    var chatSearchOpen by remember(selected?.id) { mutableStateOf(false) }
    var searchAnchorId by remember(selected?.id) { mutableStateOf<Long?>(null) }
    var anchorOwnerRevision by remember(selected?.id) { mutableLongStateOf(-1L) }
    var historyScrollRevision by remember(selected?.id) { mutableLongStateOf(0L) }
    var holdLatestForIdentity by remember(selected?.id) { mutableStateOf(false) }

    val foldersGateway = remember(gateway) { gateway as? ChatFoldersGateway }
    val activeChatListState = foldersGateway?.activeChatList?.collectAsState()
    val activeFolderChatsState = foldersGateway?.activeChats?.collectAsState()
    val chatFoldersState = foldersGateway?.chatFolders?.collectAsState()
    val mainLoadStateState = foldersGateway?.mainLoadState?.collectAsState()
    val folderLoadStatesState = foldersGateway?.folderLoadStates?.collectAsState()

    LaunchedEffect(foldersGateway, login) {
        if (foldersGateway != null && login == LoginStep.Ready) {
            runCatching { foldersGateway.selectChatList(foldersGateway.activeChatList.value) }
        }
    }

    var searchOpen by remember(gateway) { mutableStateOf(false) }
    val searchSession = remember(gateway) { GlobalSearchSessionState() }
    var profileChatId by remember(gateway) { mutableStateOf<Long?>(null) }
    var contactsOpen by remember(gateway) { mutableStateOf(false) }

    LaunchedEffect(playerPanelOpenSignal) {
        if (playerPanelOpenSignal > 0) profileChatId = null
    }

    var replyTarget by remember(selected?.id) { mutableStateOf<Pair<Long, UiReplyPreview>?>(null) }
    var editTarget by remember(selected?.id) { mutableStateOf<Pair<Long, UiReplyPreview>?>(null) }
    var forwardMessageId by remember(selected?.id) { mutableStateOf<Long?>(null) }
    var jumpToMessageId by remember(selected?.id) { mutableStateOf<Long?>(null) }
    var draftOverride by remember(selected?.id) { mutableStateOf<Pair<Long, String>?>(null) }
    var reactionsByMessage by remember(selected?.id) { mutableStateOf<Map<Long, List<UiReaction>>>(emptyMap()) }
    var richMediaById by remember(selected?.id) { mutableStateOf<Map<Long, RichMediaMessage>>(emptyMap()) }

    fun returnToLatest() {
        searchAnchorId = null
        anchorOwnerRevision = -1L
        historyScrollRevision++
        jumpToMessageId = null
        timeline.resetWindow()
        messages = emptyList()
        paging = false
        canPage = false
        pageError = false
        loading = true
    }

    LaunchedEffect(chatSearchGateway, searchIdentityVerified, searchOwnerRevision, selected?.id) {
        if (searchAnchorId != null && (!searchIdentityVerified || anchorOwnerRevision != searchOwnerRevision)) {
            holdLatestForIdentity = !searchIdentityVerified
            returnToLatest()
        }
        if (searchIdentityVerified) holdLatestForIdentity = false
    }

    fun operation(job: suspend () -> Unit) {
        if (busy) return
        busy = true; error = ""
        scope.launch {
            try { job() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Запрос не выполнен. Проверьте данные или подключение и повторите." }
            finally { busy = false }
        }
    }

    val allowEmbeddedIdentity = AllowEmbeddedTelegramIdentity.current
    val appIdentity = remember(allowEmbeddedIdentity) {
        if (allowEmbeddedIdentity) embeddedTelegramIdentity() else null
    }
    var triedIdentity by remember(gateway) { mutableStateOf(false) }
    var applyingIdentity by remember(gateway) { mutableStateOf(false) }

    LaunchedEffect(gateway, login) {
        if (login != LoginStep.AppKeys || appIdentity == null || triedIdentity) return@LaunchedEffect
        applyingIdentity = true
        triedIdentity = true
        try {
            withTimeout(8_000L) {
                gateway.configure(appIdentity.id, appIdentity.hash)
                gateway.login.first { it != LoginStep.AppKeys && it != LoginStep.Loading }
            }
        } catch (_: TimeoutCancellationException) {
            error = "Не удалось использовать встроенные ключи Telegram. Введите свои ниже."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Не удалось использовать встроенные ключи Telegram. Введите свои ниже."
        } finally {
            applyingIdentity = false
        }
    }

    LaunchedEffect(gateway) {
        try { nativeVersion = gateway.start() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Не удалось запустить TDLib." }
    }

    LaunchedEffect(gateway, login, selected?.id) {
        (gateway as? NotificationsController)?.updatePresentation(
            NotificationPresentation(
                foreground = login == LoginStep.Ready,
                openedChats = setOfNotNull(selected?.id),
            ),
        )
    }

    LaunchedEffect(gateway, login, selected?.id) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready) return@LaunchedEffect
        gateway.removedTimelineRows.collect { (id, removed) ->
            if (id == chatId && visibleTimeline === timeline) {
                timeline.remove(removed)
                messages = timeline.rows
                canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
            }
        }
    }

    LaunchedEffect(gateway, login, selected?.id) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready) return@LaunchedEffect
        gateway.changedTimelineRows.collect { (id, message, contentRevision) ->
            if (id == chatId && visibleTimeline === timeline) {
                val revision = timeline.beginEdit(message, contentRevision)
                if (revision != null) {
                    messages = timeline.rows
                    launch {
                        val updated = try { gateway.timelineRow(id, message) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        if (visibleTimeline === timeline) {
                            timeline.completeEdit(message, revision, updated)
                            messages = timeline.rows
                            canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(gateway, login, selected, reload) {
        if (login != LoginStep.Ready) {
            messages = emptyList(); rows = emptyList(); selected = null
            searchOpen = false; profileChatId = null; contactsOpen = false
            return@LaunchedEffect
        }
        val current = selected
        loading = true
        try {
            if (current == null) {
                if (foldersGateway == null) rows = gateway.chats()
                loading = false
            } else {
                gateway.open(current.id)
                try {
                    // Keep the native chat open, but actually cancel the latest
                    // history collector while a distant search context is displayed.
                    snapshotFlow { searchAnchorId == null && !holdLatestForIdentity }.collectLatest { live ->
                        if (!live) {
                            if (searchAnchorId != null) loading = false
                        } else {
                            val windowRevision = historyScrollRevision
                            gateway.observeHistory(current.id).collect {
                                if (selected?.id == current.id && searchAnchorId == null &&
                                    !holdLatestForIdentity && historyScrollRevision == windowRevision) {
                                    timeline.refresh(it); messages = timeline.rows; readThrough = timeline.outboxReadThrough
                                    canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
                                    loading = false
                                }
                            }
                        }
                    }
                } finally { withContext(NonCancellable) { gateway.leave(current.id) } }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { loading = false; error = "Не удалось загрузить экран. Нажмите «Обновить», чтобы повторить." }
    }

    val tdGateway = gateway as? TdGateway
    val profiles = remember(tdGateway) { tdGateway?.profiles() }
    val interactions = remember(tdGateway) { tdGateway?.messageInteractions() }
    val richGateway = gateway as? StickerAndVideoNoteGateway

    LaunchedEffect(tdGateway, selected?.id, messages) {
        if (tdGateway == null || login != LoginStep.Ready || selected == null) return@LaunchedEffect
        val refs = messages.takeLast(24).flatMap { row ->
            val m = row.media ?: return@flatMap emptyList()
            listOfNotNull(
                m.thumbnail?.takeIf { it.canDownload },
                m.file?.takeIf {
                    it.canDownload && (m.kind == ChatMediaKind.Voice || (m.kind == ChatMediaKind.Photo && m.thumbnail == null))
                },
            )
        }
        if (refs.isNotEmpty()) tdGateway.prefetchMedia(refs)
    }

    LaunchedEffect(richGateway, selected?.id, messages, searchAnchorId) {
        // This legacy rich-media request fetches the latest page by chat.
        // Do not fetch or overlay that unrelated page on a historical window.
        if (searchAnchorId != null) { richMediaById = emptyMap(); return@LaunchedEffect }
        val chatId = selected?.id ?: return@LaunchedEffect
        if (richGateway == null || login != LoginStep.Ready) return@LaunchedEffect
        val loaded = runCatching { richGateway.richMediaHistory(chatId, maxOf(50, messages.size)) }.getOrNull()
        if (loaded != null && selected?.id == chatId && searchAnchorId == null) {
            richMediaById = loaded.associateBy { it.id }
        }
    }

    LaunchedEffect(interactions, selected?.id, messages) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (interactions == null || login != LoginStep.Ready) return@LaunchedEffect
        val recentIds = messages.takeLast(30).map { it.id }.filter { it > 0L }
        val loaded = buildMap<Long, List<UiReaction>> {
            for (msgId in recentIds) {
                val list = runCatching { interactions.reactions(chatId, msgId) }.getOrNull() ?: continue
                if (list.isNotEmpty()) {
                    put(msgId, list.map { UiReaction(it.emoji, it.count, it.chosen, it.customEmojiId) })
                }
            }
        }
        if (selected?.id == chatId) reactionsByMessage = loaded
    }

    if (login == LoginStep.Ready) {
        val chat = selected
        val shownMessages = if (searchAnchorId != null &&
            (!searchIdentityVerified || anchorOwnerRevision != searchOwnerRevision)) emptyList() else messages
        val activeChatList = activeChatListState?.value ?: com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main
        val activeFolderChats = activeFolderChatsState?.value.orEmpty()
        val folderLoadStates = folderLoadStatesState?.value.orEmpty()
        val mainLoadState = mainLoadStateState?.value ?: com.beykus.beygram.kmp.folders.ChatFolderLoadState(hasMore = false)
        val activeLoadState = when (activeChatList) {
            com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main -> mainLoadState
            is com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder ->
                folderLoadStates[activeChatList.folderId] ?: com.beykus.beygram.kmp.folders.ChatFolderLoadState()
        }
        val displayChats = remember(rows, activeFolderChats, foldersGateway) {
            if (foldersGateway != null) {
                activeFolderChats.map { it.toUiChat() }
            } else {
                rows.map { UiChat(it.id, it.title, avatar = it.avatar?.workspaceRef()) }
            }
        }
        val chatMedia = remember(gateway) { mediaLoader(gateway) }
        val rawLoader = remember(richGateway) { richGateway?.let(::rawMediaLoader) }
        val safeCopy = rememberSafeClipboardCopy()

        fun chatRowFor(ui: UiChat): ChatRow =
            rows.firstOrNull { it.id == ui.id }
                ?: activeFolderChats.firstOrNull { it.id == ui.id }?.let { ChatRow(it.id, it.title, it.avatar) }
                ?: ChatRow(ui.id, ui.title)

        LaunchedEffect(drawerNavigation?.savedRequests) {
            if ((drawerNavigation?.savedRequests ?: 0) > 0) {
                val saved = displayChats.firstOrNull {
                    it.kind == UiChatKind.Saved ||
                        it.title.contains("Saved", ignoreCase = true) ||
                        it.title.contains("Сохран", ignoreCase = true) ||
                        it.title.contains("Избран", ignoreCase = true)
                }
                if (saved != null) {
                    contactsOpen = false
                    searchOpen = false
                    selected = chatRowFor(saved)
                }
            }
        }
        LaunchedEffect(drawerNavigation?.contactsRequests) {
            if ((drawerNavigation?.contactsRequests ?: 0) > 0) {
                searchOpen = false
                contactsOpen = true
            }
        }

        Column(Modifier.fillMaxSize()) {
            if (error.isNotEmpty()) TextButton(onClick = { error = ""; reload++ }) { Text("Обновить") }

            val openProfileId = profileChatId
            val desktopChrome = LocalDesktopChrome.current
            val chooseAttachment = if (chat != null && documentChooser != null) {
                val attachmentEpoch = remember(gateway, chat.id) { gateway.authEpoch?.value }
                val currentLogin by rememberUpdatedState(login)
                val attachmentCurrent: () -> Boolean = {
                    selected?.id == chat.id && gateway.authEpoch?.value == attachmentEpoch &&
                        ((gateway.login as? kotlinx.coroutines.flow.StateFlow<LoginStep>)?.value ?: currentLogin) == LoginStep.Ready &&
                        (gateway as? NotificationsController)?.notificationIdentityVerified?.value != false
                }
                // Owner authority and temporary historical navigation are different:
                // a late selection from the same owner remains a reviewable draft.
                val attachmentCanAct: () -> Boolean = {
                    searchAnchorId == null && !holdLatestForIdentity
                }
                rememberAttachmentActions(
                    chat.id, documentChooser, isCurrent = attachmentCurrent,
                    enabled = attachmentCanAct(), canAct = attachmentCanAct,
                ) { document ->
                    if (!attachmentCurrent() || !attachmentCanAct()) throw DocumentNotQueuedException()
                    // TdGateway rechecks this live guard after its suspending reservation
                    // and immediately before native dispatch, without weakening owner checks.
                    gateway.sendDocument(chat.id, document, attachmentEpoch) {
                        attachmentCurrent() && attachmentCanAct()
                    }
                    if (attachmentCurrent()) reload++
                }
            } else null

            val searchGateway = gateway as? GlobalSearchGateway
            val voiceGateway = gateway as? VoiceRecorderGateway
            val voiceBinding = rememberVoiceRecorderBinding(
                chatId = chat?.id ?: 0L,
                gateway = voiceGateway,
                enabled = !loading && !busy,
                onSent = { reload++ },
            )

            suspend fun refreshMessageReactions(chatId: Long, messageId: Long) {
                if (interactions == null) return
                val updated = runCatching { interactions.reactions(chatId, messageId) }.getOrNull() ?: return
                reactionsByMessage = reactionsByMessage + (
                    messageId to updated.map { UiReaction(it.emoji, it.count, it.chosen, it.customEmojiId) }
                    )
            }

            val contactsGateway = gateway as? ContactDirectoryGateway
            val hooks = ChatWorkspaceHooks(
                chatListHeaderTrailing = if (contactsGateway != null) ({
                    TextButton(onClick = { searchOpen = false; contactsOpen = true },
                        modifier = Modifier.testTag("contactsNavButton")) { Text("Адресная книга") }
                }) else null,
                folderTabsSlot = if (foldersGateway != null) {
                    {
                        FoldersWorkspaceStrip(gateway = foldersGateway)
                    }
                } else null,
                folderRailSlot = if (foldersGateway != null) {
                    {
                        FoldersWorkspaceRail(gateway = foldersGateway)
                    }
                } else null,
                folderRailTopSlot = desktopChrome.railTop,
                folderRailBottomSlot = desktopChrome.railBottom,
                chatTopPlayerSlot = desktopChrome.chatTopPlayer,
                onOpenSearch = if (searchGateway != null) ({ searchOpen = true }) else null,
                rightInspectorSlot = if (tdGateway != null && profiles != null && openProfileId != null) {
                    {
                        ProfileWorkspaceScreen(
                            gateway = profiles,
                            chatId = openProfileId,
                            onBack = { profileChatId = null },
                            onOpenSearch = {
                                profileChatId = null
                                if (gateway is GlobalSearchGateway) searchOpen = true
                            },
                            onOpenNotifications = onOpenSettings,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                } else null,
                chatListOverride = when {
                    contactsOpen -> { listModifier ->
                        ContactsHost(
                            gateway = contactsGateway,
                            onOpenChat = { picked ->
                                contactsOpen = false
                                searchOpen = false
                                // Selecting the already-open contact must not discard
                                // its history: the selected-chat effect would not restart.
                                if (picked.id != selected?.id) {
                                    error = ""
                                    messages = emptyList()
                                    selected = picked
                                }
                            },
                            onClose = { contactsOpen = false },
                            modifier = listModifier,
                        )
                    }
                    searchGateway != null && searchOpen -> { listModifier ->
                        val recent = remember(displayChats, activeFolderChats, rows, foldersGateway) {
                            if (foldersGateway != null) {
                                activeFolderChats.map {
                                    GlobalSearchChatItem(
                                        id = it.id,
                                        title = it.title,
                                        avatar = it.avatar,
                                        isGroup = it.isGroup,
                                        isChannel = it.isChannel,
                                    )
                                }
                            } else {
                                rows.map { GlobalSearchChatItem(id = it.id, title = it.title, avatar = it.avatar) }
                            }
                        }
                        GlobalSearchWorkspaceHost(
                            gateway = searchGateway,
                            modifier = listModifier,
                            session = searchSession,
                            recentChats = recent,
                            labels = com.beykus.beygram.kmp.ui.search.UiGlobalSearchLabels.Russian,
                            onOpenChat = { item ->
                                selected = ChatRow(item.id, item.title, item.avatar)
                                searchOpen = false
                            },
                            onOpenPublicChat = { item ->
                                selected = ChatRow(item.id, item.title, item.avatar)
                                searchOpen = false
                            },
                            onOpenMessage = { chatId, _ ->
                                val match = rows.firstOrNull { it.id == chatId }
                                    ?: activeFolderChats.firstOrNull { it.id == chatId }?.let { ChatRow(it.id, it.title, it.avatar) }
                                    ?: ChatRow(chatId, "Чат #$chatId")
                                selected = match
                                searchOpen = false
                            },
                            onClose = { searchOpen = false },
                        )
                    }
                    else -> null
                },
                onOpenProfile = if (tdGateway != null) ({ id ->
                    // Profile and the side player panel are mutually exclusive: a single click works.
                    onOpenProfile()
                    profileChatId = id
                }) else null,
                messageBubbleDecorator = if (interactions != null && chat != null) {
                    { msg, content ->
                        val activeReactions = reactionsByMessage[msg.id].orEmpty()
                        MessageContextMenuAnchor(
                            canReply = !msg.deleted && msg.id > 0L,
                            canCopy = msg.text.isNotBlank(),
                            canEdit = msg.outgoing && !msg.deleted && msg.id > 0L && msg.text.isNotBlank(),
                            canForward = !msg.deleted && msg.id > 0L,
                            canDelete = !msg.deleted && msg.id > 0L,
                            onAction = { action ->
                                when (action) {
                                    UiMessageAction.Reply -> scope.launch {
                                        val preview = runCatching { interactions.replyPreview(chat.id, msg.id) }.getOrNull()
                                        editTarget = null
                                        replyTarget = msg.id to UiReplyPreview(
                                            title = preview?.senderName?.ifBlank { chat.title } ?: chat.title,
                                            text = preview?.text?.ifBlank { msg.text } ?: msg.text,
                                            isEdit = false,
                                        )
                                    }
                                    UiMessageAction.Copy -> scope.launch {
                                        val copied = runCatching { interactions.copyText(chat.id, msg.id) }.getOrNull()
                                            ?.ifBlank { msg.text } ?: msg.text
                                        if (copied.isNotBlank() && !safeCopy(copied)) {
                                            error = CLIPBOARD_BUSY_MESSAGE
                                        }
                                    }
                                    UiMessageAction.Edit -> {
                                        replyTarget = null
                                        editTarget = msg.id to UiReplyPreview("Редактирование", msg.text, isEdit = true)
                                        draftOverride = chat.id to msg.text
                                    }
                                    UiMessageAction.Forward -> {
                                        forwardMessageId = msg.id
                                    }
                                    UiMessageAction.Delete -> scope.launch {
                                        // observeHistory / changedTimelineRows update the row; no reload++.
                                        runCatching { interactions.deleteMessage(chat.id, msg.id, forEveryone = true) }
                                            .onFailure { error = "Не удалось удалить сообщение." }
                                    }
                                }
                            },
                            onReaction = { emoji ->
                                scope.launch {
                                    val chosen = activeReactions.any { it.emoji == emoji && it.chosen }
                                    runCatching {
                                        if (chosen) interactions.removeReaction(chat.id, msg.id, emoji)
                                        else interactions.addReaction(chat.id, msg.id, emoji)
                                    }
                                    refreshMessageReactions(chat.id, msg.id)
                                }
                            },
                            content = content,
                        )
                    }
                } else null,
                messageCustomMedia = if (richGateway != null) {
                    { msg ->
                        val rich = richMediaById[msg.id]
                        if (rich != null && (rich.sticker != null || rich.videoNote != null)) {
                            RichChatMediaSlot(rich)
                            true
                        } else {
                            false
                        }
                    }
                } else null,
                messageFooterSlot = if (interactions != null && chat != null) {
                    { msg ->
                        val reactions = msg.reactions
                        if (reactions.isNotEmpty()) {
                            Spacer(Modifier.height(4.dp))
                            MessageReactionBar(
                                reactions = reactions,
                                onReactionClick = { reaction ->
                                    if (reaction.emoji.isNotBlank()) {
                                        scope.launch {
                                            runCatching {
                                                if (reaction.chosen) interactions.removeReaction(chat.id, msg.id, reaction.emoji)
                                                else interactions.addReaction(chat.id, msg.id, reaction.emoji)
                                            }
                                            refreshMessageReactions(chat.id, msg.id)
                                        }
                                    }
                                },
                            )
                        }
                    }
                } else null,
                composerTopSlot = {
                    val activeBar = editTarget?.second ?: replyTarget?.second
                    MessageReplyEditBar(
                        preview = activeBar,
                        onCancel = {
                            replyTarget = null
                            editTarget = null
                        },
                    )
                },
                voiceRecorderSlot = if (voiceBinding != null) {
                    {
                        VoiceRecorderInlineDock(
                            state = voiceBinding.state,
                            actions = voiceBinding.actions,
                            enabled = !loading,
                        )
                    }
                } else null,
                composerVoiceActive = voiceBinding?.let { it.state.active || it.state.sending } == true,
                composerVoiceError = voiceBinding?.let { binding ->
                    binding.state.errorText?.takeIf { !binding.state.active && !binding.state.sending }
                },
                onClearComposerVoiceError = voiceBinding?.actions?.onClearError,
                draftOverride = draftOverride,
                onConsumeDraftOverride = { draftOverride = null },
                historyContextSlot = if (searchAnchorId != null) ({
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text("Найденное сообщение\nДля отправки вернитесь к последним", modifier = Modifier.weight(1f))
                        TextButton(onClick = { returnToLatest() }, modifier = Modifier.testTag("chatSearchLatest")) {
                            Text("К последним сообщениям")
                        }
                    }
                }) else null,
            )

            ChatVoiceScope(
                gateway,
                chat?.id,
                chatTitle = chat?.title.orEmpty(),
                onJumpToMessage = { messageId -> if (messageId > 0L) jumpToMessageId = messageId },
            ) {
                val activeVoiceBar = LocalChatMediaBarSlot.current
                CompositionLocalProvider(
                    LocalChatMediaLoader provides chatMedia,
                    LocalRawMediaLoader provides rawLoader,
                ) {
                    ChatWorkspace(
                        state = ChatWorkspaceState(
                            chats = displayChats,
                            selectedChatId = chat?.id,
                            selectedChat = chat?.let { UiChat(it.id, it.title, avatar = it.avatar?.workspaceRef()) },
                            messages = shownMessages.map { row ->
                                UiMessage(
                                    id = row.id,
                                    text = row.body,
                                    outgoing = row.outgoing,
                                    status = when (row.status) {
                                        TextStatus.Sent -> UiMessageStatus.Sent
                                        TextStatus.Pending -> UiMessageStatus.Pending
                                        TextStatus.Failed -> UiMessageStatus.Failed
                                    },
                                    media = row.media?.workspaceMedia(),
                                    timeLabel = chatTime(row.sentAtEpochSeconds),
                                    read = row.outgoing && row.status == TextStatus.Sent && row.id > 0 &&
                                        readThrough?.let { row.id <= it } == true,
                                    deleted = row.deleted,
                                    edited = row.edited,
                                    originalText = row.originalBody,
                                    reactions = reactionsByMessage[row.id].orEmpty(),
                                )
                            },
                            sendEnabled = !loading && searchAnchorId == null,
                            scrollToMessageId = jumpToMessageId,
                            historyScrollRevision = historyScrollRevision,
                            loading = if (foldersGateway != null) !activeLoadState.loadedOnce && activeFolderChats.isEmpty() else loading,
                            errorText = error.takeIf { it.isNotEmpty() },
                            canLoadOlder = canPage,
                            loadingOlder = paging,
                            paginationError = pageError,
                            canLoadMoreChats = foldersGateway != null && activeLoadState.hasMore &&
                                (activeLoadState.loadedOnce || activeLoadState.error),
                            loadingMoreChats = activeLoadState.loading,
                            chatsPaginationError = activeLoadState.error,
                        ),
                        actions = ChatWorkspaceActions(
                            openChat = { id ->
                                val target = rows.firstOrNull { it.id == id }
                                    ?: activeFolderChats.firstOrNull { it.id == id }?.let { ChatRow(it.id, it.title, it.avatar) }
                                if (target != null && target.id != selected?.id) {
                                    error = ""; messages = emptyList(); selected = target
                                }
                            },
                            closeChat = { error = ""; selected = null; messages = emptyList() },
                            sendMessage = { id, body ->
                                check(id == selected?.id)
                                val currentEdit = editTarget
                                val currentReply = replyTarget
                                when {
                                    interactions != null && currentEdit != null -> {
                                        interactions.editMessage(id, currentEdit.first, body)
                                        editTarget = null
                                    }
                                    interactions != null && currentReply != null -> {
                                        interactions.sendReply(id, currentReply.first, body)
                                        replyTarget = null
                                    }
                                    else -> gateway.send(id, body)
                                }
                                // Refresh keeps the pending row visible for gateways without
                                // changedTimelineRows (fixtures and generic Telegram implementations).
                                if (id == selected?.id) reload++
                            },
                            attachDocument = chooseAttachment,
                            loadMoreChats = {
                                if (foldersGateway != null) {
                                    scope.launch { foldersGateway.loadMoreActiveChats(50) }
                                }
                            },
                            searchInChat = if (chatSearchGateway != null && chat != null &&
                                voiceBinding?.state?.active != true && voiceBinding?.state?.sending != true) ({
                                chatSearchOpen = true
                            }) else null,
                            startVoiceMessage = voiceBinding?.let { binding -> { _: Long -> binding.start() } },
                            loadOlder = {
                                val before = timeline.olderAnchor()
                                if (!paging && chat != null && before != null) {
                                    paging = true; pageError = false
                                    val windowRevision = historyScrollRevision
                                    fun currentWindow() = selected?.id == chat.id && visibleTimeline === timeline &&
                                        historyScrollRevision == windowRevision
                                    scope.launch {
                                        try {
                                            val older = gateway.olderHistoryPage(chat.id, before)
                                            if (currentWindow()) {
                                                pageError = !timeline.prepend(before, older); messages = timeline.rows
                                                canPage = timeline.olderAnchor() != null
                                            }
                                        } catch (e: CancellationException) { throw e }
                                        catch (_: Exception) { if (currentWindow()) pageError = true }
                                        finally { if (currentWindow()) paging = false }
                                    }
                                }
                            },
                        ),
                        hooks = hooks.copy(chatTopPlayerSlot = activeVoiceBar),
                    )

                    if (chatSearchOpen && chat != null && chatSearchGateway != null) {
                        ChatSearchHost(chatSearchGateway, chat.id,
                            onOpenWindow = { window, ownerRevision ->
                                if (selected?.id != chat.id || window.chatId != chat.id ||
                                    !chatSearchGateway.chatSearchIdentityVerified.value ||
                                    chatSearchGateway.chatSearchOwnerRevision.value != ownerRevision ||
                                    !timeline.replaceWindow(window.page, window.targetId)) false
                                else {
                                    searchAnchorId = window.targetId
                                    anchorOwnerRevision = ownerRevision
                                    historyScrollRevision++
                                    jumpToMessageId = window.targetId
                                    messages = timeline.rows
                                    readThrough = timeline.outboxReadThrough
                                    paging = false
                                    pageError = false
                                    canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
                                    loading = false
                                    chatSearchOpen = false
                                    searchOpen = false
                                    true
                                }
                            },
                            onClose = { chatSearchOpen = false })
                    }

                    val msgToForward = forwardMessageId
                    if (interactions != null && chat != null && msgToForward != null) {
                        ForwardChatDialog(
                            targets = displayChats.map { UiForwardTarget(it.id, it.title, avatar = it.avatar) },
                            onForward = { targetChatId ->
                                forwardMessageId = null
                                scope.launch {
                                    runCatching { interactions.forwardMessage(chat.id, msgToForward, targetChatId) }
                                        .onFailure { error = "Не удалось переслать сообщение." }
                                }
                            },
                            onDismiss = { forwardMessageId = null },
                        )
                    }
                }
            }
        }
        return
    }

    run {
        val loginPalette = workspaceColors()
        val loginGeometry = workspaceGeometry()
        val loginShape = androidx.compose.foundation.shape.RoundedCornerShape(loginGeometry.cardRadius)
        val fieldShape = androidx.compose.foundation.shape.RoundedCornerShape(loginGeometry.searchRadius)
        val buttonShape = if (loginGeometry.roundButtons) androidx.compose.foundation.shape.CircleShape else loginShape
        Box(Modifier.fillMaxSize().background(loginPalette.feed)) {
            Column(
                Modifier
                    .align(androidx.compose.ui.Alignment.Center)
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .then(if (qrVisible) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                    .padding(16.dp)
                    .then(
                        if (loginGeometry.panelGap > 0.dp) androidx.compose.ui.Modifier.workspaceSurface(loginShape, loginPalette.panel, elevated = loginGeometry.glass)
                        else androidx.compose.ui.Modifier.background(loginPalette.panel),
                    )
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("BeyGram KMP", color = loginPalette.text, style = MaterialTheme.typography.h5)
                if (nativeVersion.isNotEmpty()) Text("TDLib " + nativeVersion)
                // The unauthenticated screen does not render the chat workspace rail.
                // Keep device-local appearance accessible before login, too.
                TextButton(onClick = onOpenAppearance, modifier = Modifier.testTag("appearanceNavButton")) {
                    Text("Оформление", color = loginPalette.accent)
                }
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colors.error)
                key(login) {
                    var field by remember { mutableStateOf("") }
                    var hash by remember { mutableStateOf("") }
                    val label = when (login) {
                        LoginStep.AppKeys -> "Telegram API ID"
                        LoginStep.Phone -> "Номер телефона с кодом страны"
                        LoginStep.Qr -> "Вход по QR-коду"
                        LoginStep.Code -> "Код входа"
                        LoginStep.Password -> "Пароль двухэтапной аутентификации"
                        LoginStep.Loading -> "Запуск TDLib"
                        LoginStep.Closed -> "Сессия закрыта"
                        else -> "Этот шаг входа пока не поддерживается"
                    }
                    val preparing = login == LoginStep.AppKeys && appIdentity != null &&
                        (!triedIdentity || applyingIdentity)
                    if (qrVisible) {
                        QrLoginPanel(qrState, busy, onRetry = { operation { gateway.requestQrLogin() } },
                            onCancel = { operation { gateway.cancelQrLogin() } })
                    } else if (preparing) Text("Подготовка входа в Telegram")
                    else if (login in setOf(LoginStep.AppKeys, LoginStep.Phone, LoginStep.Code, LoginStep.Password)) {
                        OutlinedTextField(field, { field = it }, label = { Text(label) }, singleLine = true,
                            shape = fieldShape,
                            modifier = Modifier.testTag("loginField"),
                            visualTransformation = if (login == LoginStep.Code || login == LoginStep.Password) PasswordVisualTransformation() else VisualTransformation.None)
                        if (login == LoginStep.AppKeys) OutlinedTextField(hash, { hash = it },
                            label = { Text("Хэш API Telegram") }, modifier = Modifier.testTag("loginHashField"),
                            shape = fieldShape,
                            visualTransformation = PasswordVisualTransformation(), singleLine = true)
                        Button(enabled = !busy && field.isNotBlank() &&
                            (login != LoginStep.AppKeys || ((field.toIntOrNull() ?: 0) > 0 && hash.isNotBlank())),
                            shape = buttonShape,
                            modifier = Modifier.testTag("loginSubmit"),
                            onClick = { operation { if (login == LoginStep.AppKeys) gateway.configure(field.toInt(), hash)
                                else gateway.authenticate(login, field) } }) { Text("Продолжить") }
                        if (login == LoginStep.Phone && gateway.qrLogin != null && supportsLoginQrRendering) {
                            TextButton(enabled = !busy, modifier = Modifier.testTag("loginQrStart"),
                                onClick = { operation { gateway.requestQrLogin() } }) {
                                Text("Войти по QR-коду")
                            }
                        }
                    } else Text(label)
                }
                val proxyGateway = tdGateway
                if (proxyGateway != null && login != LoginStep.Ready) {
                    Spacer(Modifier.height(12.dp))
                    ProxyAuthControl(proxyGateway)
                }
            }
        }
    }
}

private fun chatTime(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val localTime = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(TimeZone.currentSystemDefault())
    return localTime.hour.toString().padStart(2, '0') + ":" + localTime.minute.toString().padStart(2, '0')
}
