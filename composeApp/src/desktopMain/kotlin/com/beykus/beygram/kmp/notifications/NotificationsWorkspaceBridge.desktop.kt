package com.beykus.beygram.kmp.notifications

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import com.beykus.beygram.kmp.Telegram
import com.beykus.beygram.kmp.ChatMediaGateway
import com.beykus.beygram.kmp.TdGateway
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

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
    val openWindow by rememberUpdatedState(onOpenWindow)
    val exitApplication by rememberUpdatedState(onExitApplication)
    // Keep handled notification ids across a temporary hold, but never across
    // a verified identity change. Callback recomposition is not a new account.
    val trayController = remember(controller, authEpoch) {
        DesktopSystemTrayController(
            onOpenWindow = { openWindow() },
            onExitApplication = { exitApplication() },
        )
    }

    DisposableEffect(trayController) {
        trayController.install()
        onDispose { trayController.dispose() }
    }

    val state by controller.notificationsState.collectAsState()
    val presentation by controller.notificationPresentation.collectAsState()
    val verified by controller.notificationIdentityVerified?.collectAsState()
        ?: remember { mutableStateOf(true) }

    val triggerGateway = controller as? TdGateway
    val triggers = triggerGateway?.triggerWords
    val triggerState by triggers?.state?.collectAsState() ?: remember { mutableStateOf(TriggerWordsState()) }
    val triggerChanges by triggerGateway?.triggerMetadataChanges?.collectAsState()
        ?: remember { mutableStateOf(0L) }
    val latestTriggerPreferences by rememberUpdatedState(preferences)
    val latestTriggerAuthorized by rememberUpdatedState(authorized)
    val latestTriggerVerified by rememberUpdatedState(verified)
    val latestTriggerEpoch by rememberUpdatedState(authEpoch)
    LaunchedEffect(triggerState.pending,triggerState.identity,triggerState.revision,triggerChanges,
        preferences,presentation,authorized,verified,authEpoch) {
        val owner = triggerState.identity ?: return@LaunchedEffect
        if (triggerGateway == null || triggers == null) return@LaunchedEffect
        val job = currentCoroutineContext()[Job]
        fun active(alert: TriggerAlert) = job?.isActive == true && latestTriggerAuthorized &&
            latestTriggerVerified && alert.identity.epoch == latestTriggerEpoch
        val pending = triggers.takePending(owner)
        for (alert in pending) {
            currentCoroutineContext().ensureActive()
            trayController.postTriggerAlert(alert,latestTriggerPreferences,triggerGateway.notificationPresentation.value,active(alert)) {
                mayDeliverTrigger(alert,latestTriggerPreferences,triggerGateway.notificationPresentation.value,active(alert)) {
                    triggerGateway.triggerAlertStillAllowed(alert)
                }
            }
        }
        // Already posted AWT/notify-send toasts cannot be recalled here.
    }

    LaunchedEffect(state, preferences, presentation, authorized, verified, authEpoch) {
        trayController.render(
            state = state,
            preferences = preferences,
            presentation = presentation,
            authorized = authorized,
            identityVerified = verified,
            // The collected Compose snapshot may lag the live gateway.
            identityStillVerified = {
                controller.notificationIdentityVerified?.value != false &&
                    ((controller as? Telegram)?.authEpoch?.value?.let { it == authEpoch } ?: true)
            },
        )
    }
}
