package com.beykus.beygram.kmp.sessions

import androidx.compose.runtime.Composable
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
    labels: UiSessionsLabels = UiSessionsLabels.Russian,
) {
    val scope = rememberCoroutineScope()
    val controller = remember(repository) { SessionsController(repository, scope) }

    LaunchedEffect(controller) { controller.refresh() }

    ActiveSessionsScreen(
        state = controller.toUiState(),
        actions = UiSessionsActions(
            onBack = onBack,
            onRefresh = controller::refresh,
            onOpenDetail = controller::openDetail,
            onCloseDetail = controller::closeDetail,
            onConfirmDevice = controller::confirmThisDevice,
            onAskTerminate = controller::askTerminate,
            onAskTerminateAll = controller::askTerminateAll,
            onConfirmTerminate = controller::terminateConfirmed,
            onDismissTerminate = controller::closeTerminateDialog,
            onSetCalls = controller::setCalls,
            onSetSecretChats = controller::setSecretChats,
            onOpenTtlSheet = controller::openTtlSheet,
            onCloseTtlSheet = controller::closeTtlSheet,
            onPickTtl = controller::applyTtl,
        ),
        modifier = modifier,
        labels = labels,
    )
}

internal fun SessionsController.toUiState(): UiSessionsState {
    val current = currentSession?.toUi(::titleFor)
    val others = otherSessions.map { it.toUi(::titleFor) }
    val detail = detailSession?.toUi(::titleFor)
    val target = chosenTerminationSession?.toUi(::titleFor)
    return UiSessionsState(
        current = current,
        others = others,
        inactiveTtlDays = inactiveTtlDays,
        loading = loading,
        busy = busy,
        error = error,
        targetSession = target,
        confirmTerminateAll = confirmTerminateAll,
        actionError = actionError,
        uncertain = uncertain,
        detailSession = detail,
        detailError = detailError,
        ttlOpen = ttlOpen,
        ttlError = ttlError,
    )
}

private fun DeviceSession.toUi(titleOf: (DeviceSession) -> String): UiDeviceSession {
    val appPart = listOf(application, applicationVersion).filter { it.isNotBlank() }.joinToString(" ")
    val sysPart = listOf(platform, systemVersion).filter { it.isNotBlank() }.joinToString(" ")
    val subtitle = listOf(appPart, sysPart).filter { it.isNotBlank() }.joinToString(" · ")
    val statusText = when {
        current -> "Это устройство"
        unconfirmed -> "Не подтверждено"
        passwordPending -> "Требуется пароль 2FA"
        else -> null
    }
    val officialSuffix = if (officialApplication) "Официальное" else "Стороннее"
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
        ip = ip,
        location = location,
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
