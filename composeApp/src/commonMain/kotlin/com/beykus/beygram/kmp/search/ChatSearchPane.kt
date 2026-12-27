package com.beykus.beygram.kmp.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.PreviewConcealmentSource
import com.beykus.beygram.kmp.SearchPreviewChanged
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
internal fun ChatSearchHost(gateway: ChatSearchGateway, chatId: Long,
    onOpenWindow: suspend (ChatSearchWindow, ChatSearchSession) -> Boolean, onClose: () -> Unit) {
    val verified by gateway.chatSearchIdentityVerified.collectAsState()
    val ownerRevision by gateway.chatSearchOwnerRevision.collectAsState()
    if (!verified) {
        AlertDialog(onDismissRequest = onClose, title = { Text("Поиск по чату") },
            text = { Text("Проверяем аккаунт Telegram…") },
            confirmButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
    } else key(gateway, chatId, ownerRevision) {
        var session by remember { mutableStateOf<ChatSearchSession?>(null) }
        var loading by remember { mutableStateOf(true) }
        var retry by remember { mutableIntStateOf(0) }
        LaunchedEffect(gateway, chatId, ownerRevision, retry) {
            loading = true
            try { session = gateway.openChatSearch(chatId)?.takeIf { it.isCurrent() } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { session = null }
            finally { loading = false }
        }
        val active = session
        if (active != null) ChatSearchDialog(active, onOpenWindow, onClose)
        else AlertDialog(onDismissRequest = onClose, title = { Text("Поиск по чату") },
            text = { if (loading) CircularProgressIndicator() else Text("Не удалось открыть поиск") },
            confirmButton = {
                if (!loading) TextButton(onClick = { retry++ }) { Text("Повторить") }
            },
            dismissButton = { TextButton(onClick = onClose) { Text("Закрыть") } })
    }
}

private fun ChatSearchKind?.label(): String = when (this) {
    null -> "Все типы"
    ChatSearchKind.Media -> "Фото и видео"
    ChatSearchKind.Files -> "Файлы"
    ChatSearchKind.Links -> "Ссылки"
    ChatSearchKind.Voice -> "Голосовые"
    ChatSearchKind.Music -> "Музыка"
}

@Composable
private fun ChatSearchDialog(session: ChatSearchSession, onOpenWindow: suspend (ChatSearchWindow, ChatSearchSession) -> Boolean, onClose: () -> Unit) {
    var query by remember(session) { mutableStateOf("") }
    var kind by remember(session) { mutableStateOf<ChatSearchKind?>(null) }
    var filterMenu by remember(session) { mutableStateOf(false) }
    val criteria = ChatSearchCriteria(query.trim(), kind)
    val previews = (session as? PreviewConcealmentSource)?.previewConcealment
    val previewVersion = previews?.collectAsState()?.value?.version ?: 0L
    fun previewsCurrent() = (previews?.value?.version ?: 0L) == previewVersion
    var results by remember(session, criteria, previewVersion) { mutableStateOf(emptyList<ChatSearchHit>()) }
    var total by remember(session, criteria, previewVersion) { mutableIntStateOf(0) }
    var cursor by remember(session, criteria, previewVersion) { mutableLongStateOf(0) }
    var nextCursor by remember(session, criteria, previewVersion) { mutableLongStateOf(0) }
    val seen = remember(session, criteria, previewVersion) { mutableSetOf<Long>() }
    var retry by remember(session, criteria, previewVersion) { mutableIntStateOf(0) }
    var busy by remember(session, criteria, previewVersion) { mutableStateOf(criteria.active) }
    var failure by remember(session, criteria, previewVersion) { mutableStateOf<String?>(null) }
    var opening by remember(session, previewVersion) { mutableStateOf(false) }
    var openFailure by remember(session, criteria, previewVersion) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(onOpenWindow)

    LaunchedEffect(session, criteria, cursor, retry, previewVersion) {
        if (!criteria.active) { busy = false; return@LaunchedEffect }
        busy = true
        failure = null
        try {
            if (cursor == 0L) delay(300)
            if (!previewsCurrent()) return@LaunchedEffect
            val page = session.search(criteria, cursor)
            coroutineContext.ensureActive()
            if (!session.isCurrent() || !previewsCurrent()) return@LaunchedEffect
            // A filtered/empty page may still have a continuation; never derive
            // the next cursor from the visible rows or repeat a native page.
            val safeHits = page.hits.filter { it.chatId == session.chatId && it.messageId > 0 }
            results = (results + safeHits).distinctBy { it.messageId }
            total = page.totalCount
            seen += cursor
            nextCursor = nextChatSearchCursor(cursor, page.nextFromMessageId, seen)
        } catch (e: CancellationException) { throw e }
        catch (_: ChatSearchOwnerChanged) {}
        catch (_: SearchPreviewChanged) {}
        catch (_: Exception) { if (session.isCurrent() && previewsCurrent()) failure = "Не удалось выполнить поиск" }
        finally { busy = false }
    }

    fun select(hit: ChatSearchHit) {
        if (opening || busy || !session.isCurrent() || !previewsCurrent() || hit.chatId != session.chatId) return
        opening = true
        openFailure = null
        scope.launch {
            try {
                val window = session.window(hit.messageId)
                coroutineContext.ensureActive()
                if (session.isCurrent() && previewsCurrent() &&
                    (window == null || !currentOpen(window, session))) {
                    openFailure = "Сообщение недоступно или уже удалено"
                }
            } catch (e: CancellationException) { throw e }
            catch (_: ChatSearchOwnerChanged) {}
            catch (_: SearchPreviewChanged) {}
            catch (_: Exception) { if (session.isCurrent() && previewsCurrent()) openFailure = "Не удалось загрузить сообщение" }
            finally { opening = false }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Поиск по чату") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).testTag("chatSearchPane")) {
                OutlinedTextField(query, { query = it }, singleLine = true, enabled = !opening,
                    label = { Text("Искать в этом чате") }, modifier = Modifier.fillMaxWidth().testTag("chatSearchQuery"))
                Box {
                    TextButton(onClick = { filterMenu = true }, enabled = !opening,
                        modifier = Modifier.testTag("chatSearchFilter")) { Text(kind.label()) }
                    DropdownMenu(expanded = filterMenu, onDismissRequest = { filterMenu = false }) {
                        (listOf<ChatSearchKind?>(null) + ChatSearchKind.entries).forEach { item ->
                            DropdownMenuItem(onClick = { kind = item; filterMenu = false }) { Text(item.label()) }
                        }
                    }
                }
                if (busy || opening) LinearProgressIndicator(Modifier.fillMaxWidth())
                failure?.let {
                    Text(it, color = MaterialTheme.colors.error)
                    TextButton(enabled = !busy && !opening, onClick = { retry++ }, modifier = Modifier.testTag("chatSearchRetry")) {
                        Text("Повторить")
                    }
                }
                openFailure?.let { Text(it, color = MaterialTheme.colors.error) }
                if (!criteria.active) Text("Введите запрос или выберите тип вложения")
                else if (results.isEmpty() && !busy && failure == null) {
                    Text(if (nextCursor != 0L) "На этой странице нет результатов" else "Ничего не найдено")
                } else if (results.isNotEmpty()) Text("Загружено: ${results.size} (найдено Telegram: $total)")
                LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth()) {
                    items(results, key = { it.messageId }) { hit ->
                        Column(Modifier.fillMaxWidth().clickable(enabled = !busy && !opening) { select(hit) }
                            .testTag("chatSearchResult-${hit.messageId}").padding(8.dp)) {
                            Text(hit.text.ifBlank { "Сообщение" })
                            if (hit.dateSeconds > 0) Text(searchDateLabel(hit.dateSeconds), style = MaterialTheme.typography.caption)
                        }
                        Divider()
                    }
                }
                if (nextCursor != 0L && failure == null) {
                    TextButton(enabled = !busy && !opening, onClick = { cursor = nextCursor },
                        modifier = Modifier.testTag("chatSearchMore")) { Text("Загрузить ещё") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose, modifier = Modifier.testTag("chatSearchClose")) { Text("Закрыть") } },
    )
}

private fun searchDateLabel(epochSeconds: Long): String {
    val date = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(TimeZone.currentSystemDefault())
    return "${date.year}-${date.monthNumber.toString().padStart(2, '0')}-${date.dayOfMonth.toString().padStart(2, '0')} ${date.hour.toString().padStart(2, '0')}:${date.minute.toString().padStart(2, '0')}"
}
