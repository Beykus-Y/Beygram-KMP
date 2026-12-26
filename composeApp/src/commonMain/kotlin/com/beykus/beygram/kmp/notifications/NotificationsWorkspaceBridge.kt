package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import com.beykus.beygram.kmp.ChatMediaGateway

/**
 * Isolated platform bridge connecting [NotificationsController] to Android NotificationManager
 * or Desktop SystemTray + OS notifications.
 */
@Composable
expect fun NotificationsWorkspaceHost(
    controller: NotificationsController,
    authorized: Boolean,
    mediaGateway: ChatMediaGateway? = null,
    preferences: NotificationPreferences = NotificationPreferences(),
    onOpenWindow: () -> Unit = {},
    onExitApplication: () -> Unit = {},
    authEpoch: Long = 0L,
)
