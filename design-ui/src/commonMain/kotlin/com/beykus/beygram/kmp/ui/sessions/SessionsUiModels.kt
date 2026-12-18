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
)

@Immutable
data class UiSessionsState(
    val current: UiDeviceSession? = null,
    val others: List<UiDeviceSession> = emptyList(),
    val inactiveTtlDays: Int? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val targetSession: UiDeviceSession? = null,
    val confirmTerminateAll: Boolean = false,
    val actionError: String? = null,
    val uncertain: Boolean = false,
    val detailSession: UiDeviceSession? = null,
    val detailError: String? = null,
    val ttlOpen: Boolean = false,
    val ttlError: String? = null,
)

@Immutable
data class UiSessionsActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onOpenDetail: (Long) -> Unit = {},
    val onCloseDetail: () -> Unit = {},
    val onConfirmDevice: (Long) -> Unit = {},
    val onAskTerminate: (Long) -> Unit = {},
    val onAskTerminateAll: () -> Unit = {},
    val onConfirmTerminate: () -> Unit = {},
    val onDismissTerminate: () -> Unit = {},
    val onSetCalls: (Long, Boolean) -> Unit = { _, _ -> },
    val onSetSecretChats: (Long, Boolean) -> Unit = { _, _ -> },
    val onOpenTtlSheet: () -> Unit = {},
    val onCloseTtlSheet: () -> Unit = {},
    val onPickTtl: (Int) -> Unit = {},
)

@Immutable
data class UiSessionsLabels(
    val screenTitle: String = "Devices",
    val backLabel: String = "Back",
    val refreshLabel: String = "Refresh",
    val retryLabel: String = "Retry",
    val introText: String = "Your active Telegram authorizations across devices. Select any session to review details, permissions, or sign out remotely.",
    val currentDeviceGroup: String = "This Device",
    val otherDevicesPrefix: String = "Active Sessions",
    val noOtherDevices: String = "No other active sessions",
    val emptySessions: String = "No active sessions found",
    val autoTerminateGroup: String = "Automatically Terminate",
    val autoTerminateTitle: String = "If inactive for",
    val autoTerminateNote: String = "Telegram automatically signs out devices inactive longer than the selected duration.",
    val unknownValue: String = "Not specified",
    val terminateAllButton: String = "Terminate All Other Sessions",
    val terminateSessionTitle: String = "Terminate session?",
    val terminateAllTitle: String = "Terminate all other sessions?",
    val terminateWarning: String = "This device will be signed out and will need to sign in again.",
    val terminateAllWarning: String = "All other signed-in devices will be logged out immediately.",
    val confirmButton: String = "Terminate",
    val cancelButton: String = "Cancel",
    val closeButton: String = "Close",
    val unconfirmedBanner: String = "Unconfirmed sign-in from a new device. Review details before trusting.",
    val passwordPendingBanner: String = "Waiting for two-step verification password on this device.",
    val confirmItIsMeButton: String = "Yes, it's me",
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
    val ttlWeek: String = "1 week",
    val ttlMonth: String = "1 month",
    val ttlThreeMonths: String = "3 months",
    val ttlSixMonths: String = "6 months",
    val ttlYear: String = "1 year",
    val ttlDaysSuffix: String = "days",
) {
    fun ttlLabel(days: Int): String = when (days) {
        7 -> ttlWeek
        30 -> ttlMonth
        90 -> ttlThreeMonths
        180 -> ttlSixMonths
        365 -> ttlYear
        else -> "$days $ttlDaysSuffix"
    }

    companion object {
        val English = UiSessionsLabels()

        val Russian = UiSessionsLabels(
            screenTitle = "Устройства",
            backLabel = "Назад",
            refreshLabel = "Обновить",
            retryLabel = "Повторить",
            introText = "Ваши активные авторизации Telegram на устройствах. Выберите сеанс, чтобы посмотреть сведения, разрешения или завершить его удалённо.",
            currentDeviceGroup = "Это устройство",
            otherDevicesPrefix = "Активные сеансы",
            noOtherDevices = "Нет других активных сеансов",
            emptySessions = "Активные сеансы не найдены",
            autoTerminateGroup = "Автозавершение",
            autoTerminateTitle = "Если неактивно",
            autoTerminateNote = "Telegram автоматически завершает сеансы устройств, неактивных дольше выбранного срока.",
            unknownValue = "Не указано",
            terminateAllButton = "Завершить все другие сеансы",
            terminateSessionTitle = "Завершить сеанс?",
            terminateAllTitle = "Завершить все другие сеансы?",
            terminateWarning = "Это устройство будет разлогинено, и потребуется войти снова.",
            terminateAllWarning = "Все другие устройства будут немедленно разлогинены.",
            confirmButton = "Завершить",
            cancelButton = "Отмена",
            closeButton = "Закрыть",
            unconfirmedBanner = "Неподтверждённый вход с нового устройства. Проверьте сведения, прежде чем доверять ему.",
            passwordPendingBanner = "Ожидается ввод пароля двухэтапной аутентификации на этом устройстве.",
            confirmItIsMeButton = "Да, это я",
            terminateSessionButton = "Завершить сеанс",
            detailModel = "Устройство",
            detailType = "Тип платформы",
            detailSystem = "Система",
            detailApp = "Клиент",
            detailLoggedIn = "Первый вход",
            detailLastActive = "Последняя активность",
            detailIp = "IP-адрес",
            detailLocation = "Местоположение",
            locationNote = "Местоположение и IP показывают, где была создана авторизация, а не отслеживание в реальном времени.",
            permissionsTitle = "Разрешения",
            permissionCalls = "Принимать звонки",
            permissionSecretChats = "Принимать секретные чаты",
            ttlWeek = "1 неделя",
            ttlMonth = "1 месяц",
            ttlThreeMonths = "3 месяца",
            ttlSixMonths = "6 месяцев",
            ttlYear = "1 год",
            ttlDaysSuffix = "дн.",
        )
    }
}
