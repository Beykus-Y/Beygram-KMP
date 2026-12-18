package com.beykus.beygram.kmp.ui.sessions

import androidx.compose.runtime.Immutable

enum class UiSessionDeviceKind {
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

@Immutable
data class UiDeviceSession(
    val id: Long,
    val current: Boolean,
    val kind: UiSessionDeviceKind,
    val title: String,
    val subtitle: String,
    val activityText: String,
    val statusText: String? = null,
    val device: String = "",
    val kindLabel: String = "",
    val systemText: String = "",
    val applicationLine: String = "",
    val loggedInText: String = "",
    val lastActiveText: String = "",
    val ip: String = "",
    val location: String = "",
    val unconfirmed: Boolean = false,
    val passwordPending: Boolean = false,
    val canAcceptCalls: Boolean = true,
    val canAcceptSecretChats: Boolean = true,
) {
    override fun toString(): String = "UiDeviceSession(redacted)"
}

@Immutable
data class UiSessionsState(
    val current: UiDeviceSession? = null,
    val others: List<UiDeviceSession> = emptyList(),
    val inactiveTtlDays: Int? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val targetSession: UiDeviceSession? = null,
    val canTerminate: Boolean = false,
    val detailSession: UiDeviceSession? = null,
    val revocationNotice: String? = null,
)

@Immutable
data class UiSessionsActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpenDetail: (Long) -> Unit = {},
    val onCloseDetail: () -> Unit = {},
    val onAskTerminate: (Long) -> Unit = {},
    val onConfirmTerminate: () -> Unit = {},
    val onDismissTerminate: () -> Unit = {},
)

@Immutable
data class UiSessionsLabels(
    val screenTitle: String = "Devices",
    val backLabel: String = "Back",
    val refreshLabel: String = "Refresh",
    val retryLabel: String = "Retry",
    val introText: String = "Your active Telegram authorizations across devices. Review device details and sign out a specific other device.",
    val currentDeviceGroup: String = "This Device",
    val otherDevicesPrefix: String = "Active Sessions",
    val noOtherDevices: String = "No other active sessions",
    val emptySessions: String = "No active sessions found",
    val autoTerminateGroup: String = "Automatically Terminate",
    val autoTerminateTitle: String = "If inactive for",
    val unknownValue: String = "Not specified",
    val terminateSessionTitle: String = "Terminate session?",
    val terminateWarning: String = "The selected device will be signed out and will need to sign in again.",
    val confirmButton: String = "Terminate",
    val cancelButton: String = "Cancel",
    val closeButton: String = "Close",
    val unconfirmedBanner: String = "Unconfirmed sign-in from a new device. Review details before trusting.",
    val passwordPendingBanner: String = "Waiting for two-step verification password on this device.",
    val terminateSessionButton: String = "Terminate Session",
    val detailModel: String = "Device",
    val detailType: String = "Platform type",
    val detailSystem: String = "System",
    val detailApp: String = "Client",
    val detailLoggedIn: String = "First sign-in",
    val detailLastActive: String = "Last active",
    val detailIp: String = "IP address",
    val detailLocation: String = "Location",
    val locationNote: String = "Location and IP reflect where the authorization was created, not live tracking.",
    val permissionsTitle: String = "Permissions",
    val permissionCalls: String = "Accept calls",
    val permissionSecretChats: String = "Accept secret chats",
    val permissionAllowed: String = "Allowed",
    val permissionDisabled: String = "Disabled",
) {
    fun ttlLabel(days: Int): String = when (days) {
        7 -> "1 week"
        30 -> "1 month"
        90 -> "3 months"
        180 -> "6 months"
        365 -> "1 year"
        else -> "$days days"
    }

    companion object {
        val English = UiSessionsLabels()
    }
}
