package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.interactions.MessageInteractionsGateway
import com.beykus.beygram.kmp.interactions.ReactionParticipantsGateway
import com.beykus.beygram.kmp.interactions.ParticipantReaction
import com.beykus.beygram.kmp.stickers.RichChatMediaSlot
import com.beykus.beygram.kmp.stickers.RichMediaMessage
import com.beykus.beygram.kmp.ui.*
import com.beykus.beygram.kmp.ui.interactions.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Auto-filled edit text is private to this operation, never the ordinary
 * chat draft. Object identity retires even same-message reopen callbacks. */
internal class WorkspaceEditSession(
    val messageId: Long, val preview: UiReplyPreview, initialText: String, val previewVersion: Long = 0L,
) {
    var text by mutableStateOf(initialText)
}

internal fun buildWorkspaceMessageEditBinding(
    chatId: Long?,
    interactions: MessageInteractionsGateway?,
    active: WorkspaceEditSession?,
    currentWindow: () -> Boolean,
    currentSession: () -> WorkspaceEditSession?,
    onAccepted: () -> Unit,
    previewStillVisible: (WorkspaceEditSession) -> Boolean = { true },
): UiMessageEditBinding? {
    if (chatId == null || interactions == null || active == null) return null
    fun current(): Boolean = currentWindow() && currentSession() === active && previewStillVisible(active)
    val text = active.text
    return UiMessageEditBinding(
        chatId = chatId,
        sessionKey = active,
        text = text,
        isCurrent = ::current,
        isUnchanged = { current() && active.text == text },
        edit = { if (current()) active.text = it },
        submit = { submitted ->
            check(current() && active.text == submitted)
            interactions.editMessage(chatId, active.messageId, submitted) {
                current() && active.text == submitted
            }
            if (current()) onAccepted()
        },
    )
}

/** Leave callbacks and native message semantics intact, but keep the message
 * decoration and projection dataflow out of TelegramSurface's large constructor. */
internal fun workspaceMessageDecorator(
    interactions: MessageInteractionsGateway?,
    chat: ChatRow?,
    scope: CoroutineScope,
    activeReactions: (Long) -> List<UiReaction>,
    currentRow: (Long) -> TextRow?,
    previewVersion: () -> Long,
    concealedSince: (Long, Long) -> Boolean,
    setReply: (Triple<Long, UiReplyPreview, Long>) -> Unit,
    setEdit: (Pair<Long, UiReplyPreview>, Pair<Long, String>) -> Unit,
    forward: (Long) -> Unit,
    safeCopy: (String) -> Boolean,
    onError: (String) -> Unit,
    refreshReactions: suspend (Long, Long) -> Unit,
    managePin: ((UiMessage) -> (() -> Unit)?)? = null,
): (@Composable (UiMessage, @Composable () -> Unit) -> Unit)? {
    if (interactions == null || chat == null) return null
    return { msg, content ->
        val reactions = activeReactions(msg.id)
        MessageContextMenuAnchor(
            canReply = !msg.deleted && msg.id > 0L,
            canCopy = msg.text.isNotBlank(),
            canEdit = msg.outgoing && !msg.deleted && !msg.hasConcealedText && msg.id > 0L && msg.text.isNotBlank(),
            canForward = !msg.deleted && msg.id > 0L,
            canDelete = !msg.deleted && msg.id > 0L,
            onManagePin = managePin?.invoke(msg),
            onAction = { action ->
                when (action) {
                    UiMessageAction.Reply -> scope.launch {
                        val requestedAt = previewVersion()
                        val preview = runCatching { interactions.replyPreview(chat.id, msg.id) }.getOrNull()
                        val current = currentRow(msg.id)?.takeUnless { it.deleted } ?: return@launch
                        setReply(Triple(msg.id, UiReplyPreview(
                            title = preview?.senderName?.ifBlank { chat.title } ?: chat.title,
                            text = when {
                                current.hasConcealedText -> current.body
                                concealedSince(msg.id, requestedAt) -> CONCEALED_MESSAGE_TEXT
                                else -> preview?.text?.ifBlank { current.body } ?: current.body
                            },
                            isEdit = false,
                        ), requestedAt))
                    }
                    UiMessageAction.Copy -> scope.launch {
                        val requestedAt = previewVersion()
                        val fresh = runCatching { interactions.copyText(chat.id, msg.id) }.getOrNull()
                        val current = currentRow(msg.id) ?: return@launch
                        // A stale captured menu must not reintroduce a pre-edit
                        // raw body after its current projection became concealed.
                        val copied = when {
                            current.hasConcealedText -> current.body
                            concealedSince(msg.id, requestedAt) -> CONCEALED_MESSAGE_TEXT
                            else -> fresh?.ifBlank { current.body } ?: current.body
                        }
                        if (copied.isNotBlank() && !safeCopy(copied)) onError(CLIPBOARD_BUSY_MESSAGE)
                    }
                    UiMessageAction.Edit -> {
                        val current = currentRow(msg.id)
                        if (current != null && current.outgoing && !current.deleted && !current.hasConcealedText &&
                            current.id > 0L && current.body.isNotBlank() && !concealedSince(msg.id, previewVersion())) setEdit(
                            msg.id to UiReplyPreview("Редактирование", current.body, isEdit = true),
                            chat.id to current.body,
                        )
                    }
                    UiMessageAction.Forward -> forward(msg.id)
                    UiMessageAction.Delete -> scope.launch {
                        // observeHistory / changedTimelineRows update the row; no reload++.
                        runCatching { interactions.deleteMessage(chat.id, msg.id, forEveryone = true) }
                            .onFailure { onError("Не удалось удалить сообщение.") }
                    }
                }
            },
            onReaction = { emoji ->
                scope.launch {
                    val chosen = reactions.any { it.emoji == emoji && it.chosen }
                    runCatching {
                        if (chosen) interactions.removeReaction(chat.id, msg.id, emoji)
                        else interactions.addReaction(chat.id, msg.id, emoji)
                    }
                    refreshReactions(chat.id, msg.id)
                }
            },
            content = content,
        )
    }
}

internal fun workspaceRichMediaSlot(enabled: Boolean, getRich: (Long) -> RichMediaMessage?): (@Composable (UiMessage) -> Boolean)? =
    if (!enabled) null else ({ msg ->
        val rich = getRich(msg.id)
        if (rich != null && (rich.sticker != null || rich.videoNote != null)) {
            RichChatMediaSlot(rich)
            true
        } else false
    })

private class ReactionMenuLifetime { var mounted = true }

internal fun workspaceMessageFooter(
    interactions: MessageInteractionsGateway?,
    chat: ChatRow?,
    scope: CoroutineScope,
    refreshReactions: suspend (Long, Long) -> Unit,
    participantsGateway: ReactionParticipantsGateway? = null,
    participantsOwner: Long? = null,
    participantsProbe: Long = -1L,
): (@Composable (UiMessage) -> Unit)? {
    if (interactions == null || chat == null) return null
    return { msg ->
        val reactions = msg.reactions
        if (reactions.isNotEmpty()) {
            val filters = reactions.mapNotNull { reaction -> reaction.participantFilter()?.let { it to reaction.count } }.distinctBy { it.first }
            val lifetime = remember(chat.id, msg.id, participantsOwner, participantsProbe, filters.map { it.first }) { ReactionMenuLifetime() }
            DisposableEffect(lifetime) { onDispose { lifetime.mounted = false } }
            var requested by remember(lifetime) { mutableStateOf<ParticipantReaction?>(null) }
            val currentDeleted by rememberUpdatedState(msg.deleted)
            fun currentOwner() = lifetime.mounted && participantsOwner != null && participantsOwner > 0L &&
                participantsGateway != null && participantsGateway.reactionParticipantsOwner.value == participantsOwner &&
                participantsGateway.reactionParticipantsProbe.value == participantsProbe && !currentDeleted && msg.id > 0L
            val currentFilters by rememberUpdatedState(filters)
            Spacer(Modifier.height(4.dp))
            MessageReactionBar(
                reactions = reactions,
                onReactionClick = { reaction ->
                    if (reaction.emoji.isNotBlank()) {
                        scope.launch {
                            runCatching {
                                if (reaction.chosen) interactions.removeReaction(chat.id, msg.id, reaction.emoji)
                                else interactions.addReaction(chat.id, msg.id, reaction.emoji)
                            }
                            refreshReactions(chat.id, msg.id)
                        }
                    }
                },
                onViewParticipants = if (currentOwner() && filters.isNotEmpty()) ({ reaction ->
                    val filter = reaction.participantFilter()
                    if (!currentOwner() || filter == null || currentFilters.none { it.first == filter }) false
                    else { requested = filter; true }
                }) else null,
            )
            val initial = requested
            if (initial != null && currentFilters.any { it.first == initial } && currentOwner() && participantsGateway != null && participantsOwner != null) {
                ReactionParticipantsDialog(participantsGateway, participantsOwner, participantsProbe, chat.id, msg.id,
                    initial, filters, onDismiss = { requested = null })
            }
        }
    }
}

internal fun projectWorkspaceMessages(
    rows: List<TextRow>,
    readThrough: Long?,
    reactions: Map<Long, List<UiReaction>>,
    timeLabel: (Long) -> String,
): List<UiMessage> = projectWorkspaceMessages(rows, readThrough, reactions, timeLabel, WorkspaceDayContext.current())

internal fun projectWorkspaceMessages(
    rows: List<TextRow>,
    readThrough: Long?,
    reactions: Map<Long, List<UiReaction>>,
    timeLabel: (Long) -> String,
    dayContext: WorkspaceDayContext,
    linkPreviews: Map<Long, UiTimelineLinkPreview> = emptyMap(),
): List<UiMessage> = rows.map { row ->
    UiMessage(
        id = row.id,
        text = row.body,
        outgoing = row.outgoing,
        status = when (row.status) {
            TextStatus.Sent -> UiMessageStatus.Sent
            TextStatus.Pending -> UiMessageStatus.Pending
            TextStatus.Failed -> UiMessageStatus.Failed
        },
        media = row.media?.workspaceMedia(),
        timeLabel = timeLabel(row.sentAtEpochSeconds),
        read = row.outgoing && row.status == TextStatus.Sent && row.id > 0 &&
            readThrough?.let { row.id <= it } == true,
        deleted = row.deleted,
        edited = row.edited,
        originalText = row.originalBody,
        reactions = reactions[row.id].orEmpty(),
        // Ghost-memory-only/deleted rows have no fresh native time authority.
        day = row.sentAtEpochSeconds.takeUnless { row.deleted }?.let(dayContext::messageDay),
        replyTargetId = row.replyTargetId?.takeUnless { row.deleted },
        textStyles = row.textStyles,
        hasConcealedText = row.hasConcealedText,
        linkPreview = linkPreviews[row.id].takeUnless { row.deleted || row.hasConcealedText || row.status != TextStatus.Sent },
    )
}

/** Re-evaluate the exact native scope on receipt changes, even when the
 * supplied timeline is a cached page and did not publish new rows. */
@Composable
internal fun workspaceTimelineMessages(
    rows: List<TextRow>,
    readThrough: Long?,
    reactions: Map<Long, List<UiReaction>>,
    timeLabel: (Long) -> String,
    gateway: TdGateway?,
    chatId: Long?,
): List<UiMessage> {
    val liveCards: Map<Long, UiTimelineLinkPreview> = if (gateway != null && chatId != null &&
        rows.any { it.linkPreview != null }) {
        // A state read schedules recomposition; the predicate itself always
        // samples the current receipt, never a remembered authorization result.
        gateway.timelineLinkPreviewChanges.collectAsState(initial = 0L).value
        rows.mapNotNull { row -> gateway.visibleTimelineLinkPreview(chatId, row)?.let { row.id to it } }.toMap()
    } else emptyMap()
    return projectWorkspaceMessages(rows, readThrough, reactions, timeLabel, WorkspaceDayContext.current(), liveCards)
}
