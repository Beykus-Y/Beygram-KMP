package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.proxy.ProxyWorkspaceHost
import com.beykus.beygram.kmp.sessions.ActiveSessionsWorkspaceScreen
import com.beykus.beygram.kmp.storage.StorageSettingsWorkspaceScreen
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors

private enum class SettingsSubScreen { Storage, Sessions, Proxy }

@Composable
internal fun WorkspaceSettingsDialog(
    gateway: Telegram,
    notificationPreferences: NotificationPreferences,
    onNotificationPreferencesChange: (NotificationPreferences) -> Unit,
    openAppearance: () -> Unit,
    onCheckUpdates: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    var subScreen by remember { mutableStateOf<SettingsSubScreen?>(null) }
    val tdGateway = gateway as? TdGateway
    val storageAndSessions = tdGateway?.storageAndSessions

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val scheme = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .widthIn(max = 680.dp)
                .heightIn(max = 760.dp)
                .padding(vertical = 16.dp),
            shape = MaterialTheme.shapes.large,
            color = scheme.surface,
        ) {
            when (subScreen) {
                SettingsSubScreen.Storage -> if (storageAndSessions != null) {
                    StorageSettingsWorkspaceScreen(
                        repository = storageAndSessions.storage,
                        onBack = { subScreen = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    subScreen = null
                }
                SettingsSubScreen.Sessions -> if (storageAndSessions != null) {
                    ActiveSessionsWorkspaceScreen(
                        repository = storageAndSessions.sessions,
                        onBack = { subScreen = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    subScreen = null
                }
                SettingsSubScreen.Proxy -> if (tdGateway != null) {
                    ProxyWorkspaceHost(
                        gateway = tdGateway,
                        onBack = { subScreen = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    subScreen = null
                }
                null -> SettingsMainContent(
                    ghost = gateway.ghost,
                    hasStorageAndSessions = storageAndSessions != null,
                    hasProxy = tdGateway != null,
                    notificationPreferences = notificationPreferences,
                    onNotificationPreferencesChange = onNotificationPreferencesChange,
                    onOpenStorage = { subScreen = SettingsSubScreen.Storage },
                    onOpenSessions = { subScreen = SettingsSubScreen.Sessions },
                    onOpenProxy = { subScreen = SettingsSubScreen.Proxy },
                    onOpenAppearance = {
                        onDismiss()
                        openAppearance()
                    },
                    onCheckUpdates = onCheckUpdates,
                    onDismiss = onDismiss,
                )
            }
        }
    }
}

@Composable
private fun SettingsMainContent(
    ghost: GhostModeController?,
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
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().workspaceChrome(WorkspaceChrome.Panel).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Settings", modifier = Modifier.weight(1f), color = p.text, style = MaterialTheme.typography.headlineSmall)
            TextButton(onClick = onDismiss) { Text("Done", color = p.accentInk) }
        }
        HorizontalDivider(color = scheme.outlineVariant)
        Column(
            Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (ghost != null) {
                GhostModeSection(ghost)
                HorizontalDivider(color = scheme.outlineVariant)
            }

            if (hasStorageAndSessions) {
                Text("Data & Security", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onOpenStorage) { Text("Storage & Cache") }
                    OutlinedButton(onClick = onOpenSessions) { Text("Active Sessions") }
                    if (hasProxy) OutlinedButton(onClick = onOpenProxy) { Text("Proxy") }
                }
                HorizontalDivider(color = scheme.outlineVariant)
            } else if (hasProxy) {
                Text("Network", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                OutlinedButton(onClick = onOpenProxy) { Text("Proxy") }
                HorizontalDivider(color = scheme.outlineVariant)
            }

            Text("Notifications", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            SettingsSwitchRow(
                label = "Enable notifications",
                checked = notificationPreferences.enabled,
                onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(enabled = it)) },
            )
            SettingsSwitchRow(
                label = "Message previews",
                checked = notificationPreferences.previews,
                onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(previews = it)) },
            )
            SettingsSwitchRow(
                label = "Background alerts",
                checked = notificationPreferences.background,
                onCheckedChange = { onNotificationPreferencesChange(notificationPreferences.copy(background = it)) },
            )

            HorizontalDivider(color = scheme.outlineVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onOpenAppearance) { Text("Appearance") }
                if (onCheckUpdates != null) {
                    OutlinedButton(onClick = onCheckUpdates) { Text("Check for updates") }
                }
            }
        }
    }
}

@Composable
private fun GhostModeSection(ghost: GhostModeController) {
    val p = workspaceColors()
    val scheme = MaterialTheme.colorScheme
    val config by ghost.state.collectAsState()
    val activePreset = config.preset
    Text("Ghost Mode & Chat Memory", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    Text(
        "Suppress outgoing privacy signals and preserve deleted/edited incoming messages in memory.",
        color = scheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        PresetChip("Normal", activePreset == GhostPreset.Normal) { ghost.setPreset(GhostPreset.Normal) }
        PresetChip("Hidden Reading", activePreset == GhostPreset.HiddenReading) { ghost.setPreset(GhostPreset.HiddenReading) }
        PresetChip("Maximum", activePreset == GhostPreset.Maximum) { ghost.setPreset(GhostPreset.Maximum) }
    }
    SettingsSwitchRow("Hide read receipts", config.hideReadReceipts) { ghost.setHideReadReceipts(it) }
    SettingsSwitchRow("Hide typing status", config.hideTyping) { ghost.setHideTyping(it) }
    SettingsSwitchRow("Hide online status", config.hideOnline) { ghost.setHideOnline(it) }
    SettingsSwitchRow("Hide content opens", config.hideOpenContent) { ghost.setHideOpenContent(it) }
    SettingsSwitchRow("Preserve deleted messages", config.preserveDeletedMessages) { ghost.setPreserveDeletedMessages(it) }
    SettingsSwitchRow("Preserve edited messages", config.preserveEditedMessages) { ghost.setPreserveEditedMessages(it) }
    if (config == GhostModeConfig.Normal) {
        Text("Preset: Normal (standard TDLib behaviour)", color = scheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
    } else if (activePreset == GhostPreset.Custom) {
        Text("Preset: Custom", color = p.accentInk, style = MaterialTheme.typography.labelSmall)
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
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, modifier = Modifier.weight(1f), color = p.text, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
