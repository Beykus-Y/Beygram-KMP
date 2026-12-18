package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.ChatMediaGateway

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
    val session = state.session?.takeIf { authorized && preferences.enabled }
    val owner = remember(runtime, controller, session) { Any() }

    DisposableEffect(runtime, owner, session) {
        if (session != null) runtime.attach(owner, controller, session)
        onDispose { runtime.detach(owner) }
    }

    LaunchedEffect(owner, state, preferences, presentation, session) {
        if (session != null) runtime.render(owner, controller, state, preferences, presentation)
    }
}
