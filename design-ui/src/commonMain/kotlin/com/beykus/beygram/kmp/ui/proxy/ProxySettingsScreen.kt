package com.beykus.beygram.kmp.ui.proxy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspacePalette

/** Full proxy settings: TDLib proxy list and mihomo core with node selection. */
@Composable
fun ProxySettingsScreen(
    state: UiProxyState,
    actions: UiProxyActions,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    var editing by remember { mutableStateOf<UiProxyServer?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<UiProxyServer?>(null) }

    Column(
        modifier
            .fillMaxSize()
            .background(p.background)
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        Row(
            Modifier.fillMaxWidth().workspaceBar().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("← Back", color = p.accentInk) }
            Text(
                "Proxy",
                modifier = Modifier.weight(1f).semantics { heading() },
                color = p.text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            TextButton(onClick = actions.onRefresh, enabled = !state.busy && !state.loading) {
                Text("Refresh", color = p.accentInk)
            }
        }
        HorizontalDivider(color = p.line)

        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ProxyCard {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Use proxy", color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                        Text(
                            when {
                                !state.useProxy -> "Direct connection"
                                state.mode == UiProxyMode.Mihomo -> "Route via local Mihomo SOCKS"
                                else -> "Route via TDLib proxy"
                            },
                            color = p.muted,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = state.useProxy,
                        onCheckedChange = actions.onToggleProxy,
                        enabled = !state.busy,
                    )
                }
            }

            state.error?.let { ErrorBanner(it, actions.onDismissMessage) }
            state.notice?.let { NoticeBanner(it, actions.onDismissMessage) }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                UiProxyMode.entries.forEach { mode ->
                    val active = state.mode == mode
                    val shape = RoundedCornerShape(12.dp)
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(if (active) p.selection else p.surface)
                            .border(1.dp, if (active) p.accent.copy(alpha = 0.4f) else p.line, shape)
                            .clickable(role = Role.Tab) { actions.onSelectMode(mode) }
                            .padding(vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            mode.label,
                            color = if (active) p.accentInk else p.muted,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            fontSize = 14.sp,
                        )
                    }
                }
            }

            when (state.mode) {
                UiProxyMode.Tdlib -> TdlibProxySection(
                    state = state,
                    actions = actions,
                    onAdd = { adding = true },
                    onEdit = { editing = it },
                    onDelete = { pendingDelete = it },
                )
                UiProxyMode.Mihomo -> MihomoSection(state = state, actions = actions)
            }
        }
    }

    if (adding || editing != null) {
        ProxyEditorDialog(
            initial = editing,
            actions = actions,
            onDismiss = { adding = false; editing = null },
        )
    }
    pendingDelete?.let { proxy ->
        ConfirmDeleteDialog(
            proxy = proxy,
            onDismiss = { pendingDelete = null },
            onConfirm = {
                actions.onDeleteProxy(proxy.id)
                pendingDelete = null
            },
        )
    }
}

@Composable
private fun ProxyCard(content: @Composable () -> Unit) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(20.dp)
    Box(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(p.surface)
            .border(1.dp, p.line, shape),
    ) { content() }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        color = workspacePalette.current.text,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(top = 4.dp).semantics { heading() },
    )
}

@Composable
private fun ErrorBanner(text: String, onDismiss: () -> Unit) {
    val p = workspacePalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0x22D9534F))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onDismiss) { Text("Dismiss") }
    }
}

@Composable
private fun NoticeBanner(text: String, onDismiss: () -> Unit) {
    val p = workspacePalette.current
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.selection)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = p.accentInk, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onDismiss) { Text("OK") }
    }
}

@Composable
private fun TdlibProxySection(
    state: UiProxyState,
    actions: UiProxyActions,
    onAdd: () -> Unit,
    onEdit: (UiProxyServer) -> Unit,
    onDelete: (UiProxyServer) -> Unit,
) {
    val p = workspacePalette.current
    SectionTitle("TDLib Proxy")
    Text(
        "Saved proxies are stored by TDLib. Ping uses TDLib PingProxy.",
        color = p.muted,
        style = MaterialTheme.typography.bodySmall,
    )
    if (state.loading && state.servers.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("Loading proxies…", color = p.muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!state.loading && state.servers.isEmpty()) {
        ProxyCard {
            Text(
                "No TDLib proxies yet. Paste a tg://proxy? link or add a server manually.",
                color = p.muted,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
    state.servers.forEach { server ->
        ProxyCard {
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .background(if (server.enabled) p.accent else p.soft)
                            .clickable(role = Role.RadioButton) { actions.onEnableProxy(server.id) }
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            server.kind.label,
                            color = if (server.enabled) p.onAccent else p.muted,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "${server.server}:${server.port}",
                            color = p.text,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (server.enabled) Text("Active", color = p.accentInk, fontSize = 12.sp)
                    }
                    if (server.pinging) {
                        CircularProgressIndicator(Modifier.size(16.dp), color = p.accent, strokeWidth = 2.dp)
                    } else {
                        Text(
                            server.latencyMs?.let { "$it ms" } ?: "—",
                            color = p.muted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = { actions.onEnableProxy(server.id) }, enabled = !state.busy && !server.enabled) {
                        Text("Connect", color = p.accentInk)
                    }
                    TextButton(onClick = { actions.onPingProxy(server.id) }, enabled = !server.pinging) {
                        Text("Ping", color = p.accentInk)
                    }
                    TextButton(onClick = { onEdit(server) }, enabled = !state.busy) {
                        Text("Edit", color = p.accentInk)
                    }
                    TextButton(onClick = { onDelete(server) }, enabled = !state.busy) {
                        Text("Delete", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    Button(onClick = onAdd, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
        Text("Add proxy")
    }
}

@Composable
private fun MihomoSection(state: UiProxyState, actions: UiProxyActions) {
    val p = workspacePalette.current
    val core = state.mihomo
    var profileInput by remember { mutableStateOf("") }
    SectionTitle("Mihomo Core")
    ProxyCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Core status", color = p.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                val statusColor = when (core.runState) {
                    UiMihomoRunState.Running -> p.accentInk
                    UiMihomoRunState.Failed -> MaterialTheme.colorScheme.error
                    else -> p.muted
                }
                Text(core.runState.label, color = statusColor, fontWeight = FontWeight.SemiBold)
            }
            Text("Local SOCKS5: ${core.socksEndpoint}", color = p.text, fontSize = 13.sp)
            Text(
                if (core.profileLoaded) "Profile loaded" else "No profile loaded",
                color = p.muted,
                fontSize = 13.sp,
            )
            core.message?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = if (core.runState == UiMihomoRunState.Failed) MaterialTheme.colorScheme.error else p.muted, fontSize = 12.sp)
            }
        }
    }

    ProxyCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Profile", color = p.text, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = profileInput,
                onValueChange = { profileInput = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = { Text("Paste mihomo YAML, base64 subscription, or vless:// vmess:// trojan:// ss:// links", style = MaterialTheme.typography.bodySmall) },
                maxLines = 5,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        actions.onImportMihomo(profileInput)
                        profileInput = ""
                    },
                    enabled = profileInput.isNotBlank() && !core.busy,
                    modifier = Modifier.weight(1f),
                ) { Text("Import profile") }
                val running = core.runState == UiMihomoRunState.Running || core.runState == UiMihomoRunState.Starting
                Button(
                    onClick = { if (running) actions.onStopMihomo() else actions.onStartMihomo() },
                    enabled = !core.busy && (running || core.profileLoaded),
                    modifier = Modifier.weight(1f),
                ) { Text(if (running) "Stop Mihomo" else "Start Mihomo") }
            }
        }
    }

    if (core.nodes.isNotEmpty()) {
        SectionTitle("Nodes (${core.nodes.size})")
        ProxyCard {
            Column(Modifier.fillMaxWidth()) {
                core.nodes.forEachIndexed { index, node ->
                    if (index > 0) HorizontalDivider(color = p.line, modifier = Modifier.padding(start = 14.dp))
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.RadioButton) { actions.onSelectMihomoNode(node.name) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(18.dp)
                                .clip(CircleShape)
                                .background(if (node.selected) p.accent else p.soft)
                                .border(1.dp, p.line, CircleShape),
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                node.name,
                                color = p.text,
                                fontWeight = if (node.selected) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (node.type.isNotBlank()) Text(node.type, color = p.muted, fontSize = 11.sp)
                        }
                        if (node.pinging) {
                            CircularProgressIndicator(Modifier.size(16.dp), color = p.accent, strokeWidth = 2.dp)
                        } else {
                            Text(node.delayMs?.let { "$it ms" } ?: "—", color = p.muted, fontSize = 12.sp)
                        }
                        TextButton(onClick = { actions.onPingMihomoNode(node.name) }, enabled = !node.pinging) {
                            Text("Ping", color = p.accentInk)
                        }
                    }
                }
            }
        }
    }

    if (core.logs.isNotEmpty()) {
        SectionTitle("Core log")
        ProxyCard {
            Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                core.logs.takeLast(8).forEach { line ->
                    Text(line, color = p.muted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun ProxyEditorDialog(
    initial: UiProxyServer?,
    actions: UiProxyActions,
    onDismiss: () -> Unit,
) {
    val p = workspacePalette.current
    var linkText by remember { mutableStateOf("") }
    var linkError by remember { mutableStateOf<String?>(null) }
    var draft by remember(initial) {
        mutableStateOf(
            if (initial == null) UiProxyDraft()
            else UiProxyDraft(
                kind = initial.kind,
                server = initial.server,
                port = initial.port.toString(),
                username = initial.username,
                password = initial.password,
                secret = initial.secret,
                httpOnly = initial.httpOnly,
            ),
        )
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .clip(RoundedCornerShape(22.dp))
                .background(p.surface)
                .border(1.dp, p.line, RoundedCornerShape(22.dp))
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (initial == null) "Add proxy" else "Edit proxy",
                color = p.text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = { linkText = it; linkError = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Proxy link") },
                placeholder = { Text("tg://proxy?server=…&port=…&secret=…") },
                singleLine = true,
            )
            OutlinedButton(
                onClick = {
                    val parsed = actions.onParseLink(linkText)
                    if (parsed != null) {
                        draft = parsed
                        linkError = null
                    } else linkError = "Unsupported or invalid proxy link"
                },
                enabled = linkText.isNotBlank(),
            ) { Text("Apply link") }
            linkError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            Text("Or enter manually", color = p.muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UiProxyKind.entries.forEach { kind ->
                    val active = draft.kind == kind
                    val shape = RoundedCornerShape(10.dp)
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(if (active) p.selection else p.soft)
                            .border(1.dp, if (active) p.accent.copy(alpha = 0.4f) else p.line, shape)
                            .clickable(role = Role.Tab) {
                                val defaultPort = when (kind) {
                                    UiProxyKind.Mtproto -> "443"
                                    UiProxyKind.Socks5 -> "1080"
                                    UiProxyKind.Http -> "8080"
                                }
                                val port = if (draft.port in setOf("443", "1080", "8080") || draft.port.isBlank()) defaultPort else draft.port
                                draft = draft.copy(kind = kind, port = port)
                            }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(kind.label, color = if (active) p.accentInk else p.muted, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    }
                }
            }
            OutlinedTextField(
                value = draft.server,
                onValueChange = { draft = draft.copy(server = it) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Server") },
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.port,
                onValueChange = { value -> draft = draft.copy(port = value.filter(Char::isDigit).take(5)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (draft.kind == UiProxyKind.Mtproto) {
                OutlinedTextField(
                    value = draft.secret,
                    onValueChange = { draft = draft.copy(secret = it.trim()) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Secret") },
                    singleLine = true,
                )
            } else {
                OutlinedTextField(
                    value = draft.username,
                    onValueChange = { draft = draft.copy(username = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Username") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = draft.password,
                    onValueChange = { draft = draft.copy(password = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
            if (draft.kind == UiProxyKind.Http) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("HTTP only (no HTTPS CONNECT)", color = p.text, modifier = Modifier.weight(1f), fontSize = 13.sp)
                    Switch(checked = draft.httpOnly, onCheckedChange = { draft = draft.copy(httpOnly = it) })
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                val port = draft.port.toIntOrNull()
                val valid = draft.server.isNotBlank() && port != null && port in 1..65_535 &&
                    (draft.kind != UiProxyKind.Mtproto || draft.secret.isNotBlank())
                Button(
                    onClick = {
                        actions.onSaveProxy(draft, initial?.id)
                        onDismiss()
                    },
                    enabled = valid,
                    modifier = Modifier.weight(1f),
                ) { Text("Save & connect") }
            }
        }
    }
}

@Composable
private fun ConfirmDeleteDialog(
    proxy: UiProxyServer,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val p = workspacePalette.current
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.clip(RoundedCornerShape(20.dp)).background(p.surface).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Delete proxy?", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "${proxy.kind.label} ${proxy.server}:${proxy.port}",
                color = p.muted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Cancel") }
                Button(onClick = onConfirm, modifier = Modifier.weight(1f)) { Text("Delete") }
            }
        }
    }
}
