package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.profiles.ProfileGateway
import com.beykus.beygram.kmp.profiles.ProfileKind
import com.beykus.beygram.kmp.profiles.ProfilePresence
import com.beykus.beygram.kmp.notifications.ChatMuteGateway
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaItem
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTab
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTabState
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Profile actions belong to a specific opened route, not merely a chat id.
 * Each open gets a new identity token even when the same chat is reopened. */
internal fun profileRouteMatches(
    expectedChatId: Long,
    expectedToken: Any,
    currentChatId: Long?,
    currentToken: Any,
): Boolean = expectedChatId == currentChatId && expectedToken === currentToken

internal fun guardedProfileAction(
    expectedChatId: Long,
    expectedToken: Any,
    currentChatId: () -> Long?,
    currentToken: () -> Any,
    action: () -> Unit,
): () -> Unit = {
    if (profileRouteMatches(expectedChatId, expectedToken, currentChatId(), currentToken())) action()
}

@Composable
internal fun ProfileWorkspaceScreen(
    gateway: ProfileGateway,
    chatId: Long,
    onBack: () -> Unit,
    onOpenMessage: ((chatId: Long, messageId: Long) -> Unit)? = null,
    onOpenSearch: (() -> Unit)? = null,
    onOpenNotifications: () -> Unit = {},
    modifier: Modifier = Modifier,
    muteGateway: ChatMuteGateway? = null,
    muteRouteCurrent: () -> Boolean = { false },
) {
    val p = workspaceColors()
    val scheme = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val concealment = (gateway as? PreviewConcealmentSource)?.previewConcealment?.collectAsState()?.value ?: emptyPreviewConcealment
    var profile by remember(gateway, chatId) { mutableStateOf<UiProfile?>(null) }
    var loadingProfile by remember(gateway, chatId) { mutableStateOf(true) }
    var profileError by remember(gateway, chatId) { mutableStateOf<String?>(null) }
    var selectedTab by remember(gateway, chatId) { mutableStateOf(UiSharedMediaTab.Media) }
    val tabStates = remember(gateway, chatId) { mutableStateMapOf<UiSharedMediaTab, UiSharedMediaTabState>() }
    val tabCursors = remember(gateway, chatId) { mutableStateMapOf<UiSharedMediaTab, Long>() }
    var muteRoleAllowed by remember(gateway, chatId) { mutableStateOf(false) }
    val muteSnapshot = muteGateway?.chatMuteSnapshot?.collectAsState()?.value
    val muteOwner = muteSnapshot?.owner
    val mounted = remember(gateway, chatId) { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun muteRouteLive() = mounted.value && muteRouteCurrent()
    LaunchedEffect(muteGateway, chatId, muteOwner) {
        if (muteGateway != null && muteOwner != null && muteRouteLive()) muteGateway.refreshProfileMute(muteOwner, chatId, ::muteRouteLive)
    }
    var statusBanner by remember(gateway, chatId) { mutableStateOf<String?>(null) }

    suspend fun loadTabPage(tab: UiSharedMediaTab, reset: Boolean) {
        val current = if (reset) UiSharedMediaTabState(loading = true) else (tabStates[tab] ?: UiSharedMediaTabState()).copy(loadingMore = true, error = null)
        tabStates[tab] = current
        val cursor = if (reset) 0L else (tabCursors[tab] ?: 0L)
        try {
            val page = gateway.sharedMedia(chatId, tab.toSharedMediaKind(), fromMessageId = cursor, limit = 30)
            tabCursors[tab] = page.nextFromMessageId
            val base = if (reset) UiSharedMediaTabState() else (tabStates[tab] ?: UiSharedMediaTabState())
            tabStates[tab] = page.appendTo(base)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            tabStates[tab] = current.copy(loading = false, loadingMore = false, error = "Не удалось загрузить общие медиа")
        }
    }

    LaunchedEffect(gateway, chatId) {
        loadingProfile = true
        profileError = null
        try {
            val info = gateway.chatProfile(chatId)
            muteRoleAllowed = !info.isSelf && info.status != ProfilePresence.Bot && info.status != ProfilePresence.DeletedAccount &&
                info.kind in setOf(ProfileKind.Person, ProfileKind.Group, ProfileKind.Channel)
            val counts = try {
                gateway.sharedMediaCounts(chatId).toUiCounts()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
            profile = info.toUiProfile().copy(counts = counts)
            loadingProfile = false
            loadTabPage(selectedTab, reset = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            loadingProfile = false
            profileError = "Не удалось загрузить профиль."
        }
    }

    val loaded = profile
    if (loaded == null) {
        Column(modifier.fillMaxSize().background(p.panel)) {
            Row(Modifier.fillMaxWidth().height(44.dp).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Профиль", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                DesktopIconButton(DesktopGlyph.Close, "Закрыть профиль", onBack, size = 32.dp, glyphSize = 15.dp, tooltip = "Закрыть")
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    loadingProfile -> CircularProgressIndicator(color = scheme.primary)
                    profileError != null -> Text(profileError ?: "", color = scheme.error)
                }
            }
        }
        return
    }

    val cachedTab = tabStates[selectedTab] ?: UiSharedMediaTabState()
    val visibleTab = remember(cachedTab, concealment, chatId) {
        cachedTab.copy(items = cachedTab.items.map { item ->
            if (concealment.masks(chatId, item.messageId, item.previewVersion))
                item.copy(title = CONCEALED_MESSAGE_TEXT, text = CONCEALED_MESSAGE_TEXT, url = null)
            else item
        })
    }
    val muteView = muteSnapshot?.chats?.get(chatId)?.takeIf { it.profileAllowed && muteRoleAllowed && muteRouteLive() }
    val mutePending = muteSnapshot?.pending?.contains(chatId) == true
    // Keep media refs/paging; only affected cached title/link snippets are concealed.
    ProfileScreen(
        profile = loaded,
        selectedTab = selectedTab,
        tabState = visibleTab,
        onBack = onBack,
        onTabSelected = { tab ->
            selectedTab = tab
            val existing = tabStates[tab]
            if (existing == null || (existing.items.isEmpty() && !existing.loading && existing.error == null)) {
                scope.launch { loadTabPage(tab, reset = true) }
            }
        },
        onLoadMore = {
            val st = tabStates[selectedTab] ?: UiSharedMediaTabState()
            if (!st.loading && !st.loadingMore && (st.hasMore || st.error != null)) {
                scope.launch { loadTabPage(selectedTab, reset = st.items.isEmpty()) }
            }
        },
        onItemClick = onOpenMessage?.let { open ->
            { item: UiSharedMediaItem ->
                open(chatId, item.messageId)
                onBack()
            }
        },
        muted = muteView?.muted == true,
        mutePending = mutePending,
        onCall = { statusBanner = "Голосовые звонки пока недоступны в этой сборке KMP." },
        // The active route owns the close/navigation decision. It may
        // reject a retained profile callback after owner or chat changes.
        onSearch = onOpenSearch,
        onToggleMute = if (muteGateway != null && muteOwner != null && muteView != null) ({
            fun actionCurrent() = muteRouteLive() && muteGateway.chatMuteSnapshot.value.owner == muteOwner
            if (actionCurrent() && !mutePending && muteGateway.chatMuteSnapshot.value.chats[chatId] == muteView &&
                chatId !in muteGateway.chatMuteSnapshot.value.pending) {
                statusBanner = null
                scope.launch {
                    try {
                        val result = muteGateway.changeChatMute(muteOwner, chatId, muteView,
                            fromProfile = true, current = ::actionCurrent)
                        if (actionCurrent()) statusBanner = if (result.isSuccess) {
                            if (muteView.muted) "Уведомления для этого чата включены."
                            else "Уведомления для этого чата отключены."
                        } else "Не удалось подтвердить изменение уведомлений чата."
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) {
                        if (actionCurrent()) statusBanner = "Не удалось подтвердить изменение уведомлений чата."
                    }
                }
            }
        }) else null,
        onNotifications = onOpenNotifications,
        statusBanner = statusBanner,
        modifier = modifier,
    )
}
