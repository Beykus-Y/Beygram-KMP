package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import com.beykus.beygram.kmp.ChatMediaGateway

@Composable
actual fun NotificationsWorkspaceHost(
    controller: NotificationsController,
    authorized: Boolean,
    mediaGateway: ChatMediaGateway?,
    preferences: NotificationPreferences,
    onOpenWindow: () -> Unit,
    onExitApplication: () -> Unit,
    authEpoch: Long,
) = Unit
