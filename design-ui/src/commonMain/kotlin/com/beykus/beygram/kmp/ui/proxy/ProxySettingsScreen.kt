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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.LiquidGlassBackdrop
import com.beykus.beygram.kmp.ui.WorkspaceSwitch
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.workspaceSurface

private const val MAX_PROFILE_INPUT_LENGTH = 5 * 1024 * 1024

/** Full proxy settings: TDLib proxy list and mihomo core with node selection. */
@Composable
fun ProxySettingsScreen(
    state: UiProxyState,
    actions: UiProxyActions,
    onBack: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    var editing by remember { mutableStateOf<UiProxyServer?>(null) }
    var adding by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<UiProxyServer?>(null) }

    Box(
        modifier
            .fillMaxSize()
            .background(if (g.glass) Color.Transparent else p.background),
    ) {
        if (g.glass) LiquidGlassBackdrop(Modifier.matchParentSize())
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing),
        ) {
            Row(
                Modifier.fillMaxWidth().workspaceBar().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack, modifier = Modifier.testTag("proxyBack")) {
                    Text("← Назад", color = p.accentInk)
                }
                Text(
                    "Прокси",
                    modifier = Modifier.weight(1f).semantics { heading() },
                    color = p.text,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                TextButton(
                    onClick = actions.onRefresh,
                    enabled = !state.busy && !state.loading,
                    modifier = Modifier.testTag("proxyRefresh"),
                ) {
                    Text("Обновить", color = p.accentInk)
                }
            }
            if (g.dividers) HorizontalDivider(color = p.line)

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
                            Text("Использовать прокси", color = p.text, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                            Text(
                                when {
                                    !state.useProxy -> "Прямое подключение"
                                    state.mode == UiProxyMode.Mihomo -> "Через локальный SOCKS Mihomo"
                                    else -> "Через прокси TDLib"
                                },
                                color = p.muted,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        WorkspaceSwitch(
                            checked = state.useProxy,
                            onCheckedChange = { enabled -> if (!state.busy) actions.onToggleProxy(enabled) },
                            modifier = Modifier.testTag("proxyUseSwitch"),
                        )
                    }
                }

                state.error?.let { ErrorBanner(it, actions.onDismissMessage) }
                state.notice?.let { NoticeBanner(it, actions.onDismissMessage) }

                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    UiProxyMode.entries.forEach { mode ->
                        val active = state.mode == mode
                        val shape = RoundedCornerShape(g.buttonRadius)
                        Box(
                            Modifier
                                .weight(1f)
                                .testTag("proxyMode-${mode.name}")
                                .clip(shape)
                                .background(if (active) p.selection else p.surface)
                                .border(1.dp, if (active) p.accent.copy(alpha = 0.6f) else p.line, shape)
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
    }

    if (adding || editing != null) {
        ProxyEditorDialog(
            initial = editing,
            state = state,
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
    val g = workspaceGeometry()
    val shape = RoundedCornerShape(g.cardRadius)
    Box(
        Modifier
            .fillMaxWidth()
            .workspaceSurface(shape, p.surface, outline = true),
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
    val g = workspaceGeometry()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(g.cardRadius)).background(Color(0x33D9534F))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onDismiss) { Text("Скрыть", color = p.accentInk) }
    }
}

@Composable
private fun NoticeBanner(text: String, onDismiss: () -> Unit) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(g.cardRadius)).background(p.selection)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = p.accentInk, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = onDismiss) { Text("ОК", color = p.accentInk) }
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
    SectionTitle("Прокси TDLib")
    Text(
        "Сохранённые прокси хранятся в TDLib. Проверка использует TDLib PingProxy.",
        color = p.muted,
        style = MaterialTheme.typography.bodySmall,
    )
    if (state.loading && state.servers.isEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(18.dp), color = p.accent, strokeWidth = 2.dp)
            Spacer(Modifier.width(8.dp))
            Text("Загрузка прокси…", color = p.muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    if (!state.loading && state.servers.isEmpty()) {
        ProxyCard {
            Text(
                "Прокси TDLib пока нет. Вставьте ссылку tg://proxy? или добавьте сервер вручную.",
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
                        if (server.enabled) Text("Активен", color = p.accentInk, fontSize = 12.sp)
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
                    TextButton(
                        onClick = { actions.onEnableProxy(server.id) },
                        enabled = !state.busy && !server.enabled,
                    ) {
                        Text("Подключить", color = p.accentInk)
                    }
                    TextButton(
                        onClick = { actions.onPingProxy(server.id) },
                        enabled = !state.busy && !server.pinging,
                        modifier = Modifier.testTag("proxyPing-${server.id}"),
                    ) {
                        Text("Пинг", color = p.accentInk)
                    }
                    TextButton(onClick = { onEdit(server) }, enabled = !state.busy) {
                        Text("Изменить", color = p.accentInk)
                    }
                    TextButton(onClick = { onDelete(server) }, enabled = !state.busy) {
                        Text("Удалить", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
    }
    Button(onClick = onAdd, enabled = !state.busy, modifier = Modifier.fillMaxWidth().testTag("proxyAddButton")) {
        Text("Добавить прокси")
    }
}

@Composable
private fun MihomoSection(state: UiProxyState, actions: UiProxyActions) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val core = state.mihomo
    var profileInput by remember { mutableStateOf("") }
    var importBaselineVersion by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(state.importedProfileVersion, state.error, core.busy, importBaselineVersion) {
        val baseline = importBaselineVersion ?: return@LaunchedEffect
        if (state.importedProfileVersion != baseline) {
            // Clear only after the controller confirmed a successful import.
            profileInput = ""
            importBaselineVersion = null
        } else if (state.error != null && !core.busy) {
            importBaselineVersion = null
        }
    }

    SectionTitle("Ядро Mihomo")
    ProxyCard {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Состояние ядра", color = p.muted, fontSize = 13.sp, modifier = Modifier.weight(1f))
                val statusColor = when (core.runState) {
                    UiMihomoRunState.Running -> p.accentInk
                    UiMihomoRunState.Failed -> MaterialTheme.colorScheme.error
                    else -> p.muted
                }
                Text(core.runState.label, color = statusColor, fontWeight = FontWeight.SemiBold)
            }
            Text("Локальный SOCKS5: ${core.socksEndpoint}", color = p.text, fontSize = 13.sp)
            Text(
                if (core.profileLoaded) "Профиль загружен" else "Профиль не загружен",
                color = p.muted,
                fontSize = 13.sp,
            )
            core.message?.takeIf { it.isNotBlank() }?.let {
                Text(
                    it,
                    color = if (core.runState == UiMihomoRunState.Failed) MaterialTheme.colorScheme.error else p.muted,
                    fontSize = 12.sp,
                )
            }
        }
    }

    ProxyCard {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Профиль", color = p.text, fontWeight = FontWeight.SemiBold)
            OutlinedTextField(
                value = profileInput,
                onValueChange = { value ->
                    // Only bound the size once; never run heavy parsing/validation per keystroke.
                    if (value.length <= MAX_PROFILE_INPUT_LENGTH) profileInput = value
                },
                modifier = Modifier.fillMaxWidth().testTag("proxyProfileInput"),
                placeholder = {
                    Text(
                        "Вставьте YAML mihomo, base64-подписку или ссылки vless:// vmess:// trojan:// ss://",
                        style = MaterialTheme.typography.bodySmall,
                    )
                },
                maxLines = 5,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        importBaselineVersion = state.importedProfileVersion
                        actions.onImportMihomo(profileInput)
                    },
                    enabled = profileInput.isNotBlank() && !core.busy,
                    modifier = Modifier.weight(1f).testTag("proxyImportButton"),
                ) { Text("Импортировать профиль") }
                val running = core.runState == UiMihomoRunState.Running || core.runState == UiMihomoRunState.Starting
                Button(
                    onClick = { if (running) actions.onStopMihomo() else actions.onStartMihomo() },
                    enabled = !core.busy && (running || core.profileLoaded),
                    modifier = Modifier.weight(1f).testTag("proxyStartStopButton"),
                ) { Text(if (running) "Остановить Mihomo" else "Запустить Mihomo") }
            }
        }
    }

    if (core.nodes.isNotEmpty()) {
        SectionTitle("Узлы (${core.nodes.size})")
        ProxyCard {
            Column(Modifier.fillMaxWidth()) {
                core.nodes.forEachIndexed { index, node ->
                    if (index > 0 && g.dividers) {
                        HorizontalDivider(color = p.line, modifier = Modifier.padding(start = 14.dp))
                    }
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
                            Text(
                                node.delayMs?.takeIf { it >= 0L }?.let { "$it ms" } ?: "—",
                                color = p.muted,
                                fontSize = 12.sp,
                            )
                        }
                        TextButton(
                            onClick = { actions.onPingMihomoNode(node.name) },
                            enabled = core.runState == UiMihomoRunState.Running && !node.pinging && !core.busy,
                            modifier = Modifier.testTag("proxyNodePing-${node.name}"),
                        ) {
                            Text("Пинг", color = p.accentInk)
                        }
                    }
                }
            }
        }
    }

    if (core.logs.isNotEmpty()) {
        SectionTitle("Журнал ядра")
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
    state: UiProxyState,
    actions: UiProxyActions,
    onDismiss: () -> Unit,
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val dialogShape = RoundedCornerShape(g.panelRadius)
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
    var saving by remember { mutableStateOf(false) }
    var saveBaselineVersion by remember { mutableStateOf(0L) }
    var saveError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state.proxySaveVersion, saving) {
        if (!saving) return@LaunchedEffect
        if (state.proxySaveVersion != saveBaselineVersion) {
            saving = false
            if (state.error == null) onDismiss() else saveError = state.error
        }
    }

    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 520.dp)
                .testTag("proxyEditorDialog")
                .workspaceSurface(dialogShape, p.surface, outline = true)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                if (initial == null) "Добавить прокси" else "Изменить прокси",
                color = p.text,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            OutlinedTextField(
                value = linkText,
                onValueChange = { linkText = it; linkError = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Ссылка прокси") },
                placeholder = { Text("tg://proxy?server=…&port=…&secret=…") },
                singleLine = true,
            )
            OutlinedButton(
                onClick = {
                    val parsed = actions.onParseLink(linkText)
                    if (parsed != null) {
                        draft = parsed
                        linkError = null
                    } else linkError = "Неподдерживаемая или некорректная ссылка прокси"
                },
                enabled = linkText.isNotBlank() && !saving,
            ) { Text("Применить ссылку") }
            linkError?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            Text("Или введите вручную", color = p.muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                UiProxyKind.entries.forEach { kind ->
                    val active = draft.kind == kind
                    val shape = RoundedCornerShape(g.rowRadius)
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(if (active) p.selection else p.soft)
                            .border(1.dp, if (active) p.accent.copy(alpha = 0.6f) else p.line, shape)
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
                modifier = Modifier.fillMaxWidth().testTag("proxyServerField"),
                label = { Text("Сервер") },
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.port,
                onValueChange = { value -> draft = draft.copy(port = value.filter(Char::isDigit).take(5)) },
                modifier = Modifier.fillMaxWidth().testTag("proxyPortField"),
                label = { Text("Порт") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (draft.kind == UiProxyKind.Mtproto) {
                OutlinedTextField(
                    value = draft.secret,
                    onValueChange = { draft = draft.copy(secret = it.trim()) },
                    modifier = Modifier.fillMaxWidth().testTag("proxySecretField"),
                    label = { Text("Секрет") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            } else {
                OutlinedTextField(
                    value = draft.username,
                    onValueChange = { draft = draft.copy(username = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Логин") },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = draft.password,
                    onValueChange = { draft = draft.copy(password = it) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Пароль") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                )
            }
            if (draft.kind == UiProxyKind.Http) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Только HTTP (без HTTPS CONNECT)", color = p.text, modifier = Modifier.weight(1f), fontSize = 13.sp)
                    WorkspaceSwitch(checked = draft.httpOnly, onCheckedChange = { draft = draft.copy(httpOnly = it) })
                }
            }
            saveError?.let { Text(it, modifier = Modifier.testTag("proxyEditorError"), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, enabled = !saving, modifier = Modifier.weight(1f)) { Text("Отмена") }
                val port = draft.port.toIntOrNull()
                val valid = draft.server.isNotBlank() && port != null && port in 1..65_535 &&
                    (draft.kind != UiProxyKind.Mtproto || draft.secret.isNotBlank())
                Button(
                    onClick = {
                        saving = true
                        saveError = null
                        saveBaselineVersion = state.proxySaveVersion
                        actions.onSaveProxy(draft, initial?.id)
                    },
                    enabled = valid && !saving && !state.busy,
                    modifier = Modifier.weight(1f).testTag("proxySaveButton"),
                ) { Text("Сохранить и подключить") }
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
    val g = workspaceGeometry()
    val shape = RoundedCornerShape(g.panelRadius)
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 520.dp)
                .workspaceSurface(shape, p.surface, outline = true)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Удалить прокси?", color = p.text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "${proxy.kind.label} ${proxy.server}:${proxy.port}",
                color = p.muted,
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("Отмена") }
                Button(onClick = onConfirm, modifier = Modifier.weight(1f)) { Text("Удалить") }
            }
        }
    }
}
