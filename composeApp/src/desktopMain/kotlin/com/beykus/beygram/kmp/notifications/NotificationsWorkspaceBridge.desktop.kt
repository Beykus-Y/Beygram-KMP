package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
    val trayController = remember(controller, onOpenWindow, onExitApplication) {
        DesktopSystemTrayController(
            onOpenWindow = onOpenWindow,
            onExitApplication = onExitApplication,
        )
    }

    DisposableEffect(trayController) {
        trayController.install()
        onDispose { trayController.dispose() }
    }

    val state by controller.notificationsState.collectAsState()
    val presentation by controller.notificationPresentation.collectAsState()

    LaunchedEffect(controller, trayController, state, preferences, presentation, authorized) {
        trayController.render(
            state = state,
            preferences = preferences,
            presentation = presentation,
            authorized = authorized,
            stillCurrent = { controller.notificationsState.value === state },
        )
    }
}
