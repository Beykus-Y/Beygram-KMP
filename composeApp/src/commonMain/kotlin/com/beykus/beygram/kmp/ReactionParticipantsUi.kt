package com.beykus.beygram.kmp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.interactions.*
import com.beykus.beygram.kmp.ui.interactions.UiReaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

private const val PARTICIPANT_MAX_ROWS = 800

internal fun UiReaction.participantFilter(): ParticipantReaction? = when {
    isPaid || !canListParticipants || count <= 0 -> null
    customEmojiId > 0L -> ParticipantReaction.Custom(customEmojiId)
    emoji.isNotBlank() -> ParticipantReaction.Emoji(emoji)
    else -> null
}
private fun ParticipantReaction.label(): String = when (this) {
    is ParticipantReaction.Emoji -> value
    is ParticipantReaction.Custom -> "Премиум-эмодзи"
}

@Composable
internal fun ReactionParticipantsDialog(
    gateway: ReactionParticipantsGateway, owner: Long, probe: Long, chatId: Long, messageId: Long,
    initial: ParticipantReaction, filters: List<Pair<ParticipantReaction, Int>>, onDismiss: () -> Unit,
) {
    val liveOwner by gateway.reactionParticipantsOwner.collectAsState()
    val liveProbe by gateway.reactionParticipantsProbe.collectAsState()
    fun ownerCurrent() = gateway.reactionParticipantsOwner.value == owner && gateway.reactionParticipantsProbe.value == probe
    var selected by remember(chatId, messageId, owner, probe, initial) { mutableStateOf<ParticipantReaction?>(initial) }
    var attempt by remember { mutableIntStateOf(0) }
    var opening by remember { mutableStateOf(true) }
    var session by remember { mutableStateOf<ReactionParticipantsSession?>(null) }
    LaunchedEffect(gateway, owner, probe, chatId, messageId, attempt) {
        opening = true
        session = null
        var opened: ReactionParticipantsSession? = null
        try {
            if (ownerCurrent()) opened = gateway.openReactionParticipants(chatId, messageId, probe)
            coroutineContext.ensureActive()
            if (!ownerCurrent()) return@LaunchedEffect
            session = opened
            opening = false
            if (opened != null) awaitCancellation()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (ownerCurrent()) opening = false }
        finally {
            opened?.let { withContext(NonCancellable) { it.close() } }
            if (session === opened) session = null
        }
    }
    // Even before cancellation of a pending read, no old names survive an owner/probe change.
    if (liveOwner != owner || liveProbe != probe || !ownerCurrent()) return
    AlertDialog(
        modifier = Modifier.testTag("reactionParticipantsDialog"),
        onDismissRequest = onDismiss,
        title = { Text("Участники реакций") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = selected == null, onClick = { selected = null },
                        label = { Text("Все") }, modifier = Modifier.testTag("reactionParticipantsAll"))
                    filters.forEach { (reaction, count) ->
                        FilterChip(selected = selected == reaction, onClick = { selected = reaction },
                            label = { Text("${reaction.label()} $count") })
                    }
                }
                val current = session
                if (opening) CircularProgressIndicator(Modifier.size(24.dp))
                else if (current == null) {
                    Text("Участники недоступны.")
                    TextButton(onClick = { attempt++ }) { Text("Повторить") }
                } else key(current, selected) {
                    ReactionParticipantsPageContent(current, selected, ::ownerCurrent, onRetrySession = { attempt++ })
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } },
    )
}

@Composable
private fun ReactionParticipantsPageContent(
    session: ReactionParticipantsSession, filter: ParticipantReaction?, ownerCurrent: () -> Boolean,
    onRetrySession: () -> Unit,
) {
    val observed by session.version.collectAsState()
    val acceptedVersion = remember(session, filter) { session.version.value }
    var rows by remember { mutableStateOf(emptyList<ReactionParticipantRow>()) }
    var offset by remember { mutableStateOf("") }
    var request by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var capped by remember { mutableStateOf(false) }
    fun current() = ownerCurrent() && session.isCurrent(acceptedVersion)
    val visible = observed == acceptedVersion && current()
    LaunchedEffect(observed) {
        if (!visible) { rows = emptyList(); offset = ""; loading = false; error = true }
    }
    LaunchedEffect(session, filter, request, observed) {
        if (!current() || observed != acceptedVersion) return@LaunchedEffect
        val cursor = offset
        loading = true
        error = false
        try {
            val page = session.page(filter, cursor, acceptedVersion)
            coroutineContext.ensureActive()
            if (!current()) return@LaunchedEffect
            if (page == null) { rows = emptyList(); offset = ""; error = true }
            else {
                val combined = (rows + page.rows).distinctBy { it.key to it.reaction }
                capped = combined.size > PARTICIPANT_MAX_ROWS ||
                    (combined.size == PARTICIPANT_MAX_ROWS && page.nextOffset.isNotBlank())
                rows = combined.take(PARTICIPANT_MAX_ROWS)
                offset = if (capped || page.nextOffset == cursor) "" else page.nextOffset
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { rows = emptyList(); offset = ""; error = true }
        finally { loading = false }
    }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(if (visible) rows else emptyList(), key = { "${it.key}:${it.reaction}" }) { row ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text(row.name, Modifier.weight(1f))
                if (filter == null) Text(row.reaction.label())
            }
        }
        item {
            when {
                !visible || error -> {
                    Text("Участники недоступны или доступ изменился.")
                    TextButton(onClick = onRetrySession, modifier = Modifier.testTag("reactionParticipantsRetry")) { Text("Повторить") }
                }
                loading -> CircularProgressIndicator(Modifier.size(22.dp))
                capped -> Text("Достигнут предел списка: $PARTICIPANT_MAX_ROWS участников.")
                offset.isNotBlank() -> TextButton(onClick = { if (current()) { loading = true; request++ } },
                    modifier = Modifier.testTag("reactionParticipantsMore")) { Text("Загрузить ещё") }
                rows.isEmpty() -> Text("Нет доступных участников.")
            }
        }
    }
}
