package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.drafts.TextDraftSession
import com.beykus.beygram.kmp.drafts.TextDraftStatus
import com.beykus.beygram.kmp.drafts.TextDraftView
import com.beykus.beygram.kmp.search.ChatSearchGateway
import com.beykus.beygram.kmp.search.ChatSearchSession
import com.beykus.beygram.kmp.search.ChatSearchWindow
import com.beykus.beygram.kmp.search.GlobalSearchSessionState
import com.beykus.beygram.kmp.ui.UiTextDraftBinding
import kotlinx.coroutines.*

/** A prepared global hit stays bound to its exact source search and owner.
 * Nothing is installed until the target chat's own timeline is mounted. */
internal class GlobalHistoricalJump(
    val previous: ChatRow?, val previousArchive: Boolean, val target: ChatRow, val window: ChatSearchWindow,
    val nativeSession: ChatSearchSession, val search: GlobalSearchSessionState,
    val ownerCurrent: () -> Boolean, val sourceCurrent: () -> Boolean,
) {
    val sameChat: Boolean get() = previous?.id == target.id
}

/** One selected-chat route. Snapshot fields retain the same lifetime as the
 * selected-chat timeline; native authority remains with the exact session. */
internal class HistoricalChatRoute {
    var anchorId by mutableStateOf<Long?>(null)
    var session by mutableStateOf<ChatSearchSession?>(null)
    var preparing by mutableStateOf(false)
    var transition by mutableLongStateOf(0L)
    var ownerRevision by mutableLongStateOf(-1L)
    var holdLatestForIdentity by mutableStateOf(false)

    fun invalidOwner(verified: Boolean, revision: Long): Boolean =
        !verified || ownerRevision != revision || session?.isCurrent() != true

    fun canPage(): Boolean = anchorId == null || session?.supportsHistoricalPaging == true

    suspend fun openWindow(
        chatId: Long,
        window: ChatSearchWindow,
        searchSession: ChatSearchSession,
        gateway: ChatSearchGateway,
        ownerCurrent: () -> Boolean,
        draftResumePending: () -> Boolean,
        voiceBusy: () -> Boolean,
        draftRequired: Boolean,
        draftProvider: () -> TextDraftSession?,
        stillSelected: () -> Boolean,
        replaceWindow: () -> Boolean,
        onInstalled: () -> Unit,
    ): Boolean {
        val revision = searchSession.ownerRevision
        suspend fun authorized(): Boolean = ownerCurrent() && searchSession.chatId == chatId &&
            searchSession.isCurrent() && window.chatId == chatId &&
            ((searchSession as? PreviewConcealmentSource)?.previewConcealment?.value?.version ?: 0L) == window.previewVersion &&
            gateway.chatSearchIdentityVerified.value &&
            gateway.chatSearchOwnerRevision.value == revision && searchSession.isWindowCurrent(window) &&
            // isWindowCurrent may suspend; repeat the local and native identity gates.
            ownerCurrent() && searchSession.isCurrent() && gateway.chatSearchIdentityVerified.value &&
            ((searchSession as? PreviewConcealmentSource)?.previewConcealment?.value?.version ?: 0L) == window.previewVersion &&
            gateway.chatSearchOwnerRevision.value == revision
        if (!authorized() || draftResumePending() || voiceBusy()) return false
        val draft = draftProvider()
        if (draftRequired && (draft == null || !draft.isCurrent())) return false
        val wasAnchored = anchorId != null
        val opening = ++transition
        preparing = true
        var installed = false
        try {
            // The exact native identity lock also admits draft fetch/write/send.
            if (draft != null && !draft.setHistoricalHold(true)) return false
            currentCoroutineContext().ensureActive()
            if (transition != opening || !authorized() || transition != opening ||
                (draft != null && draftProvider() !== draft) || voiceBusy()) return false
            currentCoroutineContext().ensureActive()
            if (!replaceWindow()) return false
            session = searchSession
            anchorId = window.targetId
            ownerRevision = revision
            onInstalled()
            installed = true
            return true
        } finally {
            if (!installed && !wasAnchored && transition == opening && anchorId == null &&
                stillSelected() && draft != null && draftProvider() === draft) {
                withContext(NonCancellable) { draft.setHistoricalHold(false) }
            }
            if (transition == opening) preparing = false
        }
    }
}

/** Non-composable binding construction deliberately keeps mutable editor
 * authority checks at invocation time, rather than capturing checked booleans. */
internal fun buildWorkspaceDraftBinding(
    chatId: Long?,
    editActive: Boolean,
    draftReady: Boolean,
    session: TextDraftSession?,
    view: TextDraftView?,
    replyId: Long?,
    live: Boolean,
    currentWindow: () -> Boolean,
    selectedId: () -> Long?,
    currentReplyId: () -> Long?,
    currentEditActive: () -> Boolean,
    clearReply: () -> Unit,
    refresh: () -> Unit,
): UiTextDraftBinding? {
    if (editActive || !draftReady || chatId == null || session == null || view == null || !session.isCurrent()) return null
    val current = { currentWindow() && session.isCurrent() }
    val retry: (() -> Unit)? = if (view.status == TextDraftStatus.Failed && live)
        ({ if (currentWindow()) session.retry() }) else null
    return UiTextDraftBinding(
        chatId = chatId, text = view.text, revision = view.revision,
        statusText = if (!live) null else when (view.status) {
            TextDraftStatus.Loading -> "Проверяем черновик Telegram…"
            TextDraftStatus.Unsupported -> "Этот тип черновика Telegram не изменяется"
            TextDraftStatus.Failed -> "Не удалось синхронизировать черновик"
            else -> null
        },
        isCurrent = current,
        isUnchanged = { current() && session.state.value.revision == view.revision },
        edit = { text -> if (currentWindow()) session.edit(text) },
        submit = { revision, text ->
            check(currentWindow() && selectedId() == chatId && currentReplyId() == replyId && !currentEditActive())
            session.submit(revision, text, replyId)
            if (selectedId() == chatId) {
                if (currentReplyId() == replyId) clearReply()
                refresh()
            }
        },
        retry = retry,
        consumeAttachmentCaption = { revision, text -> session.consumeAcceptedAttachmentCaption(revision, text) },
    )
}

internal fun workspaceHistoricalBanner(active: Boolean, revoked: Boolean = false, onLatest: () -> Unit): (@Composable () -> Unit)? =
    if (!active) null else ({
        BoxWithConstraints(Modifier.fillMaxWidth().testTag("chatSearchHistoricalBanner").padding(horizontal = 8.dp)) {
            val text = if (revoked) "Контекст больше недоступен. Доступ изменился."
                else "Найденное сообщение\nДля отправки вернитесь к последним"
            val textTag = if (revoked) "globalMessageRevoked" else "chatSearchHistoricalText"
            // The chat pane may be much narrower than the window (and font scale
            // may be enlarged). Keep the text at full width rather than letting
            // the action's intrinsic width leave a few characters per line.
            val stacked = maxWidth < 440.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
            if (stacked) {
                Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                    Text(text, modifier = Modifier.fillMaxWidth().testTag(textTag))
                    TextButton(onClick = onLatest,
                        modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp).testTag("chatSearchLatest")) {
                        Text("К последним сообщениям")
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(text, modifier = Modifier.weight(1f).testTag(textTag))
                    TextButton(onClick = onLatest, modifier = Modifier.testTag("chatSearchLatest")) {
                        Text("К последним сообщениям")
                    }
                }
            }
        }
    })

/** A delayed fetch cannot complete into a replaced chat or historical window.
 * Never use the live gateway as a fallback for an anchored native session. */
internal fun loadWorkspaceOlderPage(
    scope: CoroutineScope,
    gateway: Telegram,
    chatId: Long?,
    route: HistoricalChatRoute,
    timeline: ChatTimeline,
    paging: Boolean,
    windowRevision: Long,
    currentRevision: () -> Long,
    currentTimeline: () -> ChatTimeline,
    selectedId: () -> Long?,
    begin: () -> Unit,
    onPage: (Long, HistoryPage) -> Unit,
    onError: () -> Unit,
    finish: () -> Unit,
) {
    val before = timeline.olderAnchor() ?: return
    val historical = route.session
    if (paging || chatId == null || (route.anchorId != null && historical?.supportsHistoricalPaging != true)) return
    begin()
    fun currentWindow() = selectedId() == chatId && currentTimeline() === timeline &&
        currentRevision() == windowRevision && route.session === historical && (historical == null || historical.isCurrent())
    scope.launch {
        try {
            val older = if (historical != null) historical.olderPage(before) else gateway.olderHistoryPage(chatId, before)
            if (currentWindow()) onPage(before, older)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (currentWindow()) onError() }
        finally { if (currentWindow()) finish() }
    }
}
