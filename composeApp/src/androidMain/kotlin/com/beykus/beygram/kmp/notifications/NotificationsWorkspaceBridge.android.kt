package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.ChatMediaGateway
import com.beykus.beygram.kmp.ChatMediaTransfer
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull

@Composable
actual fun NotificationsWorkspaceHost(
    controller: NotificationsController,
    authorized: Boolean,
    mediaGateway: ChatMediaGateway?,
    preferences: NotificationPreferences,
    onOpenWindow: () -> Unit,
    onExitApplication: () -> Unit,
) {
    val context = LocalContext.current
    val runtime = remember(context) { AndroidNotificationRuntime.get(context) }
    val state by controller.notificationsState.collectAsState()
    val presentation by controller.notificationPresentation.collectAsState()
    val avatarBytesByChat = remember { mutableStateMapOf<Long, ByteArray?>() }

    DisposableEffect(runtime, controller) {
        runtime.attachController(controller)
        onDispose { runtime.detachController(controller) }
    }

    // Download chat avatars for notification large icons when permitted
    LaunchedEffect(state.groups, mediaGateway, authorized) {
        if (!authorized || mediaGateway == null) return@LaunchedEffect
        for (group in state.groups) {
            val ref = group.avatar ?: continue
            if (group.isSecret || !ref.canDownload || avatarBytesByChat.containsKey(group.chatId)) continue
            val cached = withTimeoutOrNull(3_000) {
                mediaGateway.transferMedia(ref)
                    .firstOrNull { it is ChatMediaTransfer.Cached } as? ChatMediaTransfer.Cached
            }
            avatarBytesByChat[group.chatId] = cached?.imageBytes
        }
    }

    val enrichedGroups = remember(state.groups, avatarBytesByChat.toMap()) {
        state.groups.map { g ->
            val bytes = avatarBytesByChat[g.chatId]
            if (bytes != null && g.avatarBytes == null) g.copy(avatarBytes = bytes) else g
        }
    }

    LaunchedEffect(enrichedGroups, state.initialized, state.snapshot, state.totalUnreadChats, preferences, presentation, authorized) {
        runtime.render(
            state = state.copy(groups = enrichedGroups),
            config = preferences,
            presentation = presentation,
            authorized = authorized,
        )
    }
}
