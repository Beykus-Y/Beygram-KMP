package com.beykus.beygram.kmp

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.folders.FolderChatItem
import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.notifications.NotificationOwner
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import kotlinx.coroutines.launch

internal const val GHOST_CHAT_EXCEPTION_LIMIT = 512
internal enum class GhostExceptionChange { Applied, Unavailable, Changed, Limit }

private const val GHOST_EXCEPTIONS_TITLE = "Исключения для чатов"
private const val GHOST_SCOPE_NOTE = "Без исключения чат использует настройки аккаунта. Исключения меняют прочтение, открытие контента и набор текста. Статус «в сети» здесь не меняется."
private const val GHOST_ALLOW_NOTE = "Прочтение, набор и открытие контента могут быть видны собеседникам, даже если они скрыты для аккаунта."
private const val GHOST_FAIL_CLOSED_NOTE = "Настройки призрака не удалось прочитать. Защита остаётся включённой."

private fun GhostChatException.label(): String = when (this) {
    GhostChatException.Inherit -> "Как в общих настройках"
    GhostChatException.Allow -> "Разрешить в этом чате"
    GhostChatException.Block -> "Всегда скрывать в этом чате"
}

private fun GhostExceptionChange.error(): String? = when (this) {
    GhostExceptionChange.Applied -> null
    GhostExceptionChange.Unavailable -> "Изменение недоступно: проверьте аккаунт и доступ к чату."
    GhostExceptionChange.Changed -> "Настройки уже изменились. Проверьте текущий выбор."
    GhostExceptionChange.Limit -> "Достигнут лимит исключений. Сначала удалите одно из них."
}

/** Original chat settings entry point. The dialog owns no native chat/open/read action. */
@Composable
internal fun workspaceGhostChatSettings(
    gateway: TdGateway?,
    chat: ChatRow?,
    available: Boolean,
    routeCurrent: () -> Boolean,
): ((Long) -> Unit)? {
    if (gateway == null || chat == null || !available) return null
    val owner by gateway.notificationOwner.collectAsState()
    val exact = owner ?: return null
    val latestRoute by rememberUpdatedState(routeCurrent)
    val mounted = remember(gateway, exact, chat.id) { mutableStateOf(true) }
    var opened by remember(gateway, exact, chat.id) { mutableStateOf(false) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun current() = mounted.value && gateway.ghostExceptionOwnerCurrent(exact) && latestRoute()
    if (opened) key(gateway, exact, chat.id) {
        GhostExceptionEditor(
            gateway, exact, chat.id, chat.title,
            routeCurrent = { opened && current() }, closeOnApplied = false,
            onClose = { opened = false },
        )
    }
    return { id -> if (id == chat.id && current()) opened = true }
}

private enum class GhostExceptionFilter(val label: String) {
    All("Все"), Allowed("Разрешено"), Blocked("Заблокировано"), Private("Личные"), Group("Группы"), Channel("Каналы");

    fun matches(choice: GhostChatException, chat: FolderChatItem?): Boolean = when (this) {
        All -> true
        Allowed -> choice == GhostChatException.Allow
        Blocked -> choice == GhostChatException.Block
        Private -> chat != null && !chat.isSecret && !chat.isGroup && !chat.isChannel
        Group -> chat?.isGroup == true && !chat.isChannel
        Channel -> chat?.isChannel == true
    }
}

@Composable
internal fun GhostExceptionsSettings(gateway: TdGateway, onBack: () -> Unit) {
    val owner by gateway.notificationOwner.collectAsState()
    val colors = workspaceColors()
    Column(Modifier.fillMaxSize().testTag("settingsGhostExceptionsPage")) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp).heightIn(min = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("settingsGhostExceptionsBack")) {
                Text("Назад", color = colors.accent)
            }
            Text(GHOST_EXCEPTIONS_TITLE, color = colors.text, style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 4.dp).weight(1f), fontWeight = FontWeight.SemiBold)
        }
        HorizontalDivider(color = colors.line)
        val current = owner
        if (current == null) {
            Text("Ожидается подтверждение аккаунта.", Modifier.padding(16.dp), color = colors.muted)
        } else key(gateway, current) {
            OwnedGhostExceptionsSettings(gateway, current)
        }
    }
}

@Composable
private fun ColumnScope.OwnedGhostExceptionsSettings(gateway: TdGateway, owner: NotificationOwner) {
    val config by gateway.ghost.state.collectAsState()
    val active by gateway.activeChats.collectAsState()
    val folders by gateway.folderChats.collectAsState()
    val archived by gateway.archivedChats.collectAsState()
    val colors = workspaceColors()
    val geometry = workspaceGeometry()
    val scope = rememberCoroutineScope()
    val mounted = remember { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun current() = mounted.value && gateway.ghostExceptionOwnerCurrent(owner)
    val known = remember(active, folders, archived) {
        (active.asSequence() + archived.asSequence() + folders.values.asSequence().flatten())
            .distinctBy { it.id }.associateBy { it.id }
    }
    val latestKnown by rememberUpdatedState(known)
    val entries = config.chatExceptionsFor(owner.userId)
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(GhostExceptionFilter.All) }
    var editing by remember { mutableStateOf<Long?>(null) }
    var resetting by remember { mutableStateOf<Map<Long, GhostChatException>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val shown = remember(entries, known, query, filter) {
        val term = query.trim()
        entries.entries.filter { (id, mode) ->
            val chat = known[id]
            // Never disclose a stored (possibly legacy) id unless the current
            // verified owner's already-loaded native chat list contains it.
            chat != null && filter.matches(mode, chat) &&
                (term.isEmpty() || chat?.title?.contains(term, ignoreCase = true) == true || id.toString().contains(term))
        }.sortedWith(compareBy({ known[it.key]?.title.orEmpty() }, { it.key }))
    }
    LazyColumn(
        Modifier.weight(1f).fillMaxWidth().testTag("ghostExceptionsList"),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text(GHOST_SCOPE_NOTE, color = colors.muted, style = MaterialTheme.typography.bodyMedium) }
        item {
            OutlinedTextField(
                query, { query = it.take(100) },
                Modifier.fillMaxWidth().testTag("ghostExceptionsQuery"),
                label = { Text("Поиск по названию или ID") }, singleLine = true,
            )
        }
        item {
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GhostExceptionFilter.entries.forEach { choice ->
                    FilterChip(filter == choice, { filter = choice }, label = { Text(choice.label) },
                        modifier = Modifier.testTag("ghostExceptionsFilter-${choice.name}"))
                }
            }
        }
        item {
            Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                Text("Найдено ${shown.size} из ${entries.size}", color = colors.muted)
                if (entries.keys.any { it !in known })
                    Text("Часть чатов ещё не загружена; их названия и ID не показаны. Можно сбросить все исключения.", color = colors.muted)
                if (config.failClosed) Text(GHOST_FAIL_CLOSED_NOTE, color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        }
        items(shown, key = { it.key }) { (id, choice) ->
            Column(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .workspaceSurface(RoundedCornerShape(geometry.cardRadius), colors.panel, outline = geometry.classic)
                    .clickable(enabled = !busy && !config.failClosed, role = Role.Button) {
                        if (current() && id in latestKnown && gateway.ghost.config.chatExceptionsFor(owner.userId)[id] == choice) editing = id
                    }
                    .testTag("ghostExceptionRow-$id").padding(12.dp),
            ) {
                Text(known[id]?.title?.takeIf { it.isNotBlank() } ?: "Чат · $id", color = colors.text,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(choice.label(), color = colors.muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (shown.isEmpty()) item {
            Text(if (entries.isEmpty()) "Исключений пока нет. Откройте настройки нужного чата, чтобы задать режим."
                else "Нет подходящих исключений", color = colors.muted)
        }
        if (entries.isNotEmpty()) item {
            TextButton(
                enabled = !busy && !config.failClosed,
                onClick = { if (current()) resetting = entries.toMap() },
                modifier = Modifier.testTag("ghostExceptionsReset"),
            ) { Text("Сбросить все исключения") }
        }
    }

    val edit = editing
    LaunchedEffect(edit, entries, known) {
        if (editing == edit && edit != null && (edit !in entries || edit !in known)) editing = null
    }
    if (edit != null && edit in entries && edit in known) key(edit) {
        GhostExceptionEditor(gateway, owner, edit, known[edit]?.title.orEmpty(),
            routeCurrent = { current() && editing == edit && edit in latestKnown }, closeOnApplied = true,
            onClose = { editing = null })
    }
    resetting?.let { expected ->
        AlertDialog(
            onDismissRequest = { resetting = null },
            title = { Text("Сбросить все исключения?") },
            text = { Text(GHOST_SCOPE_NOTE) },
            confirmButton = {
                TextButton(
                    enabled = !busy && !config.failClosed,
                    modifier = Modifier.testTag("ghostExceptionsConfirmReset"),
                    onClick = {
                        if (current() && resetting === expected && !busy) {
                            busy = true
                            scope.launch {
                                try {
                                    val result = gateway.resetGhostChatExceptions(owner, expected) {
                                        current() && resetting === expected
                                    }
                                    if (current() && resetting === expected) {
                                        error = result.error()
                                        resetting = null
                                    }
                                } finally { busy = false }
                            }
                        }
                    },
                ) { Text("Сбросить") }
            },
            dismissButton = { TextButton(onClick = { resetting = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun GhostExceptionEditor(
    gateway: TdGateway,
    owner: NotificationOwner,
    chatId: Long,
    title: String,
    routeCurrent: () -> Boolean,
    closeOnApplied: Boolean,
    onClose: () -> Unit,
) {
    val config by gateway.ghost.state.collectAsState()
    val choice = config.chatExceptionsFor(owner.userId)[chatId] ?: GhostChatException.Inherit
    val latestRoute by rememberUpdatedState(routeCurrent)
    val close by rememberUpdatedState(onClose)
    val mounted = remember { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun current() = mounted.value && gateway.ghostExceptionOwnerCurrent(owner) && latestRoute()
    val scope = rememberCoroutineScope()
    var available by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(gateway, owner, chatId) {
        val allowed = gateway.inspectGhostExceptionChat(owner, chatId, ::current)
        if (current()) available = allowed
    }

    AlertDialog(
        onDismissRequest = close,
        modifier = Modifier.testTag("chatGhostExceptionDialog"),
        title = { Text(if (closeOnApplied) title.ifBlank { "Чат · $chatId" } else "Настройки чата",
            maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text("Невидимка в этом чате", style = MaterialTheme.typography.titleSmall)
                if (!closeOnApplied && title.isNotBlank())
                    Text(title, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                GhostChatException.entries.forEach { option ->
                    val enabled = !busy && !config.failClosed &&
                        (option != GhostChatException.Allow || available == true)
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected = choice == option, enabled = enabled, role = Role.RadioButton) {
                                if (current() && enabled && !busy &&
                                    (gateway.ghost.config.chatExceptionsFor(owner.userId)[chatId] ?: GhostChatException.Inherit) == choice) {
                                    busy = true
                                    error = null
                                    scope.launch {
                                        try {
                                            val result = gateway.setGhostChatException(owner, chatId, choice, option, ::current)
                                            if (current()) {
                                                error = result.error()
                                                if (closeOnApplied && result == GhostExceptionChange.Applied) close()
                                            }
                                        } finally { busy = false }
                                    }
                                }
                            }.testTag("ghostException-${option.name}").padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = choice == option, onClick = null, enabled = enabled)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(option.label())
                            if (option == GhostChatException.Allow) Text(GHOST_ALLOW_NOTE,
                                fontSize = MaterialTheme.typography.bodySmall.fontSize)
                        }
                    }
                }
                Text("Статус «в сети» общий для всех чатов и здесь не меняется.", style = MaterialTheme.typography.bodySmall)
                if (available == null) Text("Проверяем возможность разрешить сигналы…")
                if (available == false) Text("Разрешение сигналов недоступно для этого чата. Скрытие и возврат к общим настройкам доступны.")
                if (config.failClosed) Text(GHOST_FAIL_CLOSED_NOTE, color = MaterialTheme.colorScheme.error)
                error?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton(onClick = close, modifier = Modifier.testTag("ghostExceptionClose")) { Text("Готово") } },
    )
}
