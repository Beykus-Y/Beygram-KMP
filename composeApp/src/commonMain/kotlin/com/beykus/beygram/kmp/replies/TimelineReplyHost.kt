package com.beykus.beygram.kmp.replies

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.UiMessage
import com.beykus.beygram.kmp.ui.TimelineReplyQuote as ReplyQuoteSurface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext

/** One native privacy receipt watch belongs to the exact mounted chat/window.
 * Actual lazy message bubbles request their own previews, not every history row. */
@Composable
internal fun rememberTimelineReplySlot(
    gateway: TimelineReplyGateway?, chatId: Long?, windowRevision: Long,
): (@Composable (UiMessage, Boolean) -> Unit)? {
    if (gateway == null || chatId == null) return null
    val owner by gateway.replyOwner.collectAsState()
    val probe by gateway.replyProbe.collectAsState()
    val expectedOwner = owner ?: return null
    val expectedProbe = probe
    var session by remember(gateway, chatId, expectedOwner, expectedProbe, windowRevision) {
        mutableStateOf<TimelineReplySession?>(null)
    }
    LaunchedEffect(gateway, chatId, expectedOwner, expectedProbe, windowRevision) {
        if (gateway.replyOwner.value != expectedOwner || gateway.replyProbe.value != expectedProbe) return@LaunchedEffect
        val opened = try { gateway.openTimelineReplies(chatId, expectedProbe) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null } ?: return@LaunchedEffect
        session = opened
        try { awaitCancellation() }
        finally {
            withContext(NonCancellable) { opened.close() }
            if (session === opened) session = null
        }
    }
    val active = session?.takeIf { it.isCurrent() } ?: return null
    return { message, compact ->
        val target = message.replyTargetId
        if (!message.deleted && target != null) {
            key(active, message.id, target) {
                TimelineReplyRow(active, message.id, target, compact)
            }
        }
    }
}

@Composable
private fun TimelineReplyRow(session: TimelineReplySession, source: Long, target: Long, compact: Boolean) {
    val revision by session.changes.collectAsState(initial = session.revisionNow())
    var cached by remember(session, source, target) { mutableStateOf<TimelineReplyQuote?>(null) }
    var terminal by remember(session, source, target) { mutableStateOf(false) }
    LaunchedEffect(session, source, target, revision.receipt) {
        val existing = cached
        if (existing != null && !session.retains(existing)) {
            // A relevant denial/update removes the old payload permanently.
            // Reentering the native window may inspect current data anew.
            cached = null
            terminal = true
        }
        if (cached != null || terminal || !session.isCurrent() || !session.isStable()) return@LaunchedEffect
        when (val result = session.preview(source, target)) {
            is ReplyPreviewFetch.Found -> if (session.retains(result.quote)) {
                cached = result.quote
                terminal = true
            }
            ReplyPreviewFetch.Omit -> terminal = true
            ReplyPreviewFetch.Retry -> Unit
        }
    }
    LaunchedEffect(cached, revision) {
        val existing = cached
        if (existing != null && !session.retains(existing)) {
            cached = null
            terminal = true
        }
    }
    // A pre-suspension privacy receipt can be in progress. Do not display
    // during the pending barrier, even before its final denial facts commit.
    val shown = cached?.takeIf { session.isStable() && session.retains(it) }
    if (shown != null && revision == session.revisionNow()) {
        ReplyQuoteSurface(shown.title, shown.text, compact = compact)
        Spacer(Modifier.height(4.dp))
    }
}
