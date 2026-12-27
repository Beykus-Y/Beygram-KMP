package com.beykus.beygram.kmp.pinned

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private class PinPages {
    var rows by mutableStateOf<List<PinnedRow>>(emptyList())
    var next by mutableLongStateOf(0L)
    var busy by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var loaded by mutableStateOf(false)
    var retry by mutableIntStateOf(0)

    suspend fun load(session: PinnedMessagesSession, version: Long, query: String, more: Boolean = false) {
        fun current() = session.isRevisionCurrent(version)
        if (busy || !current() || (more && next == 0L)) return
        val cursor = if (more) next else 0L
        busy = true
        failed = false
        try {
            val page = session.page(cursor, query)
            if (current()) {
                rows = (if (more) rows else emptyList()).plus(page?.rows.orEmpty())
                    .distinctBy { it.id }.sortedByDescending { it.id }
                next = page?.nextId?.takeIf { it > 0L && (cursor == 0L || it < cursor) } ?: 0L
                loaded = true
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (current()) failed = true }
        finally { busy = false }
    }
}

@Composable
internal fun PinnedMessagesHost(
    gateway: PinnedMessagesGateway, chatId: Long, ownerRevision: Long,
    manageMessage: Long?, onConsumedManage: (Long) -> Unit,
) {
    var session by remember(gateway, chatId, ownerRevision) { mutableStateOf<PinnedMessagesSession?>(null) }
    LaunchedEffect(gateway, chatId, ownerRevision) {
        val opened = gateway.openPinnedMessages(chatId, ownerRevision) ?: return@LaunchedEffect
        session = opened
        try { awaitCancellation() } finally {
            withContext(NonCancellable) { opened.close() }
            if (session === opened) session = null
        }
    }
    val active = session ?: return
    val version by active.revision.collectAsState()
    // List/query survive a native refresh for the same owner. Its rows, context and
    // confirmation do not; those below are keyed by the exact stable revision.
    var listOpen by remember(active) { mutableStateOf(false) }
    var query by remember(active) { mutableStateOf("") }
    if (!active.isRevisionCurrent(version)) return
    key(active, version) {
        PinContent(active, version, manageMessage, onConsumedManage, listOpen, { listOpen = it }, query, { query = it })
    }
}

@Composable
private fun PinContent(session: PinnedMessagesSession, version: Long, manageMessage: Long?, onConsumedManage: (Long) -> Unit,
    listOpen: Boolean, setListOpen: (Boolean) -> Unit, query: String, setQuery: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val first = remember { PinPages() }
    val trimmed = query.trim()
    val searched = remember(trimmed) { PinPages() }
    val shown = if (trimmed.isEmpty()) first else searched
    var context by remember { mutableStateOf<PinnedContext?>(null) }
    var jumping by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<PinTarget?>(null) }
    var inspecting by remember { mutableStateOf(false) }
    var mutating by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    fun current() = session.isRevisionCurrent(version)

    LaunchedEffect(first.retry) { first.load(session, version, "") }
    LaunchedEffect(listOpen, trimmed, searched.retry) {
        if (listOpen && trimmed.isNotEmpty()) {
            delay(300)
            searched.load(session, version, trimmed)
        }
    }
    fun jump(id: Long) {
        if (jumping || !current()) return
        jumping = true
        setListOpen(false)
        scope.launch {
            try {
                val result = session.context(id)
                if (current()) {
                    if (result != null && result.targetId == id && result.rows.any { it.id == id }) context = result
                    else failure = "Закреплённое сообщение недоступно."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (current()) failure = "Не удалось открыть контекст закрепления." }
            finally { jumping = false }
        }
    }
    suspend fun inspect(id: Long) {
        if (!current() || inspecting) return
        inspecting = true
        try {
            val result = session.inspect(id)
            if (current()) {
                if (result != null && result.row.id == id && result.revision == version) target = result
                else failure = "Закрепление недоступно для этого сообщения."
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (current()) failure = "Не удалось проверить права на закрепление." }
        finally { inspecting = false }
    }
    LaunchedEffect(manageMessage) {
        val id = manageMessage ?: return@LaunchedEffect
        try { inspect(id) } finally { onConsumedManage(id) }
    }
    if (!current()) return
    if (first.rows.isNotEmpty() || first.next != 0L) {
        val latest = first.rows.firstOrNull()
        Surface(color = MaterialTheme.colors.surface, elevation = 1.dp, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).heightIn(min = 48.dp).then(if (latest != null) Modifier.clickable { jump(latest.id) } else Modifier)
                    .testTag("pinnedPreview").padding(vertical = 8.dp)) {
                    Text("Закреплённое сообщение", color = MaterialTheme.colors.primary, style = MaterialTheme.typography.caption)
                    Text(latest?.preview ?: "Доступны другие страницы", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                TextButton(onClick = { if (current()) { setQuery(""); setListOpen(true) } },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("pinnedListOpen")) { Text("Все") }
            }
        }
    } else if (first.failed) {
        TextButton(onClick = { first.retry++ }, modifier = Modifier.testTag("pinnedRetry")) { Text("Повторить загрузку закреплений") }
    }
    if (listOpen && current()) {
        Dialog(onDismissRequest = { setListOpen(false) }) {
            Surface(shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Закреплённые сообщения", modifier = Modifier.weight(1f), style = MaterialTheme.typography.h6)
                        TextButton(onClick = { setListOpen(false) }) { Text("Закрыть") }
                    }
                    OutlinedTextField(query, { setQuery(it.take(256)) }, singleLine = true, label = { Text("Поиск закреплений") },
                        modifier = Modifier.fillMaxWidth().testTag("pinnedSearch"))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 400.dp).testTag("pinnedList")) {
                        items(shown.rows, key = { it.id }) { row ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(row.preview, Modifier.weight(1f).clickable { jump(row.id) }.testTag("pinnedRow-${row.id}").padding(8.dp), maxLines = 3, overflow = TextOverflow.Ellipsis)
                                TextButton(onClick = { setListOpen(false); scope.launch { inspect(row.id) } }, modifier = Modifier.testTag("pinnedManage-${row.id}")) { Text("Действия") }
                            }
                            Divider()
                        }
                        item {
                            when {
                                shown.busy -> CircularProgressIndicator(Modifier.padding(8.dp).size(24.dp))
                                shown.failed -> TextButton(onClick = {
                                    if (shown.loaded && shown.next > 0L) scope.launch { shown.load(session, version, trimmed, more = true) }
                                    else shown.retry++
                                }) { Text("Повторить") }
                                shown.next != 0L -> TextButton(onClick = { scope.launch { shown.load(session, version, trimmed, more = true) } },
                                    modifier = Modifier.testTag("pinnedMore")) { Text("Ещё") }
                                shown.loaded && shown.rows.isEmpty() -> Text("Нет доступных закреплений", Modifier.padding(8.dp))
                            }
                        }
                    }
                }
            }
        }
    }
    context?.takeIf { current() }?.let { window ->
        Dialog(onDismissRequest = { context = null }) {
            Surface(shape = MaterialTheme.shapes.medium) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Контекст сообщения", style = MaterialTheme.typography.h6, modifier = Modifier.weight(1f))
                        TextButton(onClick = { context = null }, modifier = Modifier.testTag("pinnedContextClose")) { Text("Закрыть") }
                    }
                    Text("Только просмотр", style = MaterialTheme.typography.caption)
                    val scroll = rememberLazyListState(initialFirstVisibleItemIndex = window.rows.indexOfFirst { it.id == window.targetId }.coerceAtLeast(0))
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp).testTag("pinnedContext"), state = scroll) {
                        items(window.rows, key = { it.id }) { row ->
                            val selected = row.id == window.targetId
                            Column(Modifier.fillMaxWidth().then(if (selected) Modifier.background(MaterialTheme.colors.primary.copy(alpha = 0.12f)).testTag("pinnedContextTarget") else Modifier).padding(10.dp)) {
                                if (selected) Text("Закреплённое сообщение", style = MaterialTheme.typography.caption, color = MaterialTheme.colors.primary)
                                Text(row.preview)
                            }
                            Divider()
                        }
                    }
                }
            }
        }
    }
    target?.takeIf { current() }?.let { checked ->
        AlertDialog(onDismissRequest = { if (!mutating) target = null },
            title = { Text(if (checked.row.pinned) "Открепить сообщение?" else "Закрепить сообщение?") },
            text = { Text(checked.row.preview, maxLines = 4, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(enabled = !mutating, modifier = Modifier.testTag("pinnedConfirm"), onClick = {
                    if (!mutating && current()) {
                        mutating = true
                        scope.launch {
                            try { session.setPinned(checked) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) {
                                if (current()) { failure = "Не удалось подтвердить закрепление. Проверьте текущее состояние."; first.retry++ }
                            } finally { target = null; mutating = false }
                        }
                    }
                }) { Text(if (checked.row.pinned) "Открепить" else "Закрепить") }
            }, dismissButton = { TextButton(enabled = !mutating, onClick = { target = null }) { Text("Отмена") } })
    }
    failure?.takeIf { current() }?.let { message ->
        AlertDialog(onDismissRequest = { failure = null }, text = { Text(message) },
            confirmButton = { TextButton(onClick = { failure = null }) { Text("Закрыть") } })
    }
}
