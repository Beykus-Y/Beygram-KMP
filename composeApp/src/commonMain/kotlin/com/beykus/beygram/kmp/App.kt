package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.drafts.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.folders.ChatArchiveGateway
import com.beykus.beygram.kmp.calls.CallHistoryGateway
import com.beykus.beygram.kmp.calls.CallHistoryHost
import com.beykus.beygram.kmp.contacts.ContactDirectoryGateway
import com.beykus.beygram.kmp.contacts.ContactsHost
import com.beykus.beygram.kmp.folders.ChatFoldersGateway
import com.beykus.beygram.kmp.folders.isArchived
import com.beykus.beygram.kmp.folders.FoldersWorkspaceRail
import com.beykus.beygram.kmp.folders.FoldersWorkspaceStrip
import com.beykus.beygram.kmp.folders.toUiChat
import com.beykus.beygram.kmp.notifications.ChatMuteGateway
import com.beykus.beygram.kmp.notifications.ChatMuteView
import com.beykus.beygram.kmp.notifications.NotificationPresentation
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.NotificationsController
import com.beykus.beygram.kmp.notifications.NotificationsWorkspaceHost
import com.beykus.beygram.kmp.pinned.PinnedMessagesGateway
import com.beykus.beygram.kmp.pinned.PinnedMessagesHost
import com.beykus.beygram.kmp.replies.TimelineReplyGateway
import com.beykus.beygram.kmp.replies.rememberTimelineReplySlot
import com.beykus.beygram.kmp.proxy.ProxyAuthControl
import com.beykus.beygram.kmp.profiles.SelfProfileEditIdentity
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
import kotlinx.coroutines.flow.StateFlow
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
    persistedNotificationPreferences: StateFlow<NotificationPreferences>? = null,
    onPersistNotificationPreferences: ((NotificationPreferences) -> Unit)? = null,
    // Optional in-process observer for synthetic integration tests. No logging or UI disclosure.
    onGlobalNavigationFailure: ((String, Throwable) -> Unit)? = null,
    // Set by the native desktop window, independently of its logical dimensions.
    desktopWorkspace: Boolean = false,
) {
    val login by gateway.login.collectAsState(LoginStep.Loading)
    val authEpochState = gateway.authEpoch?.collectAsState() ?: remember { mutableStateOf(0L) }
    val authEpoch = authEpochState.value
    var settingsOpen by remember(gateway, authEpoch) { mutableStateOf(false) }
    var localNotificationPreferences by remember(gateway, authEpoch) { mutableStateOf(NotificationPreferences()) }
    val storedNotificationPreferences = persistedNotificationPreferences?.collectAsState()?.value
    val notificationPreferences = storedNotificationPreferences ?: localNotificationPreferences
    val profileGateway = gateway as? TdGateway
    val profileOwner = profileGateway?.verifiedDocumentOwner?.collectAsState()?.value
    val profileProbe = profileGateway?.replyProbe?.collectAsState()?.value
    val ownIdentity = if (login==LoginStep.Ready && profileOwner!=null && profileOwner>0L && profileProbe!=null)
        SelfProfileEditIdentity(profileOwner,authEpoch,profileProbe) else null
    fun ownIdentityCurrent(expected: SelfProfileEditIdentity): Boolean {
        val source = profileGateway ?: return false
        return source.verifiedDocumentOwner.value==expected.owner && source.replyProbe.value==expected.probe &&
            source.authEpoch.value==expected.epoch
    }
    var ownProfileOpen by remember(gateway,authEpoch,ownIdentity) { mutableStateOf(false) }
    var ownProfileRefresh by remember(gateway,authEpoch,ownIdentity) { mutableIntStateOf(0) }
    val ownProfileAction: (() -> Unit)? = ownIdentity?.let { expected ->
        { if (ownIdentityCurrent(expected)) ownProfileOpen=true }
    }
    var selfProfile by remember(gateway,authEpoch,ownIdentity) { mutableStateOf<SelfProfile?>(null) }
    val drawerNavigation = remember(gateway, authEpoch) { DesktopDrawerNavigation() }
    var playerPanelOpenSignal by remember(gateway, authEpoch) { mutableIntStateOf(0) }
    var playerPanelCloseSignal by remember(gateway, authEpoch) { mutableIntStateOf(0) }

    LaunchedEffect(gateway,authEpoch,login,ownIdentity,ownProfileRefresh) {
        val loaded = if (login==LoginStep.Ready && (profileGateway==null || ownIdentity!=null)) {
            try { gateway.selfProfile() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        } else null
        // Do not publish a former account's drawer/avatar after a Ready hold.
        if (profileGateway==null || ownIdentity==null || ownIdentityCurrent(ownIdentity)) selfProfile=loaded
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
                val avatarSlot: (@Composable () -> Unit)? = if (ownProfileAction==null) null else {
                    {
                        Box(Modifier.size(48.dp).clip(CircleShape)
                            .clickable(role=Role.Button,onClick=ownProfileAction)
                            .semantics { contentDescription="Мой профиль" }
                            .testTag("compactOwnProfile"),contentAlignment=Alignment.Center) {
                            val summary=selfProfile
                            // The new always-mounted entry must not enqueue a
                            // self-photo transfer on read-only call/reply screens.
                            // Use the verified account's initials until an explicit
                            // cache-only avatar capability exists. Existing drawer
                            // behavior and media grants are unchanged.
                            if (summary!=null) WorkspaceAvatar(summary.name,null,32.dp)
                            else DesktopGlyphIcon(DesktopGlyph.Users,workspaceColors().muted,Modifier.size(24.dp))
                        }
                    }
                }
                CompositionLocalProvider(
                    LocalOpenOwnProfile provides ownProfileAction,
                    LocalCompactOwnProfileSlot provides avatarSlot,
                ) {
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
                    onOpenCalls = if (gateway is CallHistoryGateway && login == LoginStep.Ready)
                        ({ drawerNavigation.requestCalls() }) else null,
                    onPlayerPanelOpened = { playerPanelOpenSignal++ },
                    playerPanelCloseSignal = playerPanelCloseSignal,
                    desktopWorkspace = desktopWorkspace,
                    onOpenDesktopChats = { drawerNavigation.requestChats() },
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
                        onGlobalNavigationFailure = onGlobalNavigationFailure,
                    )
                }
                }
                if (ownProfileOpen && ownIdentity!=null && profileGateway!=null) {
                    OwnProfileDialog(gateway=profileGateway,identity=ownIdentity,
                        onProfileRefresh={ if (ownIdentityCurrent(ownIdentity)) ownProfileRefresh++ },
                        onDismiss={ ownProfileOpen=false })
                }
                if (settingsOpen && login == LoginStep.Ready) {
                    WorkspaceSettingsDialog(
                        gateway = gateway,
                        notificationPreferences = notificationPreferences,
                        onNotificationPreferencesChange = { value ->
                            if (persistedNotificationPreferences != null) onPersistNotificationPreferences?.invoke(value)
                            else localNotificationPreferences = value
                        },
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
    onGlobalNavigationFailure: ((String, Throwable) -> Unit)? = null,
) {
    var nativeVersion by remember { mutableStateOf("") }
    val qrState by (gateway.qrLogin?.collectAsState() ?: remember { mutableStateOf<QrLoginState>(QrLoginState.None) })
    val qrVisible = login == LoginStep.Qr || qrState != QrLoginState.None
    var selected by remember { mutableStateOf<ChatRow?>(null) }
    val pinnedGateway = remember(gateway) { gateway as? PinnedMessagesGateway }
    val pinnedOwner = pinnedGateway?.pinnedOwner?.collectAsState()?.value
    val pinnedProbe = pinnedGateway?.pinnedOwnerRevision?.collectAsState()?.value ?: -1L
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
    val historyRoute = remember(selected?.id) { HistoricalChatRoute() }
    var historyScrollRevision by remember(selected?.id) { mutableLongStateOf(0L) }
    var pinRequest by remember(gateway, selected?.id, pinnedOwner, pinnedProbe, historyScrollRevision) { mutableStateOf<Long?>(null) }

    val foldersGateway = remember(gateway) { gateway as? ChatFoldersGateway }
    val activeChatListState = foldersGateway?.activeChatList?.collectAsState()
    val activeFolderChatsState = foldersGateway?.activeChats?.collectAsState()
    val previewFlow = (gateway as? PreviewConcealmentSource)?.previewConcealment
    val previewConcealment = previewFlow?.collectAsState()?.value ?: emptyPreviewConcealment
    val chatFoldersState = foldersGateway?.chatFolders?.collectAsState()
    val mainLoadStateState = foldersGateway?.mainLoadState?.collectAsState()
    val folderLoadStatesState = foldersGateway?.folderLoadStates?.collectAsState()
    val archiveGateway = remember(gateway) { gateway as? ChatArchiveGateway }
    val chatListPinGateway = remember(gateway) { gateway as? com.beykus.beygram.kmp.folders.ChatListPinGateway }
    val nativeChatPinPending = chatListPinGateway?.chatListPinPending?.collectAsState()?.value.orEmpty()
    val chatListUnreadGateway = remember(gateway) { gateway as? com.beykus.beygram.kmp.folders.ChatListUnreadGateway }
    val nativeChatUnreadPending = chatListUnreadGateway?.chatListUnreadPending?.collectAsState()?.value.orEmpty()
    val chatMuteGateway = remember(gateway) { gateway as? ChatMuteGateway }
    val chatMuteSnapshot = chatMuteGateway?.chatMuteSnapshot?.collectAsState()?.value
    val actualMuteOwner = (gateway as? NotificationsController)?.notificationOwner?.collectAsState()?.value
    val chatMuteOwner = chatMuteSnapshot?.owner?.takeIf { it == actualMuteOwner }
    val nativeChatMutes: Map<Long, ChatMuteView> = if (chatMuteOwner != null) chatMuteSnapshot?.chats.orEmpty() else emptyMap()
    val nativeMutePending: Set<Long> = if (chatMuteOwner != null) chatMuteSnapshot?.pending.orEmpty() else emptySet()
    val archivedChatsState = archiveGateway?.archivedChats?.collectAsState()
    val archiveLoadStateState = archiveGateway?.archiveLoadState?.collectAsState()
    val nativeArchivePending = archiveGateway?.archivePendingMoves?.collectAsState()?.value.orEmpty()
    val archiveReconciliationError = archiveGateway?.archiveReconciliationError?.collectAsState()?.value == true
    val archiveVerified = archiveGateway?.archiveIdentityVerified?.collectAsState()?.value == true
    val archiveRevision = archiveGateway?.archiveOwnerRevision?.collectAsState()?.value ?: -1L
    var archiveOpen by remember(gateway) { mutableStateOf(false) }
    var archivePending by remember(gateway, archiveRevision) { mutableStateOf<Set<Long>>(emptySet()) }
    var chatPinPending by remember(gateway, archiveRevision) { mutableStateOf<Set<Long>>(emptySet()) }
    var chatUnreadPending by remember(gateway, archiveRevision) { mutableStateOf<Set<Long>>(emptySet()) }

    LaunchedEffect(foldersGateway, login) {
        if (foldersGateway != null && login == LoginStep.Ready) {
            runCatching { foldersGateway.selectChatList(foldersGateway.activeChatList.value) }
        }
    }

    var searchOpen by remember(gateway) { mutableStateOf(false) }
    // Search result rows belong to a single native probe, not just a query.
    val searchSession = remember(gateway, searchOwnerRevision) { GlobalSearchSessionState() }
    val currentGlobalSearch by rememberUpdatedState(searchSession)
    val searchViewToken = remember(searchOpen, searchSession) { Any() }
    val liveSearchViewToken by rememberUpdatedState(searchViewToken)
    var globalOpening by remember(gateway) { mutableStateOf<Any?>(null) }
    var globalJump by remember(gateway) { mutableStateOf<GlobalHistoricalJump?>(null) }
    var globalReturn by remember(gateway) { mutableStateOf<GlobalHistoricalJump?>(null) }
    fun cancelGlobalJump(jump: GlobalHistoricalJump) {
        if (globalJump !== jump) return
        jump.nativeSession.closeGlobalContext()
        globalJump = null
        if (selected?.id == jump.target.id) {
            if (!jump.ownerCurrent()) { selected = null; messages = emptyList(); searchOpen = false }
            else if (!jump.sameChat) { archiveOpen = jump.previousArchive; selected = jump.previous; messages = emptyList() }
        }
    }
    LaunchedEffect(searchSession, searchIdentityVerified, searchOpen, searchSession.messageRequestVersion, previewConcealment.version) {
        // Retire retained callbacks on close or a same-owner Ready hold.
        globalOpening = null
        globalJump?.let { if (!it.sourceCurrent()) cancelGlobalJump(it) }
        if (!searchIdentityVerified) searchOpen = false
    }
    LaunchedEffect(selected?.id, searchSession) {
        globalReturn?.let { if (selected?.id != it.target.id || !it.ownerCurrent()) {
            it.nativeSession.closeGlobalContext(); globalReturn = null
        } }
    }
    var profileChatId by remember(gateway) { mutableStateOf<Long?>(null) }
    var profileRouteToken by remember(gateway) { mutableStateOf(Any()) }
    var profileRouteOwnerRevision by remember(gateway) { mutableLongStateOf(-1L) }
    var profileRouteAuthEpoch by remember(gateway) { mutableStateOf<Long?>(null) }
    // Retained picker/editor callbacks must observe the current compact cover,
    // including after safe-drawing inset or window-size changes.
    val compactLayout by rememberUpdatedState(LocalDesktopChrome.current.compactLayout)
    val desktopPrimaryCovered by rememberUpdatedState(LocalDesktopChrome.current.desktopMusicPane != null)
    val desktopWorkspace by rememberUpdatedState(LocalDesktopChrome.current.desktopWorkspace)
    val desktopProfileInMain by rememberUpdatedState(LocalDesktopChrome.current.desktopWorkspace && !LocalDesktopChrome.current.desktopInspectorFits)
    val workspaceFocus = androidx.compose.ui.platform.LocalFocusManager.current
    val workspaceKeyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var contactsOpen by remember(gateway) { mutableStateOf(false) }
    var callsOpen by remember(gateway) { mutableStateOf(false) }

    LaunchedEffect(archiveGateway, archiveOpen, archiveVerified, archiveRevision) {
        if (archiveGateway != null && archiveOpen && archiveVerified &&
            !archiveGateway.archiveLoadState.value.loadedOnce) {
            archiveGateway.openArchiveSession(archiveRevision)?.loadMore()
        }
        if (archiveOpen && !archiveVerified) {
            selected = null
            messages = emptyList()
            profileChatId = null
            searchOpen = false
            contactsOpen = false
            callsOpen = false
        }
    }

    LaunchedEffect(playerPanelOpenSignal) {
        if (playerPanelOpenSignal > 0) profileChatId = null
    }

    var replyTarget by remember(selected?.id) { mutableStateOf<Triple<Long, UiReplyPreview, Long>?>(null) }
    var editTarget by remember(selected?.id) { mutableStateOf<WorkspaceEditSession?>(null) }
    fun editStillVisible(active: WorkspaceEditSession): Boolean = selected?.id?.let { chatId ->
        !(previewFlow?.value ?: emptyPreviewConcealment).masks(chatId, active.messageId, active.previewVersion)
    } == true
    // The preview receipt arrives before the potentially suspending timeline
    // handler. Never render its old auto-filled editor in that interval.
    val visibleEdit = editTarget?.takeUnless { active -> selected?.id?.let {
        previewConcealment.masks(it, active.messageId, active.previewVersion)
    } == true }
    LaunchedEffect(editTarget, selected?.id, previewConcealment) {
        val active = editTarget ?: return@LaunchedEffect
        if (!editStillVisible(active) && editTarget === active) {
            editTarget = null
            error = "Состояние сообщения изменилось. Редактирование отменено."
        }
    }
    var forwardMessageId by remember(selected?.id) { mutableStateOf<Long?>(null) }
    var jumpToMessageId by remember(selected?.id) { mutableStateOf<Long?>(null) }
    val draftGateway = remember(gateway) { gateway as? ChatDraftGateway }
    val draftReady = draftGateway?.draftIdentityVerified?.collectAsState()?.value == true
    val draftProbe = draftGateway?.draftOwnerRevision?.collectAsState()?.value ?: -1L
    var draftSession by remember(gateway, selected?.id, draftProbe) { mutableStateOf<TextDraftSession?>(null) }
    var draftResumePending by remember(gateway, selected?.id, draftProbe) { mutableStateOf(false) }
    fun compactProfileVisible() = (compactLayout || desktopProfileInMain) && profileChatId != null
    fun desktopAuxiliaryCoversThread() = desktopWorkspace && compactLayout && (contactsOpen || callsOpen)
    fun liveComposerAction() = globalJump == null && historyRoute.anchorId == null && !historyRoute.holdLatestForIdentity &&
        !historyRoute.preparing && !draftResumePending && !compactProfileVisible() && !desktopPrimaryCovered && !desktopAuxiliaryCoversThread()
    val draftView = draftSession?.state?.collectAsState()?.value
    LaunchedEffect(draftGateway, login, selected?.id, draftReady, draftProbe) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready || !draftReady) return@LaunchedEffect
        snapshotFlow { liveComposerAction() }.first { it }
        val activeDraftGateway = draftGateway ?: return@LaunchedEffect
        if (selected?.id != chatId || !activeDraftGateway.draftIdentityVerified.value) return@LaunchedEffect
        val session = activeDraftGateway.openTextDraft(chatId, draftProbe) ?: return@LaunchedEffect
        draftSession = session
        try { awaitCancellation() } finally {
            session.close()
            if (draftSession === session) draftSession = null
        }
    }
    LaunchedEffect(draftReady) {
        if (draftGateway != null && !draftReady) {
            editTarget = null
            replyTarget = null
        }
    }
    var reactionSnapshots by remember(selected?.id, pinnedOwner, pinnedProbe) {
        mutableStateOf<Map<Long, Pair<TdGateway.ReactionProjectionStamp?,
            List<com.beykus.beygram.kmp.interactions.MessageReactionSummary>>>>(emptyMap())
    }
    var richMediaById by remember(selected?.id) { mutableStateOf<Map<Long, RichMediaMessage>>(emptyMap()) }

    fun returnToLatest(resumeDraft: Boolean = true) {
        globalReturn?.search?.invalidateMessageRows()
        val transition = ++historyRoute.transition
        val resume = draftSession?.takeIf { resumeDraft && it.isCurrent() }
        draftResumePending = resume != null
        historyRoute.preparing = false
        historyRoute.anchorId = null
        val retiredSession = historyRoute.session
        historyRoute.session = null
        retiredSession?.closeGlobalContext()
        historyRoute.ownerRevision = -1L
        historyScrollRevision++
        jumpToMessageId = null
        timeline.resetWindow()
        messages = emptyList()
        paging = false
        canPage = false
        pageError = false
        loading = true
        if (resume != null) scope.launch {
            try { resume.setHistoricalHold(false) }
            finally { if (draftSession === resume && historyRoute.transition == transition) draftResumePending = false }
        }
    }

    val mountedGlobalSession = historyRoute.session?.takeIf { globalReturn?.nativeSession === it }
    val globalPrivacyRevoked = mountedGlobalSession?.privacyRevoked?.collectAsState()?.value == true
    DisposableEffect(mountedGlobalSession) {
        onDispose { mountedGlobalSession?.closeGlobalContext() }
    }
    LaunchedEffect(mountedGlobalSession, globalPrivacyRevoked) {
        if (globalPrivacyRevoked && mountedGlobalSession != null && historyRoute.session === mountedGlobalSession &&
            historyRoute.anchorId != null) {
            // Preserve the anchored route and its draft hold. Do not silently
            // fetch latest or restore previously cached text after revocation.
            historyScrollRevision++
            jumpToMessageId = null
            timeline.resetWindow()
            messages = emptyList()
            paging = false; canPage = false; pageError = false; loading = false
            globalReturn?.search?.invalidateMessageRows()
        }
    }

    LaunchedEffect(chatSearchGateway, searchIdentityVerified, searchOwnerRevision, selected?.id) {
        if (historyRoute.anchorId != null && historyRoute.invalidOwner(searchIdentityVerified, searchOwnerRevision) &&
            !(mountedGlobalSession?.privacyRevoked?.value == true && searchIdentityVerified && historyRoute.ownerRevision == searchOwnerRevision)) {
            historyRoute.holdLatestForIdentity = !searchIdentityVerified
            returnToLatest(resumeDraft = false)
        }
        if (searchIdentityVerified) historyRoute.holdLatestForIdentity = false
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
    val latestIdentityLogin by rememberUpdatedState(login)
    fun needsAppIdentity(): Boolean =
        ((gateway.login as? StateFlow<LoginStep>)?.value ?: latestIdentityLogin) in
            setOf(LoginStep.AppKeys, LoginStep.Loading)

    // TDLib can publish Phone before configure() has completed its remaining
    // setup and retained the app identity for QR reopening. Its login update
    // must not cancel this same configuration operation.
    LaunchedEffect(gateway, appIdentity) {
        if (appIdentity == null || triedIdentity) return@LaunchedEffect
        gateway.login.first { it == LoginStep.AppKeys }
        if (triedIdentity) return@LaunchedEffect
        applyingIdentity = true
        triedIdentity = true
        try {
            withTimeout(8_000L) {
                gateway.configure(appIdentity.id, appIdentity.hash)
                gateway.login.first { it != LoginStep.AppKeys && it != LoginStep.Loading }
            }
        } catch (_: TimeoutCancellationException) {
            if (needsAppIdentity())
                error = "Не удалось использовать встроенные ключи Telegram. Введите свои ниже."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (needsAppIdentity())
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
                canPage = gateway.supportsOlderHistory && historyRoute.canPage() && timeline.olderAnchor() != null
            }
        }
    }

    LaunchedEffect(gateway, login, selected?.id) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready) return@LaunchedEffect
        gateway.changedTimelineRows.collect { (id, message, contentRevision, concealPrevious) ->
            if (id == chatId && visibleTimeline === timeline) {
                if (concealPrevious) {
                    // An open reply preview may remain, but its old raw text
                    // may not. A concealed edit retires only that edit's private
                    // auto-fill/text, never the chat's unrelated ordinary draft.
                    if (replyTarget?.first == message) replyTarget = replyTarget?.let {
                        it.copy(second = it.second.copy(text = CONCEALED_MESSAGE_TEXT))
                    }
                    if (editTarget?.messageId == message) {
                        editTarget = null
                        error = "Редактирование отменено: текст теперь скрыт."
                    }
                }
                val revision = timeline.beginEdit(message, contentRevision, concealPrevious)
                if (revision != null) {
                    messages = timeline.rows
                    launch {
                        val windowRevision = historyScrollRevision
                        val historical = historyRoute.session
                        val updated = try { if (historyRoute.anchorId != null) historical?.refreshRow(message) else gateway.timelineRow(id, message) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        if (visibleTimeline === timeline && historyScrollRevision == windowRevision && historyRoute.session === historical && (historical == null || historical.isCurrent())) {
                            timeline.completeEdit(message, revision, updated)
                            messages = timeline.rows
                            canPage = gateway.supportsOlderHistory && historyRoute.canPage() && timeline.olderAnchor() != null
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(gateway, login, selected, reload) {
        if (login != LoginStep.Ready) {
            messages = emptyList(); rows = emptyList(); selected = null
            searchOpen = false; profileChatId = null; contactsOpen = false; callsOpen = false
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
                    snapshotFlow { globalJump == null && historyRoute.anchorId == null && !historyRoute.holdLatestForIdentity }.collectLatest { live ->
                        if (!live) {
                            if (historyRoute.anchorId != null) loading = false
                        } else {
                            val windowRevision = historyScrollRevision
                            gateway.observeHistory(current.id).collect {
                                if (selected?.id == current.id && globalJump == null && historyRoute.anchorId == null &&
                                    !historyRoute.holdLatestForIdentity && historyScrollRevision == windowRevision) {
                                    timeline.refresh(it); messages = timeline.rows; readThrough = timeline.outboxReadThrough
                                    canPage = gateway.supportsOlderHistory && historyRoute.canPage() && timeline.olderAnchor() != null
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

    LaunchedEffect(tdGateway, selected?.id, messages, globalJump, historyRoute.anchorId) {
        if (tdGateway == null || login != LoginStep.Ready || selected == null || globalJump != null ||
            (globalReturn?.nativeSession === historyRoute.session && historyRoute.anchorId != null)) return@LaunchedEffect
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

    LaunchedEffect(richGateway, selected?.id, messages, historyRoute.anchorId, globalJump) {
        // This legacy rich-media request fetches the latest page by chat.
        // Do not fetch or overlay that unrelated page on a historical window.
        if (historyRoute.anchorId != null || globalJump != null) { richMediaById = emptyMap(); return@LaunchedEffect }
        val chatId = selected?.id ?: return@LaunchedEffect
        if (richGateway == null || login != LoginStep.Ready) return@LaunchedEffect
        val loaded = runCatching { richGateway.richMediaHistory(chatId, maxOf(50, messages.size)) }.getOrNull()
        if (loaded != null && selected?.id == chatId && globalJump == null && historyRoute.anchorId == null) {
            richMediaById = loaded.associateBy { it.id }
        }
    }

    fun projectReactionSummary(chatId: Long, messageId: Long, before: TdGateway.ReactionProjectionStamp?,
        list: List<com.beykus.beygram.kmp.interactions.MessageReactionSummary>): List<UiReaction> {
        val after = tdGateway?.reactionProjectionStamp(chatId, messageId, pinnedOwner, pinnedProbe)
        return list.map {
            val row = UiReaction(it.emoji, it.count, it.chosen, it.customEmojiId, it.isPaid, it.canListParticipants)
            val filter = row.participantFilter()
            row.copy(canListParticipants = filter != null && before != null && before == after &&
                (after?.filters?.contains(filter) != false))
        }
    }

    LaunchedEffect(interactions, selected?.id, messages, globalJump, historyRoute.anchorId, pinnedOwner, pinnedProbe) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (interactions == null || login != LoginStep.Ready || globalJump != null ||
            (globalReturn?.nativeSession === historyRoute.session && historyRoute.anchorId != null)) {
            reactionSnapshots = emptyMap()
            return@LaunchedEffect
        }
        val recentIds = messages.takeLast(30).map { it.id }.filter { it > 0L }
        val loaded = buildMap<Long, Pair<TdGateway.ReactionProjectionStamp?,
            List<com.beykus.beygram.kmp.interactions.MessageReactionSummary>>> {
            for (msgId in recentIds) {
                val before = tdGateway?.reactionProjectionStamp(chatId, msgId, pinnedOwner, pinnedProbe)
                val list = try { interactions.reactions(chatId, msgId) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { continue }
                if (list.isNotEmpty()) put(msgId, before to list)
            }
        }
        if (selected?.id == chatId && tdGateway?.reactionParticipantsOwner?.value == pinnedOwner &&
            tdGateway?.reactionParticipantsProbe?.value == pinnedProbe) {
            reactionSnapshots = loaded
        }
    }

    val reactionRevision = tdGateway?.reactionPresentationRevision?.collectAsState()?.value
    val reactionContextSuppressed = globalJump != null ||
        (globalReturn?.nativeSession === historyRoute.session && historyRoute.anchorId != null)
    val reactionsByMessage = remember<Map<Long, List<UiReaction>>>(reactionSnapshots, reactionRevision, pinnedOwner, pinnedProbe, selected?.id, reactionContextSuppressed) {
        selected?.id?.takeUnless { reactionContextSuppressed }?.let { chatId ->
            reactionSnapshots.mapValues { (id, value) -> projectReactionSummary(chatId, id, value.first, value.second) }
        }.orEmpty()
    }

    if (login == LoginStep.Ready) {
        val chat = selected?.takeUnless { archiveOpen && !archiveVerified }
        val composerWindowRevision = historyScrollRevision
        fun currentComposerWindow() = chat != null && selected?.id == chat.id && visibleTimeline === timeline && liveComposerAction() && historyScrollRevision == composerWindowRevision
        val globalContextOnly = globalJump != null ||
            (historyRoute.anchorId != null && globalReturn?.nativeSession === historyRoute.session)
        val shownMessages = if (globalJump != null || globalPrivacyRevoked || historyRoute.anchorId != null &&
            historyRoute.invalidOwner(searchIdentityVerified, searchOwnerRevision)) emptyList() else
            chat?.id?.let { id -> messages.map { it.maskedByPreview(id, previewConcealment) } }.orEmpty()
        val activeChatList = activeChatListState?.value ?: com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main
        // A new native list or authorization probe gets a fresh automatic paging guard.
        // Do not share that guard with Archive or across independently mounted gateways.
        val pagingArchive = archiveOpen
        val chatListScopeKey = remember(foldersGateway, activeChatList, pagingArchive, searchOwnerRevision, archiveRevision) { Any() }
        val chatListPagingKey = chatListScopeKey.takeIf { foldersGateway != null && !pagingArchive }
        val currentListScope by rememberUpdatedState(chatListScopeKey)
        val pinViewMounted = remember(chatListScopeKey) { mutableStateOf(true) }
        DisposableEffect(pinViewMounted) { onDispose { pinViewMounted.value = false } }
        val activeFolderChats = if (archiveOpen) {
            if (archiveVerified) archivedChatsState?.value.orEmpty() else emptyList()
        } else activeFolderChatsState?.value.orEmpty()
        val listMuteIds = remember(activeFolderChats) { activeFolderChats.map { it.id } }
        LaunchedEffect(chatMuteGateway, chatMuteOwner, listMuteIds, chatListScopeKey) {
            if (chatMuteGateway != null && chatMuteOwner != null && listMuteIds.isNotEmpty()) {
                chatMuteGateway.refreshMissingChatMutes(chatMuteOwner, listMuteIds) {
                    pinViewMounted.value && currentListScope === chatListScopeKey &&
                        (gateway as? NotificationsController)?.notificationOwnerCurrent(chatMuteOwner) == true
                }
            }
        }
        val folderLoadStates = folderLoadStatesState?.value.orEmpty()
        val mainLoadState = mainLoadStateState?.value ?: com.beykus.beygram.kmp.folders.ChatFolderLoadState(hasMore = false)
        val activeLoadState = if (archiveOpen) {
            if (archiveVerified) archiveLoadStateState?.value ?: com.beykus.beygram.kmp.folders.ChatFolderLoadState()
            else com.beykus.beygram.kmp.folders.ChatFolderLoadState(loading = true, hasMore = false)
        } else when (activeChatList) {
            com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main -> mainLoadState
            is com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder ->
                folderLoadStates[activeChatList.folderId] ?: com.beykus.beygram.kmp.folders.ChatFolderLoadState()
        }
        val displayChats = remember(rows, activeFolderChats, foldersGateway, previewConcealment, nativeChatMutes) {
            if (foldersGateway != null) {
                activeFolderChats.map { it.toUiChat(previewConcealment).copy(nativeMuted = nativeChatMutes[it.id]?.muted) }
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

        LaunchedEffect(drawerNavigation?.contactsRequests) {
            if ((drawerNavigation?.contactsRequests ?: 0) > 0) {
                searchOpen = false
                callsOpen = false
                contactsOpen = true
                if (desktopWorkspace) profileChatId = null
            }
        }
        LaunchedEffect(drawerNavigation?.callsRequests) {
            if ((drawerNavigation?.callsRequests ?: 0) > 0 && gateway is CallHistoryGateway) {
                searchOpen = false
                contactsOpen = false
                callsOpen = true
                if (desktopWorkspace) profileChatId = null
            }
        }
        LaunchedEffect(drawerNavigation?.chatsRequests) {
            if (desktopWorkspace && (drawerNavigation?.chatsRequests ?: 0) > 0) {
                contactsOpen = false
                callsOpen = false
            }
        }

        Column(Modifier.fillMaxSize()) {
            if (error.isNotEmpty()) TextButton(onClick = { error = ""; reload++ }) { Text("Обновить") }
            if (searchOpen && error.isNotEmpty()) Text(error, Modifier.testTag("globalMessageNavigationError"))
            if (globalOpening != null || globalJump != null) LinearProgressIndicator(Modifier.fillMaxWidth().testTag("globalMessageOpening"))

            val openProfileId = profileChatId?.takeUnless { archiveOpen && !archiveVerified }
            val desktopChrome = LocalDesktopChrome.current
            val openProfileToken = profileRouteToken
            fun archiveOwnerCurrent(): Boolean =
                archiveGateway != null && archiveGateway.archiveIdentityVerified.value &&
                    archiveGateway.archiveOwnerRevision.value == archiveRevision
            // Main/custom already use TDLib's media identity/probe fence. Do
            // not require the stricter Archive-only positive-owner capability.
            fun folderPagingOwnerCurrent(): Boolean = chatSearchGateway == null ||
                (chatSearchGateway.chatSearchIdentityVerified.value &&
                    chatSearchGateway.chatSearchOwnerRevision.value == searchOwnerRevision)

            val attachment = if (chat != null && documentChooser != null) {
                val attachmentEpoch = gateway.authEpoch?.collectAsState()?.value
                val attachmentNotifications = gateway as? NotificationsController
                val attachmentOwner = attachmentNotifications?.notificationOwner?.collectAsState()?.value
                val currentLogin by rememberUpdatedState(login)
                val attachmentCurrent: () -> Boolean = {
                    selected?.id == chat.id && gateway.authEpoch?.value == attachmentEpoch &&
                        (attachmentNotifications?.let { it.notificationOwner == null || attachmentOwner != null && it.notificationOwnerCurrent(attachmentOwner) } != false) &&
                        ((gateway.login as? kotlinx.coroutines.flow.StateFlow<LoginStep>)?.value ?: currentLogin) == LoginStep.Ready &&
                        (gateway as? NotificationsController)?.notificationIdentityVerified?.value != false
                }
                // Owner authority and temporary historical navigation are different:
                // a late selection from the same owner remains a reviewable draft.
                val attachmentCanAct: () -> Boolean = {
                    liveComposerAction() && editTarget == null
                }
                key(gateway, chat.id, attachmentEpoch, attachmentOwner) {
                rememberAttachmentActions(
                    chat.id, documentChooser, supportsPhotos = documentChooser.supportsPhotos && gateway.supportsPhotoAttachments,
                    isCurrent = attachmentCurrent,
                    enabled = attachmentCurrent() && attachmentCanAct(), canAct = { attachmentCurrent() && attachmentCanAct() },
                ) { row, caption, reply, mayDispatch ->
                    if (!attachmentCurrent() || !attachmentCanAct() || !mayDispatch()) throw DocumentNotQueuedException()
                    // TdGateway rechecks this live guard after its suspending reservation
                    // and immediately before native dispatch, without weakening owner checks.
                    gateway.sendAttachment(chat.id, row.document, row.asPhoto, attachmentEpoch, caption, reply) {
                        attachmentCurrent() && attachmentCanAct() && mayDispatch()
                    }
                    if (attachmentCurrent()) reload++
                }
                }
            } else null

            fun leaveAttachmentReview(action: () -> Unit) {
                val review = attachment
                if (review == null) action() else review.requestLeave(action)
            }

            LaunchedEffect(drawerNavigation?.savedRequests) {
                if ((drawerNavigation?.savedRequests ?: 0) > 0) {
                    val saved = displayChats.firstOrNull {
                        it.kind == UiChatKind.Saved ||
                            it.title.contains("Saved", ignoreCase = true) ||
                            it.title.contains("Сохран", ignoreCase = true) ||
                            it.title.contains("Избран", ignoreCase = true)
                    }
                    if (saved != null) {
                        leaveAttachmentReview {
                            contactsOpen = false
                            callsOpen = false
                            searchOpen = false
                            selected = chatRowFor(saved)
                        }
                    }
                }
            }
    
            fun toggleArchive() = leaveAttachmentReview {
                if (!archiveOpen && !archiveOwnerCurrent()) return@leaveAttachmentReview
                desktopChrome.onReturnToChats?.invoke()
                archiveOpen = !archiveOpen
                // The underlying Main/folder selection and its pagination remain intact.
                selected = null
                messages = emptyList()
                searchOpen = false
                contactsOpen = false
                callsOpen = false
                profileChatId = null
            }

            fun closeSelectedChat() {
                globalJump?.let { cancelGlobalJump(it); return }
                if (historyRoute.anchorId != null && globalReturn?.nativeSession === historyRoute.session) {
                    returnToLatest()
                    return
                }
                leaveAttachmentReview {
                    globalReturn?.search?.invalidateMessageRows()
                    val backToSearch = globalReturn?.let { it.target.id == selected?.id &&
                        it.search === currentGlobalSearch && it.ownerCurrent() } == true
                    globalReturn = null
                    error = ""
                    selected = null
                    messages = emptyList()
                    if (backToSearch) searchOpen = true
                }
            }
            // Native Android Back follows the visible compact route; the
            // search window must resume through its existing draft hold gate.
            WorkspaceSystemBackHandler(
                enabled = desktopChrome.compactLayout && desktopChrome.chatBackEnabled &&
                    (openProfileId != null || chat != null || callsOpen || contactsOpen || searchOpen || archiveOpen),
            ) {
                when {
                    desktopAuxiliaryCoversThread() && callsOpen -> callsOpen = false
                    desktopAuxiliaryCoversThread() && contactsOpen -> contactsOpen = false
                    globalJump != null -> globalJump?.let(::cancelGlobalJump)
                    openProfileId != null -> profileChatId = null
                    historyRoute.anchorId != null -> returnToLatest()
                    attachment?.handleBack() == true -> Unit
                    chat != null -> closeSelectedChat()
                    callsOpen -> callsOpen = false
                    contactsOpen -> contactsOpen = false
                    searchOpen -> searchOpen = false
                    archiveOpen -> toggleArchive()
                }
            }

            val searchGateway = gateway as? GlobalSearchGateway
            val voiceGateway = gateway as? VoiceRecorderGateway
            val voiceBinding = rememberVoiceRecorderBinding(
                chatId = chat?.id ?: 0L,
                gateway = voiceGateway,
                enabled = !loading && !busy && liveComposerAction(),
                onSent = { reload++ },
            )
            val compactVoiceBusy by rememberUpdatedState(voiceBinding?.state?.let { it.active || it.sending } == true)

            // Shared scoped/global #48 installation. For a different chat
            // the normal draft editor is intentionally not opened while
            // pending/anchored; its local/remote draft is untouched until Latest.
            suspend fun installHistoricalWindow(
                window: com.beykus.beygram.kmp.search.ChatSearchWindow,
                nativeSession: com.beykus.beygram.kmp.search.ChatSearchSession,
                routeCurrent: () -> Boolean,
                draftRequired: Boolean,
                onInstalled: () -> Unit = {},
            ): Boolean {
                val target = chat ?: return false
                val search = chatSearchGateway ?: return false
                return historyRoute.openWindow(
                    chatId = target.id, window = window, searchSession = nativeSession, gateway = search,
                    ownerCurrent = { routeCurrent() && selected?.id == target.id && visibleTimeline === timeline &&
                        (!archiveOpen || archiveOwnerCurrent()) },
                    draftResumePending = { draftResumePending },
                    voiceBusy = { compactVoiceBusy },
                    draftRequired = draftRequired, draftProvider = { draftSession },
                    stillSelected = { selected?.id == target.id },
                    replaceWindow = { timeline.replaceWindow(window.page, window.targetId) },
                    onInstalled = {
                        historyScrollRevision++
                        jumpToMessageId = window.targetId
                        messages = timeline.rows
                        readThrough = timeline.outboxReadThrough
                        paging = false
                        pageError = false
                        canPage = gateway.supportsOlderHistory && nativeSession.supportsHistoricalPaging && timeline.olderAnchor() != null
                        loading = false
                        chatSearchOpen = false
                        searchOpen = false
                        onInstalled()
                    },
                )
            }

            fun openGlobalHit(chatId: Long, messageId: Long) {
                val candidate = searchSession.selectMessage(chatId, messageId) ?: return
                val search = chatSearchGateway ?: return
                val sourceEpoch = gateway.authEpoch?.value
                val sourceProbe = searchOwnerRevision
                val sourceRoute = searchViewToken
                val previous = selected
                val previousArchive = archiveOpen
                fun ownerCurrent() = gateway.authEpoch?.value == sourceEpoch &&
                    search.chatSearchIdentityVerified.value && search.chatSearchOwnerRevision.value == sourceProbe &&
                    ((gateway.login as? StateFlow<LoginStep>)?.value ?: login) == LoginStep.Ready
                fun sourceCurrent() = ownerCurrent() && searchOpen && currentGlobalSearch === searchSession &&
                    liveSearchViewToken === sourceRoute && (previewFlow?.value?.version ?: 0L) == candidate.previewVersion &&
                    searchSession.isCurrent(candidate)
                fun start() {
                    if (globalOpening != null || globalJump != null || !sourceCurrent() ||
                        selected?.id != previous?.id || compactVoiceBusy) return
                    val token = Any()
                    globalOpening = token
                    error = ""
                    scope.launch {
                        var candidateSession: com.beykus.beygram.kmp.search.ChatSearchSession? = null
                        var transferred = false
                        var failureStage = "open-session"
                        try {
                            val nativeSession = search.openGlobalMessageSearch(chatId, sourceProbe).also { candidateSession = it }
                            failureStage = "read-window"
                            val window = nativeSession?.window(messageId)
                            failureStage = "validate-window"
                            currentCoroutineContext().ensureActive()
                            if (globalOpening !== token || !sourceCurrent() || selected?.id != previous?.id ||
                                compactVoiceBusy) return@launch
                            if (nativeSession == null || window == null || window.chatId != chatId ||
                                window.targetId != messageId || !nativeSession.isWindowCurrent(window)) {
                                if (globalOpening === token && sourceCurrent()) error = "Сообщение недоступно или уже удалено"
                                return@launch
                            }
                            if (globalOpening !== token || !sourceCurrent() || selected?.id != previous?.id ||
                                compactVoiceBusy) return@launch
                            val target = previous?.takeIf { it.id == chatId }
                                ?: ChatRow(candidate.chat.id, candidate.chat.title)
                            val jump = GlobalHistoricalJump(previous, previousArchive, target, window, nativeSession, searchSession,
                                ::ownerCurrent, ::sourceCurrent)
                            failureStage = "dismiss-input"
                            // A native TDLib response may resume a coroutine on a
                            // different dispatcher (including Compose test interception).
                            // Focus and the platform IME must be touched on the UI thread.
                            val inputDismissed = withContext(Dispatchers.Main.immediate) {
                                if (globalOpening !== token || !sourceCurrent() ||
                                    selected?.id != previous?.id || compactVoiceBusy) false
                                else {
                                    workspaceFocus.clearFocus(force = true)
                                    workspaceKeyboard?.hide()
                                    true
                                }
                            }
                            if (!inputDismissed || globalOpening !== token || !sourceCurrent() ||
                                selected?.id != previous?.id || compactVoiceBusy) return@launch
                            // Both compact and wide layouts must observe an
                            // admitted handoff and its target together. Do not
                            // expose an intermediate selected-chat state that
                            // can cancel the handoff or start live history.
                            failureStage = "publish-handoff"
                            Snapshot.withMutableSnapshot {
                                globalJump = jump
                                globalReturn = null
                                if (!jump.sameChat) {
                                    archiveOpen = false
                                    profileChatId = null
                                    contactsOpen = false
                                    callsOpen = false
                                    messages = emptyList()
                                    selected = target
                                }
                            }
                            transferred = true
                        } catch (e: CancellationException) { throw e }
                        catch (failure: Exception) {
                            // Observer is opt-in and cannot change failure semantics. The app
                            // never emits raw diagnostic content into the UI or production log.
                            runCatching { onGlobalNavigationFailure?.invoke(failureStage, failure) }
                            if (globalOpening === token && sourceCurrent()) error = "Не удалось загрузить сообщение"
                        } finally {
                            if (!transferred) candidateSession?.closeGlobalContext()
                            if (globalOpening === token) globalOpening = null
                        }
                    }
                }
                if (previous?.id == chatId) start() else leaveAttachmentReview(::start)
            }

            LaunchedEffect(globalJump, selected?.id) {
                val jump = globalJump ?: return@LaunchedEffect
                if (selected?.id != jump.target.id) {
                    cancelGlobalJump(jump)
                    return@LaunchedEffect
                }
                var installed = false
                try {
                    installed = installHistoricalWindow(jump.window, jump.nativeSession,
                        routeCurrent = { globalJump === jump && jump.sourceCurrent() && !compactVoiceBusy },
                        draftRequired = jump.sameChat && draftGateway != null,
                        onInstalled = { globalReturn = jump })
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* Keep the source search and show a retryable navigation failure. */ }
                finally {
                    if (globalJump === jump) {
                        if (installed) globalJump = null
                        else {
                            val report = jump.sourceCurrent()
                            cancelGlobalJump(jump)
                            if (report) error = "Сообщение недоступно или уже удалено"
                        }
                    }
                }
            }
            LaunchedEffect(compactLayout, desktopProfileInMain, compactVoiceBusy, attachment?.hasWork() == true, profileChatId) {
                // A shrinking window must not conceal an active recorder under
                // the profile that was previously a wide side inspector.
                if ((compactLayout || desktopProfileInMain) && (compactVoiceBusy || attachment?.hasWork() == true) && profileChatId != null) profileChatId = null
            }

            suspend fun refreshMessageReactions(chatId: Long, messageId: Long) {
                if (interactions == null) return
                if (selected?.id != chatId || tdGateway?.reactionParticipantsOwner?.value != pinnedOwner ||
                    tdGateway?.reactionParticipantsProbe?.value != pinnedProbe) return
                val before = tdGateway?.reactionProjectionStamp(chatId, messageId, pinnedOwner, pinnedProbe)
                val updated = try { interactions.reactions(chatId, messageId) }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (_: Exception) { return }
                if (selected?.id != chatId || tdGateway?.reactionParticipantsOwner?.value != pinnedOwner ||
                    tdGateway?.reactionParticipantsProbe?.value != pinnedProbe) return
                reactionSnapshots = reactionSnapshots + (messageId to (before to updated))
            }

            val profileEpoch = gateway.authEpoch?.value
            val profileSearchProbe = searchOwnerRevision
            fun profileRouteCurrent(id: Long): Boolean = profileRouteMatches(id, openProfileToken, profileChatId, profileRouteToken)
            fun canSearchCompactChat(id: Long): Boolean = chatSearchGateway != null && id != 0L &&
                selected?.id == id && visibleTimeline === timeline && !compactVoiceBusy &&
                gateway.authEpoch?.value == profileEpoch &&
                ((gateway.login as? kotlinx.coroutines.flow.StateFlow<LoginStep>)?.value ?: login) == LoginStep.Ready &&
                chatSearchGateway.chatSearchIdentityVerified.value &&
                chatSearchGateway.chatSearchOwnerRevision.value == profileSearchProbe &&
                (!archiveOpen || archiveOwnerCurrent())
            fun canSearchFromCompactProfile(id: Long): Boolean = profileRouteCurrent(id) && canSearchCompactChat(id) &&
                profileRouteOwnerRevision == chatSearchGateway?.chatSearchOwnerRevision?.value &&
                profileRouteAuthEpoch == gateway.authEpoch?.value

            val contactsGateway = gateway as? ContactDirectoryGateway
            val callsGateway = gateway as? CallHistoryGateway
            val replySlot = rememberTimelineReplySlot(if (globalContextOnly) null else gateway as? TimelineReplyGateway, chat?.id, historyScrollRevision)
            val openGhostChatSettings = workspaceGhostChatSettings(
                gateway = tdGateway, chat = chat, available = !globalContextOnly && historyRoute.anchorId == null && !compactVoiceBusy,
                routeCurrent = ::currentComposerWindow,
            )
            val hooks = ChatWorkspaceHooks(
                messageReplySlot = replySlot,
                onOpenChatSettings = openGhostChatSettings,
                chatListLeadingSlot = if (archiveGateway != null) ({
                    if (compactLayout) {
                        val colors = workspaceColors()
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                                .heightIn(min = 52.dp)
                                .clip(RoundedCornerShape(14.dp)).background(colors.panel)
                                .clickable(enabled = archiveOpen || archiveVerified, role = Role.Button) { toggleArchive() }
                                .testTag("archiveNav").padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(34.dp).clip(CircleShape).background(colors.soft),
                                contentAlignment = Alignment.Center) {
                                DesktopGlyphIcon(if (archiveOpen) DesktopGlyph.Back else DesktopGlyph.Archive,
                                    colors.accentInk, Modifier.size(20.dp))
                            }
                            Spacer(Modifier.width(10.dp))
                            Text(if (archiveOpen) "Назад из архива" else "Архив", Modifier.weight(1f),
                                color = colors.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                            if (!archiveOpen) Text("›", color = colors.muted, fontSize = 24.sp)
                        }
                    } else {
                        TextButton(
                            enabled = archiveOpen || archiveVerified,
                            modifier = Modifier.fillMaxWidth().testTag("archiveNav"),
                            onClick = { toggleArchive() },
                        ) { Text(if (archiveOpen) "← Назад из архива" else "Архив") }
                    }
                    if (archiveOpen && !archiveVerified) Text("Проверяем аккаунт Telegram…")
                    if (archiveVerified && archiveReconciliationError) {
                        Text("Не удалось проверить перенос чата")
                        TextButton(
                            enabled = archiveOwnerCurrent(),
                            modifier = Modifier.testTag("archiveReconcile"),
                            onClick = {
                                if (archiveOwnerCurrent()) scope.launch {
                                    if (archiveOwnerCurrent()) archiveGateway.openArchiveSession(archiveRevision)?.retryPendingMoves()
                                }
                            },
                        ) { Text("Повторить проверку") }
                    }
                }) else null,
                chatRowMenuScope = remember(chatListScopeKey, selected?.id) { Any() },
                chatRowTrailingSlot = if (archiveGateway != null && archiveVerified &&
                    (archiveOpen || activeChatList == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main ||
                        chatListPinGateway != null || chatListUnreadGateway != null)) ({ ui ->
                    val item = activeFolderChats.firstOrNull { it.id == ui.id }
                    if (item != null) {
                        if (!archiveOpen && chatMuteGateway != null && chatMuteOwner != null) {
                            val expectedMute = nativeChatMutes[ui.id]
                            val muteViewList = activeChatList
                            if (expectedMute != null) {
                                fun muteViewCurrent(): Boolean =
                                    pinViewMounted.value && archiveOwnerCurrent() && !archiveOpen &&
                                        currentListScope === chatListScopeKey &&
                                        foldersGateway?.activeChatList?.value == muteViewList &&
                                        foldersGateway?.activeChats?.value.orEmpty().any { it.id == ui.id } &&
                                        (gateway as? NotificationsController)?.notificationOwnerCurrent(chatMuteOwner) == true
                                DesktopIconButton(
                                    glyph = if (expectedMute.muted) DesktopGlyph.Bell else DesktopGlyph.BellOff,
                                    contentDescription = if (expectedMute.muted) "Включить звук" else "Выключить звук",
                                    enabled = muteViewCurrent() && ui.id !in nativeMutePending,
                                    onClick = {
                                        val live = chatMuteGateway.chatMuteSnapshot.value
                                        if (muteViewCurrent() && live.owner == chatMuteOwner &&
                                            live.chats[ui.id] == expectedMute && ui.id !in live.pending) scope.launch {
                                            val result = chatMuteGateway.changeChatMute(chatMuteOwner, ui.id, expectedMute,
                                                fromProfile = false, current = ::muteViewCurrent)
                                            if (muteViewCurrent() && result.isFailure)
                                                error = "Не удалось подтвердить изменение уведомлений чата"
                                        }
                                    },
                                    size = 48.dp, glyphSize = 18.dp, modifier = Modifier.testTag("chatListMute-${ui.id}"),
                                )
                            }
                        }
                        if (!archiveOpen && chatListPinGateway != null) {
                            val viewList = activeChatList
                            val expectedPinned = item.isPinned
                            fun pinViewCurrent(): Boolean {
                                val folders = foldersGateway ?: return false
                                return pinViewMounted.value && archiveOwnerCurrent() && !archiveOpen && currentListScope === chatListScopeKey &&
                                    folders.activeChatList.value == viewList &&
                                    folders.activeChats.value.any { it.id == ui.id && it.isPinned == expectedPinned }
                            }
                            fun pinAvailable(): Boolean = pinViewCurrent() &&
                                ui.id !in archivePending && ui.id !in archiveGateway.archivePendingMoves.value &&
                                ui.id !in chatUnreadPending && ui.id !in chatListUnreadGateway?.chatListUnreadPending?.value.orEmpty()
                            DesktopIconButton(
                                glyph = DesktopGlyph.Pin,
                                contentDescription = if (expectedPinned) "Открепить чат" else "Закрепить чат",
                                enabled = pinAvailable() && ui.id !in chatPinPending && ui.id !in nativeChatPinPending,
                                onClick = {
                                    if (pinAvailable() && ui.id !in chatPinPending &&
                                        ui.id !in chatListPinGateway.chatListPinPending.value) {
                                        chatPinPending += ui.id
                                        scope.launch {
                                            try {
                                                val result = chatListPinGateway.setChatListPinned(
                                                    archiveRevision, viewList, ui.id, expectedPinned, ::pinAvailable,
                                                )
                                                if (archiveOwnerCurrent() && result.isFailure)
                                                    error = "Не удалось изменить закрепление чата"
                                            } finally { chatPinPending -= ui.id }
                                        }
                                    }
                                },
                                size = 48.dp, glyphSize = 18.dp, modifier = Modifier.testTag("chatListPin-${ui.id}"),
                            )
                        }
                        // The original Main/custom context menu offers Mark unread
                        // only when the chat has neither unread messages nor a marker.
                        if (!archiveOpen && chatListUnreadGateway != null &&
                            item.unreadCount == 0 && !item.isMarkedAsUnread) {
                            val viewList = activeChatList
                            fun unreadAvailable(): Boolean {
                                val folders = foldersGateway ?: return false
                                return pinViewMounted.value && archiveOwnerCurrent() && !archiveOpen &&
                                    currentListScope === chatListScopeKey && folders.activeChatList.value == viewList &&
                                    folders.activeChats.value.any { it.id == ui.id && it.unreadCount == 0 && !it.isMarkedAsUnread } &&
                                    ui.id !in archivePending && ui.id !in archiveGateway.archivePendingMoves.value &&
                                    ui.id !in chatPinPending && ui.id !in chatListPinGateway?.chatListPinPending?.value.orEmpty()
                            }
                            DesktopIconButton(
                                glyph = DesktopGlyph.Chat,
                                contentDescription = "Не прочитано",
                                enabled = unreadAvailable() && ui.id !in chatUnreadPending && ui.id !in nativeChatUnreadPending,
                                onClick = {
                                    if (unreadAvailable() && ui.id !in chatUnreadPending &&
                                        ui.id !in chatListUnreadGateway.chatListUnreadPending.value) {
                                        chatUnreadPending += ui.id
                                        scope.launch {
                                            try {
                                                val result = chatListUnreadGateway.markChatListUnread(
                                                    archiveRevision, viewList, ui.id, ::unreadAvailable,
                                                )
                                                if (archiveOwnerCurrent() && result.isFailure)
                                                    error = "Не удалось отметить чат непрочитанным"
                                            } finally { chatUnreadPending -= ui.id }
                                        }
                                    }
                                },
                                size = 48.dp, glyphSize = 18.dp, modifier = Modifier.testTag("chatListMarkUnread-${ui.id}"),
                            )
                        }
                        if (archiveOpen || activeChatList == com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main) {
                        val moveToArchive = !item.isArchived()
                        val viewWasArchive = archiveOpen
                        val viewList = activeChatList
                        // A popup can survive a native list update. Recheck the
                        // exact view, owner and current membership before any move.
                        fun moveViewCurrent(): Boolean {
                            val folders = foldersGateway ?: return false
                            if (!archiveOwnerCurrent() || archiveOpen != viewWasArchive ||
                                folders.activeChatList.value != viewList) return false
                            val currentRows = if (viewWasArchive) archiveGateway.archivedChats.value
                                else folders.activeChats.value
                            return currentRows.any { it.id == ui.id && (!it.isArchived()) == moveToArchive }
                        }
                        val canMove = ui.id !in archivePending && ui.id !in nativeArchivePending &&
                            ui.id !in chatPinPending && ui.id !in nativeChatPinPending &&
                            ui.id !in chatUnreadPending && ui.id !in nativeChatUnreadPending &&
                            (ui.id != selected?.id || attachment?.hasWork() != true)
                        val move: () -> Unit = {
                                if (moveViewCurrent() && ui.id !in archivePending &&
                                    ui.id !in archiveGateway.archivePendingMoves.value && ui.id !in chatPinPending &&
                                    ui.id !in chatListPinGateway?.chatListPinPending?.value.orEmpty() &&
                                    ui.id !in chatUnreadPending && ui.id !in chatListUnreadGateway?.chatListUnreadPending?.value.orEmpty() &&
                                    (ui.id != selected?.id || attachment?.hasWork() != true)) {
                                    archivePending += ui.id
                                    scope.launch {
                                        try {
                                            if (!moveViewCurrent() || (ui.id == selected?.id && attachment?.hasWork() == true)) return@launch
                                            val book = archiveGateway.openArchiveSession(archiveRevision)
                                            if (!moveViewCurrent() || (ui.id == selected?.id && attachment?.hasWork() == true)) return@launch
                                            val moved = book?.setArchived(ui.id, moveToArchive)
                                            if (archiveOwnerCurrent() && moved?.isSuccess != true) {
                                                error = "Не удалось изменить архив чата"
                                            }
                                            if (archiveOwnerCurrent() && moved?.isSuccess == true && selected?.id == ui.id) {
                                                leaveAttachmentReview { selected = null; messages = emptyList() }
                                            }
                                        } finally { archivePending -= ui.id }
                                    }
                                }

                        }
                        DesktopIconButton(
                            glyph = if (moveToArchive) DesktopGlyph.Archive else DesktopGlyph.Back,
                            contentDescription = if (moveToArchive) "В архив" else "Вернуть",
                            enabled = canMove, onClick = move, size = 48.dp, glyphSize = 18.dp,
                            modifier = Modifier.testTag("archiveMove-${ui.id}"),
                        )
                        }
                    }
                }) else null,
                compactContactsAvailable = contactsGateway != null,
                compactContactsSelected = contactsOpen,
                compactCallsAvailable = callsGateway != null,
                compactCallsSelected = callsOpen,
                onCompactChats = {
                    searchOpen = false
                    contactsOpen = false
                    callsOpen = false
                },
                chatListHeaderTrailing = if (contactsGateway != null) ({
                    TextButton(onClick = { desktopChrome.onReturnToChats?.invoke(); searchOpen = false; callsOpen = false; contactsOpen = true },
                        modifier = Modifier.testTag("contactsNavButton")) { Text("Адресная книга") }
                }) else null,
                folderTabsSlot = if (foldersGateway != null && !archiveOpen) {
                    {
                        FoldersWorkspaceStrip(gateway = foldersGateway)
                    }
                } else null,
                folderRailSlot = if (foldersGateway != null && !archiveOpen) {
                    {
                        FoldersWorkspaceRail(
                            gateway = foldersGateway,
                            onSelectionStarted = if (desktopChrome.desktopWorkspace) ({
                                desktopChrome.onReturnToChats?.invoke()
                                contactsOpen = false
                                callsOpen = false
                                if (desktopChrome.compactLayout && selected != null) closeSelectedChat()
                            }) else null,
                        )
                    }
                } else null,
                folderRailTopSlot = desktopChrome.railTop,
                folderRailBottomSlot = desktopChrome.railBottom,
                chatTopPlayerSlot = desktopChrome.chatTopPlayer,
                pinnedMessagesSlot = if (pinnedGateway != null && pinnedOwner != null && chat != null && liveComposerAction()) ({
                    // The owner/probe keys also remove any old list/context/dialog immediately on a hold.
                    key(pinnedGateway, pinnedOwner, pinnedProbe, chat.id) {
                        PinnedMessagesHost(pinnedGateway, chat.id, pinnedProbe, pinRequest,
                            onConsumedManage = { id -> if (pinRequest == id) pinRequest = null })
                    }
                }) else null,
                onOpenSearch = if (searchGateway != null) ({ desktopChrome.onReturnToChats?.invoke(); searchOpen = true }) else null,
                rightInspectorSlot = if (tdGateway != null && profiles != null && openProfileId != null) {
                    {
                        ProfileWorkspaceScreen(
                            gateway = profiles,
                            chatId = openProfileId,
                            onBack = guardedProfileAction(openProfileId, openProfileToken, { profileChatId }, { profileRouteToken }) { profileChatId = null },
                            // The compact list is not placed with a selected chat.
                            // Use the same scoped route as its header, only from this
                            // exact still-current profile/verified account.
                            onOpenSearch = if (if (compactLayout) canSearchFromCompactProfile(openProfileId) else searchGateway != null)
                                guardedProfileAction(openProfileId, openProfileToken, { profileChatId }, { profileRouteToken }) {
                                    if (compactLayout) {
                                        if (canSearchFromCompactProfile(openProfileId)) {
                                            profileChatId = null
                                            chatSearchOpen = true
                                        }
                                    } else if (searchGateway != null) {
                                        profileChatId = null
                                        searchOpen = true
                                    }
                                } else null,
                            onOpenNotifications = onOpenSettings,
                            modifier = Modifier.fillMaxSize(),
                            muteGateway = chatMuteGateway,
                            muteRouteCurrent = {
                                profileRouteCurrent(openProfileId) && selected?.id == openProfileId &&
                                    profileRouteOwnerRevision == chatSearchGateway?.chatSearchOwnerRevision?.value &&
                                    profileRouteAuthEpoch == gateway.authEpoch?.value &&
                                    archiveOwnerCurrent() && !globalContextOnly && historyRoute.anchorId == null
                            },
                        )
                    }
                } else null,
                fullHeightCompactListOverride = searchOpen && searchGateway != null && searchIdentityVerified && !contactsOpen && !callsOpen,
                chatListOverride = when {
                    callsOpen && callsGateway != null -> { listModifier ->
                        CallHistoryHost(callsGateway, onClose = { callsOpen = false }, modifier = listModifier)
                    }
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
                                    leaveAttachmentReview { desktopChrome.onReturnToChats?.invoke(); selected = picked }
                                } else desktopChrome.onReturnToChats?.invoke()
                            },
                            onClose = { contactsOpen = false },
                            modifier = listModifier,
                        )
                    }
                    searchGateway != null && searchOpen && searchIdentityVerified -> { listModifier ->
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
                                leaveAttachmentReview { desktopChrome.onReturnToChats?.invoke(); selected = ChatRow(item.id, item.title, item.avatar); searchOpen = false }
                            },
                            onOpenPublicChat = { item ->
                                leaveAttachmentReview { desktopChrome.onReturnToChats?.invoke(); selected = ChatRow(item.id, item.title, item.avatar); searchOpen = false }
                            },
                            onOpenMessage = { chatId, messageId -> desktopChrome.onReturnToChats?.invoke(); openGlobalHit(chatId, messageId) },
                            onClose = { searchOpen = false },
                        )
                    }
                    else -> null
                },
                onOpenProfile = if (tdGateway != null && (!compactLayout || (chat != null && canSearchCompactChat(chat.id)))) ({ id ->
                    if (!compactLayout || canSearchCompactChat(id)) {
                        val showProfile = {
                            // Profile and the side player panel are mutually exclusive: a single click works.
                            onOpenProfile()
                            profileRouteToken = Any()
                            profileRouteOwnerRevision = chatSearchGateway?.chatSearchOwnerRevision?.value ?: -1L
                            profileRouteAuthEpoch = gateway.authEpoch?.value
                            profileChatId = id
                            if (compactLayout) workspaceFocus.clearFocus(force = true)
                        }
                        if (compactLayout) leaveAttachmentReview(showProfile) else showProfile()
                    }
                }) else null,
                messageBubbleDecorator = if (globalContextOnly) null else workspaceMessageDecorator(
                    interactions = interactions,
                    chat = chat,
                    scope = scope,
                    activeReactions = { id -> reactionsByMessage[id].orEmpty() },
                    currentRow = { id -> messages.firstOrNull { it.id == id }.takeIf { selected?.id == chat?.id }
                        ?.let { row -> chat?.id?.let { row.maskedByPreview(it, previewFlow?.value ?: emptyPreviewConcealment) } } },
                    previewVersion = { previewFlow?.value?.version ?: 0L },
                    concealedSince = { id, version -> chat?.id?.let {
                        (previewFlow?.value ?: emptyPreviewConcealment).masks(it, id, version)
                    } == true },
                    setReply = { target -> editTarget = null; replyTarget = target },
                    setEdit = { target, replacement ->
                        val previews = previewFlow?.value ?: emptyPreviewConcealment
                        if (currentComposerWindow() && selected?.id == replacement.first &&
                            !previews.masks(replacement.first, target.first, previews.version)) {
                            replyTarget = null
                            editTarget = WorkspaceEditSession(target.first, target.second, replacement.second, previews.version)
                            error = ""
                        }
                    },
                    forward = { forwardMessageId = it },
                    safeCopy = safeCopy,
                    onError = { error = it },
                    refreshReactions = ::refreshMessageReactions,
                    managePin = { msg ->
                        if (pinnedGateway != null && pinnedOwner != null && chat != null && liveComposerAction() &&
                            !msg.deleted && msg.id > 0L && msg.status == UiMessageStatus.Sent) ({
                            if (currentComposerWindow() && selected?.id == chat.id &&
                                pinnedGateway.pinnedOwner.value == pinnedOwner &&
                                pinnedGateway.pinnedOwnerRevision.value == pinnedProbe) pinRequest = msg.id
                        }) else null
                    },
                ),
                messageCustomMedia = workspaceRichMediaSlot(richGateway != null && !globalContextOnly) { richMediaById[it] },
                messageFooterSlot = if (globalContextOnly) null else workspaceMessageFooter(interactions, chat, scope, ::refreshMessageReactions,
                    participantsGateway = tdGateway, participantsOwner = pinnedOwner, participantsProbe = pinnedProbe),
                composerTopSlot = {
                    val replyBar = replyTarget?.let { target ->
                        if (chat?.id?.let { previewConcealment.masks(it, target.first, target.third) } == true)
                            target.second.copy(text = CONCEALED_MESSAGE_TEXT) else target.second
                    }
                    val activeBar = if (liveComposerAction()) visibleEdit?.preview ?: replyBar else null
                    MessageReplyEditBar(
                        preview = activeBar,
                        onCancel = {
                            replyTarget = null
                            editTarget = null
                        },
                    )
                },
                botCommandSlot = if (tdGateway != null && chat != null && draftSession != null &&
                    draftReady && liveComposerAction() && editTarget == null) ({
                    composerEnabled, compact, insert ->
                    val editor = draftSession
                    val currentChatId = chat.id
                    val editorStatus = draftView?.status
                    if (editor != null && editorStatus != null &&
                        editorStatus != com.beykus.beygram.kmp.drafts.TextDraftStatus.Loading &&
                        editorStatus != com.beykus.beygram.kmp.drafts.TextDraftStatus.Unsupported) {
                        key(tdGateway, currentChatId, draftProbe, composerWindowRevision, editor) {
                            com.beykus.beygram.kmp.bots.BotCommandMenuHost(
                                gateway = tdGateway, chatId = currentChatId, chatTitle = chat.title,
                                ownerProbe = draftProbe, compact = compact, enabled = composerEnabled,
                                routeCurrent = { currentComposerWindow() && draftSession === editor &&
                                    editor.isCurrent() && editTarget == null &&
                                    voiceBinding?.state?.let { it.active || it.sending } != true &&
                                    attachment?.hasWork() != true },
                                onInsert = insert,
                            )
                        }
                    }
                }) else null,
                attachmentReviewSlot = attachment?.review,
                attachmentComposer = attachment?.let { binding ->
                    val reply = replyTarget?.first
                    UiAttachmentComposerBinding(binding.active && editTarget == null, binding.canSend) { caption, currentCaption, consumed ->
                        val snapshotCurrent = { currentComposerWindow() && replyTarget?.first == reply && editTarget == null && currentCaption() }
                        binding.submit(caption, reply, snapshotCurrent, consumed) {
                            if (currentComposerWindow() && replyTarget?.first == reply) replyTarget = null
                        }
                    }
                },
                voiceRecorderSlot = if (voiceBinding != null) {
                    {
                        VoiceRecorderInlineDock(
                            state = voiceBinding.state,
                            actions = voiceBinding.actions,
                            enabled = !loading && liveComposerAction(),
                        )
                    }
                } else null,
                composerVoiceActive = voiceBinding?.let { it.state.active || it.state.sending } == true,
                composerVoiceError = voiceBinding?.let { binding ->
                    binding.state.errorText?.takeIf { !binding.state.active && !binding.state.sending }
                },
                onClearComposerVoiceError = voiceBinding?.actions?.onClearError,
                messageEdit = buildWorkspaceMessageEditBinding(
                    chatId = chat?.id,
                    interactions = interactions,
                    active = visibleEdit,
                    currentWindow = { currentComposerWindow() &&
                        (draftGateway == null || (draftGateway.draftIdentityVerified.value &&
                            draftGateway.draftOwnerRevision.value == draftProbe)) },
                    currentSession = { editTarget },
                    onAccepted = { editTarget = null; reload++ },
                    previewStillVisible = ::editStillVisible,
                ),
                draftManaged = draftGateway != null,
                textDraft = buildWorkspaceDraftBinding(
                    chatId = chat?.id,
                    editActive = visibleEdit != null,
                    draftReady = draftReady,
                    session = draftSession,
                    view = draftView,
                    replyId = replyTarget?.first,
                    live = liveComposerAction(),
                    currentWindow = ::currentComposerWindow,
                    selectedId = { selected?.id },
                    currentReplyId = { replyTarget?.first },
                    currentEditActive = { editTarget != null },
                    clearReply = { replyTarget = null },
                    refresh = { reload++ },
                ),
                historyContextSlot = workspaceHistoricalBanner(historyRoute.anchorId != null, revoked = globalPrivacyRevoked) {
                    if (chat != null && selected?.id == chat.id && visibleTimeline === timeline &&
                        historyScrollRevision == composerWindowRevision && historyRoute.anchorId != null)
                        returnToLatest()
                },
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
                            messages = workspaceTimelineMessages(shownMessages, readThrough, reactionsByMessage, ::chatTime,
                                tdGateway, chat?.id?.takeIf { !globalContextOnly && historyRoute.anchorId == null }),
                            sendEnabled = !loading && liveComposerAction() && (draftGateway == null || (draftReady && draftSession?.isCurrent() == true)),
                            scrollToMessageId = jumpToMessageId,
                            historyScrollRevision = historyScrollRevision,
                            loading = if (foldersGateway != null) !activeLoadState.loadedOnce && activeFolderChats.isEmpty() else loading,
                            errorText = error.takeIf { it.isNotEmpty() },
                            canLoadOlder = canPage && globalJump == null && !globalPrivacyRevoked,
                            historyStartKnown = gateway.supportsOlderHistory && timeline.oldestBoundaryKnown,
                            loadingOlder = paging,
                            paginationError = pageError,
                            canLoadMoreChats = foldersGateway != null && activeLoadState.hasMore &&
                                (activeLoadState.loadedOnce || activeLoadState.error) &&
                                (pagingArchive || searchIdentityVerified),
                            chatListPagingKey = chatListPagingKey,
                            loadingMoreChats = activeLoadState.loading,
                            chatsPaginationError = activeLoadState.error,
                        ),
                        actions = ChatWorkspaceActions(
                            openChat = { id ->
                                val target = rows.firstOrNull { it.id == id }
                                    ?: activeFolderChats.firstOrNull { it.id == id }?.let { ChatRow(it.id, it.title, it.avatar) }
                                if (target != null && (!archiveOpen || archiveOwnerCurrent())) {
                                    // Selecting the already-open chat from the desktop catalog
                                    // returns to its existing draft without reopening TDLib.
                                    if (target.id == selected?.id) desktopChrome.onReturnToChats?.invoke()
                                    else leaveAttachmentReview {
                                        desktopChrome.onReturnToChats?.invoke()
                                        error = ""; messages = emptyList(); selected = target
                                    }
                                }
                            },
                            closeChat = ::closeSelectedChat,
                            sendMessage = { id, body ->
                                // Ordinary sends are never a fallback for an edit.
                                check(id == selected?.id && currentComposerWindow() && editTarget == null)
                                val currentReply = replyTarget
                                when {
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
                            attachDocument = attachment?.choose,
                            loadMoreChats = {
                                if (pagingArchive) {
                                    if (archiveOpen && archiveOwnerCurrent()) scope.launch {
                                        if (archiveOpen && archiveOwnerCurrent()) {
                                            archiveGateway?.openArchiveSession(archiveRevision)?.loadMore()
                                        }
                                    }
                                } else if (foldersGateway != null && !archiveOpen &&
                                    foldersGateway.activeChatList.value == activeChatList &&
                                    folderPagingOwnerCurrent()) {
                                    scope.launch {
                                        // An old lazy-list effect cannot choose a new list or owner at dispatch.
                                        if (!archiveOpen && foldersGateway.activeChatList.value == activeChatList &&
                                            folderPagingOwnerCurrent()) {
                                            when (activeChatList) {
                                                com.beykus.beygram.kmp.folders.ChatListFilterTarget.Main ->
                                                    foldersGateway.loadMoreMainChats(50)
                                                is com.beykus.beygram.kmp.folders.ChatListFilterTarget.Folder ->
                                                    foldersGateway.loadMoreFolderChats(activeChatList.folderId, 50)
                                            }
                                        }
                                    }
                                }
                            },
                            searchInChat = if (globalJump == null && chatSearchGateway != null && chat != null &&
                                voiceBinding?.state?.active != true && voiceBinding?.state?.sending != true &&
                                (!compactLayout || canSearchCompactChat(chat.id))) ({ id ->
                                if (id == selected?.id && (!compactLayout || canSearchCompactChat(id))) chatSearchOpen = true
                            }) else null,
                            startVoiceMessage = voiceBinding?.let { binding -> { _: Long -> if (currentComposerWindow()) binding.start() } },
                            loadOlder = {
                                loadWorkspaceOlderPage(
                                    scope = scope,
                                    gateway = gateway,
                                    chatId = chat?.id,
                                    route = historyRoute,
                                    timeline = timeline,
                                    paging = paging,
                                    windowRevision = historyScrollRevision,
                                    currentRevision = { historyScrollRevision },
                                    currentTimeline = { visibleTimeline },
                                    selectedId = { selected?.id },
                                    begin = { paging = true; pageError = false },
                                    onPage = { before, older ->
                                        pageError = !timeline.prepend(before, older)
                                        messages = timeline.rows
                                        canPage = timeline.olderAnchor() != null
                                    },
                                    onError = { pageError = true },
                                    finish = { paging = false },
                                )
                            },
                        ),
                        hooks = hooks.copy(chatTopPlayerSlot = activeVoiceBar),
                    )

                    if (chatSearchOpen && chat != null && chatSearchGateway != null) {
                        ChatSearchHost(chatSearchGateway, chat.id,
                            onOpenWindow = { window, searchSession ->
                                installHistoricalWindow(window, searchSession,
                                    routeCurrent = { globalJump == null }, draftRequired = draftGateway != null)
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
