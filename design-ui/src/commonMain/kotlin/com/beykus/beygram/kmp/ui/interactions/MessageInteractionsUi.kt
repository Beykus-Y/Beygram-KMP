package com.beykus.beygram.kmp.ui.interactions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.LocalCompactReplyChrome
import com.beykus.beygram.kmp.ui.workspaceGeometry
import kotlinx.coroutines.flow.collect

val DefaultQuickReactions: List<String> = listOf("👍", "❤️", "🔥", "😂", "😮", "😢", "🙏")

enum class UiMessageAction { Reply, Copy, Edit, Forward, Delete }

/** One reaction chip under a message bubble. */
data class UiReaction(val emoji: String, val count: Int, val chosen: Boolean = false, val customEmojiId: Long = 0L, val isPaid: Boolean = false, val canListParticipants: Boolean = false)

/** Content of the reply/edit bar above the message composer. */
data class UiReplyPreview(val title: String, val text: String, val isEdit: Boolean = false)

/** One chat in the forward destination dialog. */
data class UiForwardTarget(
    val chatId: Long,
    val title: String,
    val subtitle: String = "",
    val avatar: UiMediaRef? = null,
)

/**
 * Wraps a message bubble and opens [MessageContextMenu] on right click (Desktop) or long press (Android).
 * The menu shows a quick reaction strip and the available message actions.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageContextMenuAnchor(
    onAction: (UiMessageAction) -> Unit,
    onReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
    quickReactions: List<String> = DefaultQuickReactions,
    canReply: Boolean = true,
    canCopy: Boolean = true,
    canEdit: Boolean = false,
    canForward: Boolean = true,
    canDelete: Boolean = true,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onManagePin: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box(
        modifier
            .combinedClickable(
                onClick = { onClick?.invoke() },
                onLongClick = { if (enabled) open = true },
            )
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                            event.changes.forEach { it.consume() }
                            open = true
                        }
                    }
                }
            },
    ) {
        content()
        MessageContextMenu(
            expanded = open,
            onDismissRequest = { open = false },
            quickReactions = quickReactions,
            canReply = canReply,
            canCopy = canCopy,
            canEdit = canEdit,
            canForward = canForward,
            canDelete = canDelete,
            onManagePin = onManagePin?.let { action -> { open = false; action() } },
            onAction = { action -> open = false; onAction(action) },
            onReaction = { emoji -> open = false; onReaction(emoji) },
        )
    }
}

/** Context menu with quick reactions and message actions. */
@Composable
fun MessageContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onAction: (UiMessageAction) -> Unit,
    onReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
    quickReactions: List<String> = DefaultQuickReactions,
    canReply: Boolean = true,
    canCopy: Boolean = true,
    canEdit: Boolean = false,
    canForward: Boolean = true,
    canDelete: Boolean = true,
    onManagePin: (() -> Unit)? = null,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier) {
        if (quickReactions.isNotEmpty()) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                quickReactions.forEach { emoji ->
                    Text(
                        emoji,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { onReaction(emoji) }
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
            HorizontalDivider()
        }
        if (canReply) MenuAction("Ответить", onAction, UiMessageAction.Reply)
        if (canCopy) MenuAction("Копировать", onAction, UiMessageAction.Copy)
        if (canEdit) MenuAction("Изменить", onAction, UiMessageAction.Edit)
        if (canForward) MenuAction("Переслать", onAction, UiMessageAction.Forward)
        if (onManagePin != null) DropdownMenuItem(text = { Text("Закрепление…") }, onClick = onManagePin, modifier = Modifier.testTag("messageManagePin"))
        if (canDelete) MenuAction("Удалить", onAction, UiMessageAction.Delete)
    }
}

@Composable
private fun MenuAction(label: String, onAction: (UiMessageAction) -> Unit, action: UiMessageAction) {
    val p = workspacePalette.current
    DropdownMenuItem(
        text = { Text(label, color = if (action == UiMessageAction.Delete) MaterialTheme.colorScheme.error else p.text) },
        onClick = { onAction(action) },
    )
}

/** Compact row of reaction chips shown under a message bubble. Long-press opens native participants. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageReactionBar(
    reactions: List<UiReaction>,
    onReactionClick: (UiReaction) -> Unit,
    modifier: Modifier = Modifier,
    onViewParticipants: ((UiReaction) -> Boolean)? = null,
) {
    if (reactions.isEmpty()) return
    val p = workspacePalette.current
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        reactions.forEach { reaction ->
            val openParticipants = onViewParticipants?.takeUnless { reaction.isPaid || !reaction.canListParticipants || reaction.count <= 0 }
            val background = if (reaction.chosen) p.selection else p.soft
            val tint = if (reaction.chosen) p.accentInk else p.text
            Row(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(background)
                    .combinedClickable(role = Role.Button, onClick = { onReactionClick(reaction) },
                        onLongClickLabel = if (openParticipants != null) "Участники реакций" else null,
                        onLongClick = if (openParticipants != null) ({ openParticipants(reaction); Unit }) else null)
                    .then(if (openParticipants != null) Modifier.semantics {
                        customActions = listOf(CustomAccessibilityAction("Участники реакций") { openParticipants(reaction) })
                    }.testTag("reactionParticipants-${reaction.customEmojiId}-${reaction.emoji}") else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(if (reaction.emoji.isEmpty()) "☺" else reaction.emoji, color = tint, style = MaterialTheme.typography.labelLarge)
                if (reaction.count > 0) {
                    Text(reaction.count.toString(), color = tint, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

/**
 * Reply/edit bar that sits directly above the message composer.
 * Pass [preview] to show it; pass null to hide it.
 */
@Composable
fun MessageReplyEditBar(
    preview: UiReplyPreview?,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (preview == null) return
    val p = workspacePalette.current
    val compact = LocalCompactReplyChrome.current
    val geometry = workspaceGeometry()
    val radius = if (!compact) 14.dp else if (geometry.classic) 4.dp else if (geometry.glass) 14.dp else 12.dp
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 14.dp else 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(radius))
            .then(if (compact) Modifier.testTag("compactReplyPreview") else Modifier)
            .background(p.soft)
            .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .width(3.dp)
                .height(38.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(p.accent),
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                if (preview.isEdit) "Редактирование" else preview.title.ifBlank { "Ответ" },
                color = p.accentInk,
                style = if (compact) MaterialTheme.typography.labelLarge.copy(fontSize=14.sp) else MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                preview.text,
                color = p.muted,
                style = if (compact) MaterialTheme.typography.bodySmall.copy(fontSize=13.sp) else MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onCancel, modifier = if (compact) Modifier.sizeIn(minWidth=48.dp,minHeight=48.dp) else Modifier) { Text("Отмена", color = p.accent) }
    }
}

/** Dialog to pick a chat destination for forwarding a message. */
@Composable
fun ForwardChatDialog(
    targets: List<UiForwardTarget>,
    onForward: (Long) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Переслать в",
) {
    val p = workspacePalette.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(targets, query) {
        val needle = query.trim()
        if (needle.isEmpty()) targets else targets.filter {
            it.title.contains(needle, ignoreCase = true) || it.subtitle.contains(needle, ignoreCase = true)
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth(0.92f)
                .heightIn(max = 520.dp)
                .padding(vertical = 24.dp)
                .testTag("forwardChatDialog"),
            shape = RoundedCornerShape(22.dp),
            color = p.surface,
            tonalElevation = 2.dp,
        ) {
            Column(Modifier.padding(16.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = p.text)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    label = { Text("Поиск чатов") },
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Text("Чатов нет", modifier = Modifier.padding(12.dp), color = p.muted)
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(filtered, key = { it.chatId }) { target ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(role = Role.Button) { onForward(target.chatId) }
                                    .padding(horizontal = 8.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                ForwardAvatar(target)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(target.title, color = p.text, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (target.subtitle.isNotBlank()) {
                                        Text(target.subtitle, color = p.muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Отмена", color = p.accent) }
                }
            }
        }
    }
}

@Composable
private fun ForwardAvatar(target: UiForwardTarget) {
    val p = workspacePalette.current
    val ref = target.avatar
    val loader = LocalChatMediaLoader.current
    val bitmap = key(ref, loader) {
        produceState<UiMediaState?>(null) {
            if (ref != null && ref.allowed && loader != null) {
                loader.load(ref).collect { value = it }
            }
        }.value
    }.let { (it as? UiMediaState.Cached)?.image }
    Box(
        Modifier
            .size(42.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(p.selection),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            )
        } else {
            val initials = target.title.trim().split(Regex("\\s+")).take(2)
                .joinToString("") { it.firstOrNull()?.uppercase().orEmpty() }.ifBlank { "?" }
            Text(initials, color = p.accentInk, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

