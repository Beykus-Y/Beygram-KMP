package com.beykus.beygram.kmp.calls

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.LocalDesktopChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@Composable
internal fun CallHistoryHost(gateway: CallHistoryGateway, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val owner by gateway.callHistoryOwner.collectAsState()
    val probe by gateway.callHistoryProbe.collectAsState()
    val revision by gateway.callHistoryRevision.collectAsState()
    val expectedOwner = owner
    val expectedProbe = probe
    val compact = LocalDesktopChrome.current.compactLayout
    val p = workspaceColors()
    val g = workspaceGeometry()
    Column(modifier.testTag("callHistoryPane")) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = if (compact) 20.dp else 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Звонки", Modifier.weight(1f).testTag("callHistoryTitle"), color = p.text,
                fontSize = if (!compact) 18.sp else if (g.classic) 22.sp else if (g.tonal) 24.sp else 26.sp,
                fontWeight = if (g.tonal) FontWeight.Normal else FontWeight.Medium)
            if (!compact) TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp)
                .testTag("callHistoryClose")) { Text("Назад") }
        }
        if (expectedOwner == null) {
            CallHistoryNotice("Проверяем аккаунт Telegram…")
        } else key(gateway, expectedOwner, expectedProbe) {
            var session by remember { mutableStateOf<CallHistorySession?>(null) }
            var opening by remember { mutableStateOf(true) }
            var attempt by remember { mutableIntStateOf(0) }
            LaunchedEffect(attempt) {
                val opened = try {
                    session = null
                    opening = true
                    if (gateway.callHistoryOwner.value != expectedOwner || gateway.callHistoryProbe.value != expectedProbe) null
                    else gateway.openCallHistory(expectedProbe).let { candidate ->
                        if (candidate != null && !candidate.isCurrent()) { candidate.close(); null } else candidate
                    }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                opening = false
                session = opened
                if (opened != null) try {
                    opened.loadMore()
                    awaitCancellation()
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { session = null }
                finally { opened.close() }
            }
            // Observe the exact receipt revision; never keep old private rows
            // on a Ready hold, after a privacy update, or after a retired host.
            val active = remember(session, revision) { session?.takeIf { it.isCurrent() } }
            LaunchedEffect(session, revision) { session?.takeUnless { it.isCurrent() }?.close() }
            if (opening) LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
            else if (active == null || !active.isCurrent()) {
                CallHistoryNotice(if (session == null) "Не удалось открыть историю звонков"
                    else "История звонков изменилась")
                TextButton(onClick = { attempt++ }, modifier = Modifier.fillMaxWidth()
                    .heightIn(min = 48.dp).testTag("callHistoryRefresh")) { Text("Обновить") }
            } else {
                CallHistoryRows(active, compact, refresh = { attempt++ })
            }
        }
    }
}

@Composable
private fun CallHistoryNotice(label: String) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), contentAlignment = Alignment.Center) {
        Text(label, color = workspaceColors().muted)
    }
}

@Composable
private fun CallHistoryRows(session: CallHistorySession, compact: Boolean, refresh: () -> Unit) {
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    val p = workspaceColors()
    val g = workspaceGeometry()
    if (!session.isCurrent()) return
    if (state.loading || !state.loadedOnce && !state.failed)
        LinearProgressIndicator(Modifier.fillMaxWidth(), color = p.accent)
    if (state.loadedOnce && state.rows.isEmpty() && !state.canLoadMore && !state.failed && !state.limitReached) {
        CallHistoryNotice("Звонков пока нет")
        return
    }
    val shape = RoundedCornerShape(g.cardRadius)
    Box(
        Modifier.fillMaxSize().padding(horizontal = if (compact) 16.dp else 8.dp,
            vertical = if (compact) 4.dp else 0.dp)
            .workspaceSurface(shape, p.panel, outline = g.classic, elevated = g.glass),
    ) {
        LazyColumn(Modifier.fillMaxSize().testTag("callHistoryList"),
            contentPadding = PaddingValues(vertical = 4.dp)) {
            items(state.rows, key = { "${it.chatId}:${it.messageId}" }) { call ->
                CallHistoryListRow(call)
                if (g.dividers) Divider(color = p.line, modifier = Modifier.padding(start = 20.dp))
            }
            item {
                when {
                    state.limitReached -> {
                        CallHistoryNotice("Достигнут предел страниц этого сеанса")
                        TextButton(onClick = refresh, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text("Обновить")
                        }
                    }
                    state.failed -> {
                        CallHistoryNotice("Не удалось загрузить звонки")
                        TextButton(onClick = { if (session.isCurrent()) scope.launch { session.loadMore() } },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("callHistoryRetry")) {
                            Text("Повторить")
                        }
                    }
                    state.canLoadMore -> TextButton(
                        onClick = { if (session.isCurrent()) scope.launch { session.loadMore() } },
                        enabled = !state.loading,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("callHistoryMore"),
                    ) { Text(if (state.loading) "Загружаем…" else "Показать ещё") }
                    else -> Unit
                }
            }
        }
    }
}

@Composable
private fun CallHistoryListRow(call: CallHistoryRow) {
    val p = workspaceColors()
    val g = workspaceGeometry()
    val danger = MaterialTheme.colors.error
    val tone = when (call.status) {
        CallHistoryStatus.Missed, CallHistoryStatus.Declined -> danger
        CallHistoryStatus.NoAnswer -> if (call.outgoing) p.muted else danger
        CallHistoryStatus.Answered -> if (call.outgoing) p.muted
            else if (p.panel.luminance() < 0.5f) Color(0xFF8AD8A4) else Color(0xFF177341)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("callHistoryRow")
        .padding(horizontal = 20.dp, vertical = 10.dp)) {
        // Keep readable title/summary/date at compact desktop pane widths and
        // enlarged fonts. No clickable call or avatar download affordance.
        val stackDate = maxWidth < 270.dp || LocalDensity.current.fontScale >= 1.3f
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val initial = call.title.trim().firstOrNull()?.takeIf { it.isLetterOrDigit() }
            Box(Modifier.size(48.dp).background(p.selection, CircleShape), contentAlignment = Alignment.Center) {
                if (initial == null) DesktopGlyphIcon(DesktopGlyph.Phone, p.accentInk, Modifier.size(22.dp))
                else Text(initial.uppercaseChar().toString(), color = p.accentInk, fontSize = 20.sp,
                    fontWeight = FontWeight.Medium)
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(call.title.ifBlank { "Звонок" }, Modifier.fillMaxWidth(),
                    color = if (call.status == CallHistoryStatus.Missed) danger else p.text,
                    fontSize = 16.sp, fontWeight = if (g.classic) FontWeight.Medium else FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (call.outgoing) "↗" else "↙", color = tone, fontSize = 16.sp)
                    Spacer(Modifier.width(4.dp))
                    Text(call.summary(), Modifier.weight(1f), color = tone, fontSize = 14.sp)
                }
                if (stackDate) Text(callDateLabel(call.dateSeconds), color = p.muted, fontSize = 12.sp)
            }
            if (!stackDate) {
                Spacer(Modifier.width(8.dp))
                Text(callDateLabel(call.dateSeconds), color = p.muted, fontSize = 12.sp)
            }
        }
    }
}

internal fun CallHistoryRow.summary(): String {
    val kind = if (video) "видеозвонок" else "звонок"
    val direction = if (outgoing) "Исходящий" else "Входящий"
    return when (status) {
        CallHistoryStatus.Answered -> "$direction · $kind · ${callDuration(durationSeconds)}"
        CallHistoryStatus.Missed -> "$direction · Пропущенный · $kind"
        CallHistoryStatus.Declined -> "$direction · Отклонён · $kind"
        CallHistoryStatus.NoAnswer -> "$direction · $kind · без ответа"
    }
}

internal fun callDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    val hours = safe / 3600
    val minutes = safe % 3600 / 60
    val secs = (safe % 60).toString().padStart(2, '0')
    return if (hours > 0) "$hours:${minutes.toString().padStart(2, '0')}:$secs" else "$minutes:$secs"
}

@OptIn(ExperimentalTime::class)
private fun callDateLabel(seconds: Long): String {
    val zone = TimeZone.currentSystemDefault()
    val local = Instant.fromEpochSeconds(seconds).toLocalDateTime(zone)
    val today = Clock.System.now().toLocalDateTime(zone).date
    return if (local.date == today)
        "${local.hour.toString().padStart(2, '0')}:${local.minute.toString().padStart(2, '0')}"
    else local.date.toString().let { iso -> "${iso.substring(8, 10)}.${iso.substring(5, 7)}.${iso.substring(2, 4)}" }
}
