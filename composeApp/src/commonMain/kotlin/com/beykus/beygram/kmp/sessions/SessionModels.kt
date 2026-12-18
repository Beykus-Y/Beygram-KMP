package com.beykus.beygram.kmp.sessions

import io.xbot.tdlib.api.Session
import io.xbot.tdlib.api.SessionDeviceType
import io.xbot.tdlib.api.SessionDeviceTypeAndroid
import io.xbot.tdlib.api.SessionDeviceTypeApple
import io.xbot.tdlib.api.SessionDeviceTypeBrave
import io.xbot.tdlib.api.SessionDeviceTypeChrome
import io.xbot.tdlib.api.SessionDeviceTypeEdge
import io.xbot.tdlib.api.SessionDeviceTypeFirefox
import io.xbot.tdlib.api.SessionDeviceTypeIpad
import io.xbot.tdlib.api.SessionDeviceTypeIphone
import io.xbot.tdlib.api.SessionDeviceTypeLinux
import io.xbot.tdlib.api.SessionDeviceTypeMac
import io.xbot.tdlib.api.SessionDeviceTypeOpera
import io.xbot.tdlib.api.SessionDeviceTypeSafari
import io.xbot.tdlib.api.SessionDeviceTypeUbuntu
import io.xbot.tdlib.api.SessionDeviceTypeVivaldi
import io.xbot.tdlib.api.SessionDeviceTypeWindows
import io.xbot.tdlib.api.SessionDeviceTypeXbox
import io.xbot.tdlib.api.Sessions
import kotlinx.coroutines.withTimeoutOrNull

enum class SessionDeviceKind {
    Android,
    IPhone,
    IPad,
    Mac,
    Apple,
    Windows,
    Linux,
    Xbox,
    Browser,
    Unknown,
}

data class DeviceSession(
    val id: Long,
    val current: Boolean,
    val kind: SessionDeviceKind,
    val device: String,
    val platform: String,
    val systemVersion: String,
    val application: String,
    val applicationVersion: String,
    val officialApplication: Boolean,
    val location: String,
    val ip: String,
    val logInDate: Long,
    val lastActive: Long,
    val unconfirmed: Boolean,
    val passwordPending: Boolean,
    val canAcceptCalls: Boolean,
    val canAcceptSecretChats: Boolean,
)

data class ActiveSessions(
    val sessions: List<DeviceSession>,
    val inactiveSessionTtlDays: Int,
)

internal fun sessionDeviceKindOf(type: SessionDeviceType?): SessionDeviceKind = when (type) {
    is SessionDeviceTypeAndroid -> SessionDeviceKind.Android
    is SessionDeviceTypeIphone -> SessionDeviceKind.IPhone
    is SessionDeviceTypeIpad -> SessionDeviceKind.IPad
    is SessionDeviceTypeMac -> SessionDeviceKind.Mac
    is SessionDeviceTypeApple -> SessionDeviceKind.Apple
    is SessionDeviceTypeWindows -> SessionDeviceKind.Windows
    is SessionDeviceTypeLinux,
    is SessionDeviceTypeUbuntu,
    -> SessionDeviceKind.Linux

    is SessionDeviceTypeXbox -> SessionDeviceKind.Xbox
    is SessionDeviceTypeBrave,
    is SessionDeviceTypeChrome,
    is SessionDeviceTypeEdge,
    is SessionDeviceTypeFirefox,
    is SessionDeviceTypeOpera,
    is SessionDeviceTypeSafari,
    is SessionDeviceTypeVivaldi,
    -> SessionDeviceKind.Browser

    else -> SessionDeviceKind.Unknown
}

internal fun deviceSessionOf(session: Session): DeviceSession = DeviceSession(
    id = session.id,
    current = session.isCurrent,
    kind = sessionDeviceKindOf(session.deviceType),
    device = session.deviceModel,
    platform = session.platform,
    systemVersion = session.systemVersion,
    application = session.applicationName,
    applicationVersion = session.applicationVersion,
    officialApplication = session.isOfficialApplication,
    location = session.location,
    ip = session.ipAddress,
    logInDate = session.logInDate.toLong(),
    lastActive = session.lastActiveDate.toLong(),
    unconfirmed = session.isUnconfirmed,
    passwordPending = session.isPasswordPending,
    canAcceptCalls = session.canAcceptCalls,
    canAcceptSecretChats = session.canAcceptSecretChats,
)

internal fun activeSessionsOf(sessions: Sessions): ActiveSessions = ActiveSessions(
    sessions = sessions.sessions.map(::deviceSessionOf),
    inactiveSessionTtlDays = sessions.inactiveSessionTtlDays,
)

internal const val SESSION_LOAD_TIMEOUT_MS = 20_000L
internal const val SESSION_ACTION_TIMEOUT_MS = 25_000L

internal sealed interface SessionAwait<out T> {
    data class Completed<T>(val result: Result<T>) : SessionAwait<T>
    data object TimedOut : SessionAwait<Nothing>
}

internal suspend fun <T> awaitSessionRequest(
    timeoutMs: Long,
    request: suspend () -> Result<T>,
): SessionAwait<T> {
    require(timeoutMs > 0)
    return withTimeoutOrNull(timeoutMs) { SessionAwait.Completed(request()) } ?: SessionAwait.TimedOut
}

expect fun formatSessionTimestamp(epochSeconds: Long): String

expect fun formatSessionRelativeActivity(epochSeconds: Long): String
