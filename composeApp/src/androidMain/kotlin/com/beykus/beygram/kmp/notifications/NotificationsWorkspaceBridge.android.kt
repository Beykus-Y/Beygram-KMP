package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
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
    authEpoch: Long,
) {
    val context = LocalContext.current
    val runtime = remember(context) { AndroidNotificationRuntime.get(context) }
    val state by controller.notificationsState.collectAsState()
    val presentation by controller.notificationPresentation.collectAsState()
    val verified by controller.notificationIdentityVerified?.collectAsState()
        ?: remember { mutableStateOf(true) }
    val owner by controller.notificationOwner?.collectAsState() ?: remember { mutableStateOf<NotificationOwner?>(null) }
    val retired by controller.notificationSessionRetired?.collectAsState() ?: remember { mutableStateOf(false) }
    val revision by runtime.revision.collectAsState()
    val visible = authorized && verified && owner?.userId?.let { it > 0 } == true && owner?.authEpoch == authEpoch && !retired
    val avatarBytes = remember(controller, mediaGateway, visible, authEpoch, owner) {
        mutableStateMapOf<NotificationAvatarKey, ByteArray>()
    }

    DisposableEffect(runtime, controller, authEpoch) {
        runtime.attachController(controller, authEpoch)
        onDispose { runtime.detachController(controller, authEpoch) }
    }

    // A changed file/revision or revoked grant cannot reuse the previous chat's bytes.
    // The effect is cancelled on session/auth/grant changes; never cache a failed load.
    LaunchedEffect(state.groups, mediaGateway, visible, authEpoch, owner) {
        val wanted = state.groups.mapNotNull { notificationAvatarKey(it, visible, authEpoch) }.toSet()
        avatarBytes.keys.filterNot { it in wanted }.forEach { avatarBytes.remove(it) }
        if (!visible || mediaGateway == null) return@LaunchedEffect
        for (key in wanted) {
            if (avatarBytes.containsKey(key)) continue
            val cached = withTimeoutOrNull(3_000) {
                mediaGateway.transferMedia(key.ref)
                    .firstOrNull { it is ChatMediaTransfer.Cached } as? ChatMediaTransfer.Cached
            }
            cached?.imageBytes?.let { avatarBytes[key] = it }
        }
    }

    val enrichedGroups = remember(state.groups, avatarBytes.toMap(), visible, authEpoch) {
        state.groups.map { notificationWithAvatar(it, visible, authEpoch, avatarBytes) }
    }

    LaunchedEffect(enrichedGroups, state.initialized, state.snapshot, state.totalUnreadChats, preferences, presentation, authorized, verified, authEpoch, owner, retired, revision) {
        runtime.render(
            state = state.copy(groups = enrichedGroups),
            config = preferences,
            presentation = presentation,
            authorized = authorized,
            identityVerified = verified,
            authEpoch = authEpoch,
            controller = controller,
            expectedOwner = owner,
        )
    }
}
