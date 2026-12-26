package com.beykus.beygram.kmp.ui.sessions

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import com.beykus.beygram.kmp.ui.workspacePalette

private val INACTIVE_TTL_OPTIONS = listOf(7, 30, 90, 180, 365)

/**
 * Isolated Active Devices / Sessions screen ready to plug into BeyGram KMP settings.
 */
@Composable
fun ActiveSessionsScreen(
    state: UiSessionsState,
    actions: UiSessionsActions,
    modifier: Modifier = Modifier,
    labels: UiSessionsLabels = UiSessionsLabels.Russian,
) {
    val p = workspacePalette.current
    val dangerColor = MaterialTheme.colorScheme.error

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(p.background),
    ) {
        Column(Modifier.fillMaxWidth().workspaceBar()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = actions.onBack) {
                    Text(labels.backLabel, color = p.accentInk)
                }
                Text(
                    text = labels.screenTitle,
                    color = p.text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                )
                TextButton(
                    onClick = actions.onRefresh,
                    enabled = !state.loading && !state.busy,
                ) {
                    Text(labels.refreshLabel, color = p.accentInk)
                }
            }
            Box(Modifier.fillMaxWidth().height(4.dp)) {
                if (state.loading || state.busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize().weight(1f),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                Text(
                    text = labels.introText,
                    color = p.muted,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            state.error?.takeIf { it.isNotBlank() }?.let { message ->
                item {
                    Surface(
                        shape = RoundedCornerShape(workspaceGeometry().cardRadius),
                        color = dangerColor.copy(alpha = 0.12f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Text(message, color = dangerColor, fontSize = 14.sp)
                            TextButton(
                                enabled = !state.loading && !state.busy,
                                onClick = actions.onRefresh,
                            ) {
                                Text(labels.retryLabel, color = p.accentInk)
                            }
                        }
                    }
                }
            }

            if (state.loading && state.current == null && state.others.isEmpty() && state.error == null) {
                item {
                    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = p.accent)
                    }
                }
            }

            if (!state.loading && state.current == null && state.others.isEmpty() && state.error == null) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(labels.emptySessions, style = MaterialTheme.typography.titleMedium, color = p.text)
                        TextButton(onClick = actions.onRefresh) { Text(labels.refreshLabel) }
                    }
                }
            }

            state.current?.let { current ->
                item {
                    SessionsGroupCard(title = labels.currentDeviceGroup) {
                        SessionRow(
                            session = current,
                            onOpen = { actions.onOpenDetail(current.id) },
                        )
                    }
                }
            }

            if (state.current != null || state.others.isNotEmpty()) {
                item {
                    SessionsGroupCard(title = "${labels.otherDevicesPrefix} (${state.others.size})") {
                        if (state.others.isEmpty()) {
                            Text(
                                text = labels.noOtherDevices,
                                color = p.muted,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            )
                        } else {
                            state.others.forEachIndexed { index, session ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        color = p.line,
                                        modifier = Modifier.padding(start = 70.dp),
                                    )
                                }
                                SessionRow(
                                    session = session,
                                    onOpen = { actions.onOpenDetail(session.id) },
                                )
                            }
                        }
                    }
                }

                item {
                    SessionsGroupCard(title = labels.autoTerminateGroup) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .clickable(
                                    enabled = !state.busy && state.inactiveTtlDays != null,
                                    role = Role.Button,
                                    onClick = actions.onOpenTtlSheet,
                                )
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(labels.autoTerminateTitle, color = p.text, fontSize = 15.sp)
                                Text(
                                    text = state.inactiveTtlDays?.let(labels::ttlLabel) ?: labels.unknownValue,
                                    color = p.muted,
                                    fontSize = 13.sp,
                                )
                            }
                            Text(">", color = p.muted, fontSize = 18.sp)
                        }
                    }
                }
            }

            if (state.others.isNotEmpty()) {
                item {
                    OutlinedButton(
                        onClick = actions.onAskTerminateAll,
                        enabled = !state.busy && !state.loading,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(labels.terminateAllButton, color = dangerColor)
                    }
                }
            }
        }
    }

    if (state.targetSession != null || state.confirmTerminateAll) {
        AlertDialog(
            onDismissRequest = { if (!state.busy) actions.onDismissTerminate() },
            title = {
                Text(if (state.confirmTerminateAll) labels.terminateAllTitle else labels.terminateSessionTitle)
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = if (state.confirmTerminateAll) {
                            "${labels.otherDevicesPrefix} (${state.others.size})"
                        } else {
                            state.targetSession?.title.orEmpty()
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(if (state.confirmTerminateAll) labels.terminateAllWarning else labels.terminateWarning)
                    state.actionError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(err, color = dangerColor)
                    }
                    if (state.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !state.busy && !state.uncertain,
                    onClick = actions.onConfirmTerminate,
                ) {
                    Text(labels.confirmButton)
                }
            },
            dismissButton = {
                TextButton(enabled = !state.busy, onClick = actions.onDismissTerminate) {
                    Text(labels.cancelButton)
                }
            },
        )
    }

    state.detailSession?.let { detail ->
        SessionDetailDialog(
            session = detail,
            busy = state.busy,
            error = state.detailError,
            labels = labels,
            onDismiss = actions.onCloseDetail,
            onConfirmDevice = { actions.onConfirmDevice(detail.id) },
            onTerminate = { actions.onAskTerminate(detail.id) },
            onSetCalls = { enabled -> actions.onSetCalls(detail.id, enabled) },
            onSetSecretChats = { enabled -> actions.onSetSecretChats(detail.id, enabled) },
        )
    }

    if (state.ttlOpen) {
        val options = state.inactiveTtlDays?.takeIf { it !in INACTIVE_TTL_OPTIONS }?.let {
            (INACTIVE_TTL_OPTIONS + it).sorted()
        } ?: INACTIVE_TTL_OPTIONS

        AlertDialog(
            onDismissRequest = { if (!state.busy) actions.onCloseTtlSheet() },
            title = { Text(labels.autoTerminateTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(labels.autoTerminateNote, color = p.muted, fontSize = 13.sp)
                    options.forEach { days ->
                        val selected = days == state.inactiveTtlDays
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectable(
                                    selected = selected,
                                    enabled = !state.busy,
                                    role = Role.RadioButton,
                                    onClick = { actions.onPickTtl(days) },
                                )
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = selected, onClick = null, enabled = !state.busy)
                            Text(
                                text = labels.ttlLabel(days),
                                color = if (selected) p.accentInk else p.text,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    state.ttlError?.takeIf { it.isNotBlank() }?.let { err ->
                        Text(err, color = dangerColor, fontSize = 13.sp)
                    }
                    if (state.busy) {
                        LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !state.busy, onClick = actions.onCloseTtlSheet) {
                    Text(labels.closeButton)
                }
            },
        )
    }
}

@Composable
private fun SessionsGroupCard(title: String, content: @Composable () -> Unit) {
    val p = workspacePalette.current
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = title,
            color = p.muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Box(
            modifier = Modifier.fillMaxWidth().workspaceSurface(
                RoundedCornerShape(workspaceGeometry().cardRadius), p.surface,
                outline = workspaceGeometry().classic, elevated = false,
            ).testTag("sessionGroupCard"),
        ) {
            Column(Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SessionRow(session: UiDeviceSession, onOpen: () -> Unit) {
    val p = workspacePalette.current
    val dangerColor = MaterialTheme.colorScheme.error
    val (pillBg, pillFg) = when {
        session.current -> p.selection to p.accentInk
        session.unconfirmed -> dangerColor.copy(alpha = 0.14f) to dangerColor
        else -> p.soft to p.muted
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(p.selection),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = session.kind.badgeText(),
                color = p.accentInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(
                text = session.title,
                color = p.text,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (session.subtitle.isNotBlank()) {
                Text(
                    text = session.subtitle,
                    color = p.muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                session.statusText?.let { status ->
                    SessionStatusPill(status, pillBg, pillFg)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    text = session.activityText,
                    color = p.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Text(">", color = p.muted, fontSize = 16.sp)
    }
}

@Composable
private fun SessionDetailDialog(
    session: UiDeviceSession,
    busy: Boolean,
    error: String?,
    labels: UiSessionsLabels,
    onDismiss: () -> Unit,
    onConfirmDevice: () -> Unit,
    onTerminate: () -> Unit,
    onSetCalls: (Boolean) -> Unit,
    onSetSecretChats: (Boolean) -> Unit,
) {
    val p = workspacePalette.current
    val dangerColor = MaterialTheme.colorScheme.error
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(session.title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (session.unconfirmed) {
                    SessionStatusBanner(labels.unconfirmedBanner, dangerColor.copy(alpha = 0.14f), dangerColor)
                } else if (session.passwordPending) {
                    SessionStatusBanner(labels.passwordPendingBanner, p.soft, p.text)
                }
                DetailLine(labels.detailModel, session.device.ifBlank { labels.unknownValue })
                DetailLine(labels.detailType, session.kindLabel.ifBlank { session.kind.name })
                DetailLine(labels.detailSystem, session.systemText.ifBlank { labels.unknownValue })
                DetailLine(labels.detailApp, session.applicationLine.ifBlank { labels.unknownValue })
                DetailLine(labels.detailLoggedIn, session.loggedInText.ifBlank { labels.unknownValue })
                DetailLine(labels.detailLastActive, session.lastActiveText.ifBlank { labels.unknownValue })
                DetailLine(labels.detailIp, session.ip.ifBlank { labels.unknownValue })
                DetailLine(labels.detailLocation, session.location.ifBlank { labels.unknownValue })
                Text(labels.locationNote, color = p.muted, fontSize = 12.sp)

                Spacer(Modifier.height(4.dp))
                Text(labels.permissionsTitle, color = p.muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                PermissionSwitchRow(labels.permissionCalls, session.canAcceptCalls, !busy, onSetCalls)
                PermissionSwitchRow(labels.permissionSecretChats, session.canAcceptSecretChats, !busy, onSetSecretChats)

                error?.takeIf { it.isNotBlank() }?.let { err ->
                    Text(err, color = dangerColor, fontSize = 13.sp)
                }
                if (session.unconfirmed) {
                    Button(onClick = onConfirmDevice, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(labels.confirmItIsMeButton)
                    }
                }
                if (!session.current) {
                    OutlinedButton(onClick = onTerminate, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(labels.terminateSessionButton, color = dangerColor)
                    }
                }
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(labels.closeButton)
            }
        },
    )
}

@Composable
private fun SessionStatusPill(text: String, bg: Color, fg: Color) {
    Text(
        text = text,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(bg)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

@Composable
private fun SessionStatusBanner(text: String, bg: Color, fg: Color) {
    Surface(
        shape = RoundedCornerShape(workspaceGeometry().cardRadius),
        color = bg,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(text, color = fg, fontSize = 13.sp, modifier = Modifier.padding(10.dp))
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    val p = workspacePalette.current
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, color = p.muted, fontSize = 12.sp)
        Text(value, color = p.text, fontSize = 14.sp)
    }
}

@Composable
private fun PermissionSwitchRow(label: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    val p = workspacePalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = if (enabled) p.text else p.muted, fontSize = 14.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

private fun UiSessionDeviceKind.badgeText(): String = when (this) {
    UiSessionDeviceKind.Android -> "AND"
    UiSessionDeviceKind.IPhone -> "iOS"
    UiSessionDeviceKind.IPad -> "iPad"
    UiSessionDeviceKind.Mac -> "MAC"
    UiSessionDeviceKind.Apple -> "APL"
    UiSessionDeviceKind.Windows -> "WIN"
    UiSessionDeviceKind.Linux -> "LNX"
    UiSessionDeviceKind.Xbox -> "XBX"
    UiSessionDeviceKind.Browser -> "WEB"
    UiSessionDeviceKind.Unknown -> "DEV"
}
