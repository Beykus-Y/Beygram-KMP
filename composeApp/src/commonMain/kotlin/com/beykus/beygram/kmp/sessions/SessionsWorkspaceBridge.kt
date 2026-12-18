package com.beykus.beygram.kmp.sessions

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.sessions.ActiveSessionsScreen
import com.beykus.beygram.kmp.ui.sessions.UiDeviceSession
import com.beykus.beygram.kmp.ui.sessions.UiSessionDeviceKind
import com.beykus.beygram.kmp.ui.sessions.UiSessionsActions
import com.beykus.beygram.kmp.ui.sessions.UiSessionsLabels
import com.beykus.beygram.kmp.ui.sessions.UiSessionsState

/**
 * Drop-in Compose bridge wiring [SessionsRepository], [SessionsController], and [ActiveSessionsScreen].
 */
@Composable
fun ActiveSessionsWorkspaceScreen(
    repository: SessionsRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    labels: UiSessionsLabels = UiSessionsLabels.English,
) {
    val scope = rememberCoroutineScope()
    val controller = remember(repository) { SessionsController(repository, scope) }

    val revocation by repository.revocation.collectAsState()
    LaunchedEffect(controller, revocation) {
        if (!revocation.inFlight) controller.refresh()
    }

    ActiveSessionsScreen(
        state = controller.toUiState(revocation),
        actions = UiSessionsActions(
            onBack = onBack,
            onRefresh = controller::refresh,
            onOpenDetail = controller::openDetail,
            onCloseDetail = controller::closeDetail,
            onAskTerminate = controller::askTerminate,
            onConfirmTerminate = controller::terminateConfirmed,
            onDismissTerminate = controller::closeTerminateDialog,
        ),
        modifier = modifier,
        labels = labels,
    )
}

internal fun SessionsController.toUiState(revocation: RevocationState): UiSessionsState {
    val current = currentSession?.toUi(::titleFor)
    val others = otherSessions.map { it.toUi(::titleFor) }
    val detail = detailSession?.toUi(::titleFor, includeNetworkDetails = true)
    val target = chosenTerminationSession?.toUi(::titleFor)
    return UiSessionsState(
        current = current,
        others = others,
        inactiveTtlDays = inactiveTtlDays,
        loading = loading,
        busy = revocation.inFlight,
        error = error,
        targetSession = target,
        canTerminate = revocation.canStart && !loading && error == null,
        detailSession = detail,
        revocationNotice = when (revocation) {
            RevocationState.Idle, RevocationState.CheckingTarget, RevocationState.Sent -> null
            RevocationState.TakingLonger -> "Telegram is still processing the request. Don't submit it again."
            RevocationState.Verified -> "Telegram confirmed that the device is signed out."
            RevocationState.TargetUnavailable -> "The selected device could not be verified. No sign-out request was sent."
            RevocationState.AwaitingVerification -> "The result is not yet verified. Refresh devices before taking another action."
        },
    )
}

private fun DeviceSession.toUi(titleOf: (DeviceSession) -> String, includeNetworkDetails: Boolean = false): UiDeviceSession {
    val appPart = listOf(application, applicationVersion).filter { it.isNotBlank() }.joinToString(" ")
    val sysPart = listOf(platform, systemVersion).filter { it.isNotBlank() }.joinToString(" ")
    val subtitle = listOf(appPart, sysPart).filter { it.isNotBlank() }.joinToString(" · ")
    val statusText = when {
        current -> "This device"
        unconfirmed -> "Unconfirmed"
        passwordPending -> "2FA password required"
        else -> null
    }
    val officialSuffix = if (officialApplication) "Official" else "Third-party"
    val appLine = if (appPart.isBlank()) "" else "$appPart · $officialSuffix"
    return UiDeviceSession(
        id = id,
        current = current,
        kind = kind.toUi(),
        title = titleOf(this),
        subtitle = subtitle,
        activityText = formatSessionRelativeActivity(lastActive),
        statusText = statusText,
        device = device,
        kindLabel = kind.name,
        systemText = sysPart,
        applicationLine = appLine,
        loggedInText = formatSessionTimestamp(logInDate),
        lastActiveText = formatSessionTimestamp(lastActive),
        ip = if (includeNetworkDetails) ip else "",
        location = if (includeNetworkDetails) location else "",
        unconfirmed = unconfirmed,
        passwordPending = passwordPending,
        canAcceptCalls = canAcceptCalls,
        canAcceptSecretChats = canAcceptSecretChats,
    )
}

private fun SessionDeviceKind.toUi(): UiSessionDeviceKind = when (this) {
    SessionDeviceKind.Android -> UiSessionDeviceKind.Android
    SessionDeviceKind.IPhone -> UiSessionDeviceKind.IPhone
    SessionDeviceKind.IPad -> UiSessionDeviceKind.IPad
    SessionDeviceKind.Mac -> UiSessionDeviceKind.Mac
    SessionDeviceKind.Apple -> UiSessionDeviceKind.Apple
    SessionDeviceKind.Windows -> UiSessionDeviceKind.Windows
    SessionDeviceKind.Linux -> UiSessionDeviceKind.Linux
    SessionDeviceKind.Xbox -> UiSessionDeviceKind.Xbox
    SessionDeviceKind.Browser -> UiSessionDeviceKind.Browser
    SessionDeviceKind.Unknown -> UiSessionDeviceKind.Unknown
}
