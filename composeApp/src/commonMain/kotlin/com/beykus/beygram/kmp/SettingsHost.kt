package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.notifications.TriggerWordsSettings
import com.beykus.beygram.kmp.notifications.triggerWordsSupported
import com.beykus.beygram.kmp.proxy.ProxyWorkspaceHost
import com.beykus.beygram.kmp.sessions.ActiveSessionsWorkspaceScreen
import com.beykus.beygram.kmp.storage.StorageSettingsWorkspaceScreen
import com.beykus.beygram.kmp.ui.WorkspaceSwitch
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface

private enum class SettingsSubScreen { Storage, Sessions, Proxy, Ghost, GhostExceptions, Notifications }

@Composable
internal fun WorkspaceSettingsDialog(
    gateway: Telegram,
    notificationPreferences: NotificationPreferences,
    onNotificationPreferencesChange: (NotificationPreferences) -> Unit,
    openAppearance: () -> Unit,
    onCheckUpdates: (() -> Unit)? = null,
    showProxyOverride: Boolean? = null,
    onDismiss: () -> Unit,
) {
    var subScreen by remember { mutableStateOf<SettingsSubScreen?>(null) }
    var compactDialog by remember { mutableStateOf(false) }
    var compactQuery by remember { mutableStateOf("") }
    val tdGateway = gateway as? TdGateway
    val storageAndSessions = tdGateway?.storageAndSessions
    val ghostOwner = tdGateway?.notificationOwner?.collectAsState()?.value
    fun backFromGhostExceptions() { subScreen = if (compactDialog) SettingsSubScreen.Ghost else null }
    val openGhostExceptions: (() -> Unit)? = tdGateway?.let {
        { subScreen = SettingsSubScreen.GhostExceptions }
    }
    val hasTriggerWords = tdGateway != null && triggerWordsSupported
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(
        when {
            geometry.classic -> 8.dp
            geometry.tonal -> 28.dp
            else -> 24.dp
        },
    )

    val openAppearanceFromSettings = {
        onDismiss()
        openAppearance()
    }

    val content: @Composable (Boolean) -> Unit = { compact ->
        when (subScreen) {
            SettingsSubScreen.Storage -> if (storageAndSessions != null) {
                StorageSettingsWorkspaceScreen(
                    repository = storageAndSessions.storage,
                    onBack = { subScreen = null },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SideEffect { subScreen = null }
            }
            SettingsSubScreen.Sessions -> if (storageAndSessions != null) {
                ActiveSessionsWorkspaceScreen(
                    repository = storageAndSessions.sessions,
                    onBack = { subScreen = null },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SideEffect { subScreen = null }
            }
            SettingsSubScreen.Proxy -> if (tdGateway != null) {
                ProxyWorkspaceHost(
                    gateway = tdGateway,
                    onBack = { subScreen = null },
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                SideEffect { subScreen = null }
            }
            SettingsSubScreen.Ghost -> {
                val ghost = gateway.ghost
                if (compact && ghost != null) CompactGhostSettings(ghost, onBack = { subScreen = null },
                    onOpenExceptions = openGhostExceptions, exceptionOwner = ghostOwner?.userId)
                else SideEffect { subScreen = null }
            }
            SettingsSubScreen.GhostExceptions -> {
                if (tdGateway != null) GhostExceptionsSettings(tdGateway, ::backFromGhostExceptions)
                else SideEffect { backFromGhostExceptions() }
            }
            SettingsSubScreen.Notifications -> {
                if (compact) CompactNotificationSettings(
                    preferences = notificationPreferences,
                    onChange = onNotificationPreferencesChange,
                    onBack = { subScreen = null },
                    extraContent = if (tdGateway != null && hasTriggerWords) ({ TriggerWordsSettings(tdGateway) }) else null,
                ) else SideEffect { subScreen = null }
            }
            null -> if (compact) CompactSettingsRoot(
                hasGhost = gateway.ghost != null,
                hasTriggerWords = hasTriggerWords,
                hasStorageAndSessions = storageAndSessions != null,
                // The old override is a wide screenshot fixture only: never
                // offer an actionable network destination without its gateway.
                hasProxy = tdGateway != null && showProxyOverride != false,
                query = compactQuery,
                onQueryChange = { compactQuery = it },
                onOpenGhost = { subScreen = SettingsSubScreen.Ghost },
                onOpenNotifications = { subScreen = SettingsSubScreen.Notifications },
                onOpenStorage = { subScreen = SettingsSubScreen.Storage },
                onOpenSessions = { subScreen = SettingsSubScreen.Sessions },
                onOpenProxy = { subScreen = SettingsSubScreen.Proxy },
                onOpenAppearance = openAppearanceFromSettings,
                onCheckUpdates = onCheckUpdates,
                onDismiss = onDismiss,
            ) else SettingsMainContent(
                ghost = gateway.ghost,
                ghostExceptionOwner = ghostOwner?.userId,
                onOpenGhostExceptions = openGhostExceptions,
                hasStorageAndSessions = storageAndSessions != null,
                hasProxy = showProxyOverride ?: (tdGateway != null),
                triggerGateway = tdGateway,
                notificationPreferences = notificationPreferences,
                onNotificationPreferencesChange = onNotificationPreferencesChange,
                onOpenStorage = { subScreen = SettingsSubScreen.Storage },
                onOpenSessions = { subScreen = SettingsSubScreen.Sessions },
                onOpenProxy = { subScreen = SettingsSubScreen.Proxy },
                onOpenAppearance = openAppearanceFromSettings,
                onCheckUpdates = onCheckUpdates,
                onDismiss = onDismiss,
            )
        }
    }

    Dialog(
        onDismissRequest = {
            // Modal owns Android Back; do not close the settings root before
            // the visible compact subpage. Desktop dismissal stays unchanged.
            if (subScreen == SettingsSubScreen.GhostExceptions) backFromGhostExceptions()
            else if (compactDialog && subScreen != null) subScreen = null else onDismiss()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            val compact = maxWidth < 880.dp
            SideEffect { compactDialog = compact }
            if (compact) {
                Box(Modifier.fillMaxSize().background(compactSettingsColors().canvas)
                    .testTag("settingsCompactSurface")) {
                    content(true)
                }
            } else {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier
                            .widthIn(max = 520.dp)
                            .fillMaxWidth()
                            .heightIn(max = 720.dp)
                            .workspaceSurface(shape, p.panel, outline = geometry.classic, elevated = geometry.glass)
                            .testTag("settingsWideDialog"),
                    ) {
                        content(false)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSection(
    content: @Composable ColumnScope.() -> Unit,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    if (geometry.classic) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    } else {
        val shape = RoundedCornerShape(geometry.cardRadius)
        Column(
            Modifier.fillMaxWidth().workspaceSurface(shape, p.card, elevated = geometry.glass).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
private fun SettingsMainContent(
    ghost: GhostModeController?,
    ghostExceptionOwner: Long?,
    onOpenGhostExceptions: (() -> Unit)?,
    triggerGateway: TdGateway?,
    hasStorageAndSessions: Boolean,
    hasProxy: Boolean,
    notificationPreferences: NotificationPreferences,
    onNotificationPreferencesChange: (NotificationPreferences) -> Unit,
    onOpenStorage: () -> Unit,
    onOpenSessions: () -> Unit,
    onOpenProxy: () -> Unit,
    onOpenAppearance: () -> Unit,
    onCheckUpdates: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Настройки", modifier = Modifier.weight(1f), color = p.text, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            TextButton(onClick = onDismiss) { Text("Готово", color = p.accent) }
        }
        if (geometry.dividers) HorizontalDivider(color = p.line)
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ghost != null) {
                GhostModeSection(ghost, ghostExceptionOwner, onOpenGhostExceptions)
                if (geometry.dividers) HorizontalDivider(color = p.line)
            }

            if (hasStorageAndSessions) {
                SettingsSection {
                    Text("Данные и безопасность", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenStorage) { Text("Хранилище и кэш") }
                        OutlinedButton(onClick = onOpenSessions) { Text("Активные сеансы") }
                        if (hasProxy) OutlinedButton(onClick = onOpenProxy) { Text("Прокси") }
                    }
                }
                if (geometry.dividers) HorizontalDivider(color = p.line)
            } else if (hasProxy) {
                SettingsSection {
                    Text("Сеть", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    OutlinedButton(onClick = onOpenProxy) { Text("Прокси") }
                }
                if (geometry.dividers) HorizontalDivider(color = p.line)
            }

            SettingsSection {
                Text("Уведомления", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                SettingsSwitchRow(
                    label = "Включить уведомления",
                    checked = notificationPreferences.enabled,
                    onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(enabled = it)) },
                )
                SettingsSwitchRow(
                    label = "Превью сообщений",
                    checked = notificationPreferences.previews,
                    onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(previews = it)) },
                )
                SettingsSwitchRow(
                    label = "Фоновые оповещения",
                    checked = notificationPreferences.background,
                    onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(background = it)) },
                )
                triggerGateway?.let { TriggerWordsSettings(it) }
            }

            if (geometry.dividers) HorizontalDivider(color = p.line)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenAppearance) { Text("Оформление") }
                if (onCheckUpdates != null) {
                    OutlinedButton(onClick = onCheckUpdates) { Text("Проверить обновления") }
                }
            }
        }
    }
}

@Composable
private fun GhostModeSection(ghost: GhostModeController, exceptionOwner: Long?, onOpenExceptions: (() -> Unit)?) {
    val p = workspaceColors()
    val config by ghost.state.collectAsState()
    val activePreset = config.preset
    SettingsSection {
        Text("Режим призрака", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        Text(
            "Подавлять исходящие сигналы прочтения, набора и присутствия; сохранять удалённые и изменённые сообщения в памяти.",
            color = p.muted,
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PresetChip("Обычный", activePreset == GhostPreset.Normal) { ghost.setPreset(GhostPreset.Normal) }
            PresetChip("Скрытое чтение", activePreset == GhostPreset.HiddenReading) { ghost.setPreset(GhostPreset.HiddenReading) }
            PresetChip("Максимум", activePreset == GhostPreset.Maximum) { ghost.setPreset(GhostPreset.Maximum) }
        }
        SettingsSwitchRow("Скрывать прочтение", config.hideReadReceipts) { ghost.setHideReadReceipts(it) }
        SettingsSwitchRow("Скрывать набор текста", config.hideTyping) { ghost.setHideTyping(it) }
        SettingsSwitchRow("Скрывать статус «в сети»", config.hideOnline) { ghost.setHideOnline(it) }
        SettingsSwitchRow("Скрывать открытие контента", config.hideOpenContent) { ghost.setHideOpenContent(it) }
        if (onOpenExceptions != null) OutlinedButton(onClick = onOpenExceptions,
            modifier = Modifier.testTag("settingsGhostExceptions")) {
            Text("Исключения для чатов · ${exceptionOwner?.let { config.chatExceptionsFor(it).size } ?: 0}")
        }
        SettingsSwitchRow("Сохранять удалённые сообщения", config.preserveDeletedMessages) { ghost.setPreserveDeletedMessages(it) }
        SettingsSwitchRow("Сохранять изменённые сообщения", config.preserveEditedMessages) { ghost.setPreserveEditedMessages(it) }
        if (config == GhostModeConfig.Normal) {
            Text("Пресет: Обычный (стандартное поведение TDLib)", color = p.muted, style = MaterialTheme.typography.labelSmall)
        } else if (activePreset == GhostPreset.Custom) {
            Text("Пресет: Пользовательский", color = p.accent, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun PresetChip(label: String, selected: Boolean, onClick: () -> Unit) {
    if (selected) {
        Button(onClick = onClick) { Text(label) }
    } else {
        OutlinedButton(onClick = onClick) { Text(label) }
    }
}

@Composable
private fun SettingsSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val p = workspaceColors()
    Row(
        Modifier.fillMaxWidth().heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), color = p.text, style = MaterialTheme.typography.bodyMedium)
        WorkspaceSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
