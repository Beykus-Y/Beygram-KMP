package com.beykus.beygram.kmp.ui.interactions

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.workspacePalette
import kotlinx.coroutines.flow.collect

enum class UiMessageAction { Reply, Copy, Edit, Forward, Delete }

enum class UiReactionKind { Ordinary, Custom, Paid }
enum class UiDeleteScope { LocalOnly, Everyone }

/** A navigation/auth generation with the message identity. Never persist an old action between sessions. */
data class UiMessageActionScope(val sessionEpoch: Long, val chatId: Long, val messageId: Long)

data class UiForwardConfirmation(val source: UiMessageActionScope, val destinationId: Long)
data class UiDeleteConfirmation(val source: UiMessageActionScope, val deleteScope: UiDeleteScope)

/** One reaction chip under a message bubble. */
data class UiReaction(
    val emoji: String,
    val count: Int,
    val chosen: Boolean = false,
    val customEmojiId: Long = 0L,
    val kind: UiReactionKind = UiReactionKind.Ordinary,
)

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
    scope: UiMessageActionScope,
    onAction: (UiMessageAction) -> Unit,
    onReaction: (String) -> Unit,
    modifier: Modifier = Modifier,
    quickReactions: List<String> = emptyList(),
    canReply: Boolean = false,
    canCopy: Boolean = false,
    canEdit: Boolean = false,
    canForward: Boolean = false,
    canDelete: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    var open by remember(scope) { mutableStateOf(false) }
    val menuEnabled = enabled && (quickReactions.isNotEmpty() || canReply || canCopy || canEdit || canForward || canDelete)
    LaunchedEffect(menuEnabled) { if (!menuEnabled) open = false }
    val primaryClick = when {
        onClick != null && menuEnabled -> Modifier.combinedClickable(
            onClick = onClick,
            onLongClickLabel = "Message actions",
            onLongClick = { open = true },
        )
        onClick != null -> Modifier.clickable(onClick = onClick)
        menuEnabled -> Modifier.pointerInput(scope) {
            // Observe without claiming primary clicks: nested media controls own their taps.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = true)
                val held = awaitLongPressOrCancellation(down.id)
                if (held != null) {
                    held.consume()
                    open = true
                }
            }
        }
        else -> Modifier
    }
    val menuInput = if (!menuEnabled) Modifier else Modifier
        .onPreviewKeyEvent { event ->
            val activate = event.type == KeyEventType.KeyDown && event.isShiftPressed && event.key == Key.F10
            if (activate) open = true
            activate
        }
        .then(if (onClick == null) Modifier.focusable() else Modifier)
        .semantics {
            customActions = listOf(CustomAccessibilityAction("Message actions") { open = true; true })
        }
        .pointerInput(scope) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed &&
                        event.changes.any { !it.isConsumed }) {
                        event.changes.forEach { it.consume() }
                        open = true
                    }
                }
            }
        }
    Box(modifier.then(menuInput).then(primaryClick)) {
        content()
        MessageContextMenu(
            expanded = open && menuEnabled,
            onDismissRequest = { open = false },
            quickReactions = quickReactions,
            canReply = canReply,
            canCopy = canCopy,
            canEdit = canEdit,
            canForward = canForward,
            canDelete = canDelete,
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
    quickReactions: List<String> = emptyList(),
    canReply: Boolean = false,
    canCopy: Boolean = false,
    canEdit: Boolean = false,
    canForward: Boolean = false,
    canDelete: Boolean = false,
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
        if (canReply) MenuAction("Reply", onAction, UiMessageAction.Reply)
        if (canCopy) MenuAction("Copy", onAction, UiMessageAction.Copy)
        if (canEdit) MenuAction("Edit", onAction, UiMessageAction.Edit)
        if (canForward) MenuAction("Forward", onAction, UiMessageAction.Forward)
        if (canDelete) MenuAction("Delete", onAction, UiMessageAction.Delete)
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

/** Compact row of reaction chips shown under a message bubble. */
@Composable
fun MessageReactionBar(
    reactions: List<UiReaction>,
    onReactionClick: (UiReaction) -> Unit,
    modifier: Modifier = Modifier,
    canToggleOrdinary: Boolean = false,
) {
    if (reactions.isEmpty()) return
    val p = workspacePalette.current
    Row(
        modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        reactions.forEach { reaction ->
            val actionable = canToggleOrdinary && reaction.kind == UiReactionKind.Ordinary &&
                reaction.customEmojiId == 0L && reaction.emoji.isNotBlank()
            val background = if (reaction.chosen) p.selection else p.soft
            val tint = if (reaction.chosen) p.accentInk else p.text
            Row(
                Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(background)
                    .then(if (actionable) Modifier.clickable(role = Role.Button) { onReactionClick(reaction) } else Modifier)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val label = when (reaction.kind) {
                    UiReactionKind.Paid -> "⭐"
                    UiReactionKind.Custom -> "☺"
                    UiReactionKind.Ordinary -> reaction.emoji
                }
                Text(label, color = tint, style = MaterialTheme.typography.labelLarge)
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
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .clip(RoundedCornerShape(14.dp))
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
                if (preview.isEdit) "Editing" else preview.title.ifBlank { "Reply" },
                color = p.accentInk,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                preview.text,
                color = p.muted,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onCancel) { Text("Cancel", color = p.accent) }
    }
}

/** Choosing a row is local state only; the user must separately confirm that destination. */
@Composable
fun ForwardChatDialog(
    scope: UiMessageActionScope,
    targets: List<UiForwardTarget>,
    onForward: (UiForwardConfirmation) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String = "Forward to",
) {
    val p = workspacePalette.current
    var query by remember(scope) { mutableStateOf("") }
    var selected by remember(scope) { mutableStateOf<UiForwardTarget?>(null) }
    val valid = remember(targets) {
        targets.groupBy(UiForwardTarget::chatId).values.mapNotNull { rows -> rows.singleOrNull()?.takeIf { it.chatId != 0L } }
    }
    val confirmedTarget = valid.singleOrNull {
        it.chatId == selected?.chatId && it.title == selected?.title
    }
    LaunchedEffect(valid) { if (confirmedTarget == null) selected = null }
    val filtered = remember(valid, query) {
        val needle = query.trim()
        if (needle.isEmpty()) valid else valid.filter {
            it.title.contains(needle, ignoreCase = true) || it.subtitle.contains(needle, ignoreCase = true)
        }
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth(0.92f)
                .heightIn(max = 520.dp)
                .padding(vertical = 24.dp),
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
                    label = { Text("Search chats") },
                    shape = RoundedCornerShape(14.dp),
                )
                Spacer(Modifier.height(8.dp))
                if (filtered.isEmpty()) {
                    Text("No chats", modifier = Modifier.padding(12.dp), color = p.muted)
                } else {
                    LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(filtered, key = { it.chatId }) { target ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(14.dp))
                                    .selectable(
                                        selected = target.chatId == confirmedTarget?.chatId,
                                        role = Role.RadioButton,
                                        onClick = { selected = target },
                                    )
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
                confirmedTarget?.let { target ->
                    Text("To: ${target.title}", color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Cancel", color = p.accent) }
                    TextButton(enabled = confirmedTarget != null, onClick = {
                        confirmedTarget?.let { target ->
                            selected = null
                            onForward(UiForwardConfirmation(scope, target.chatId))
                        }
                    }) { Text("Forward") }
                }
            }
        }
    }
}

/** Never preselect the stronger scope. Dismissing or choosing a radio row has no side effect. */
@Composable
fun DeleteMessageDialog(
    scope: UiMessageActionScope,
    allowed: Set<UiDeleteScope>,
    onConfirm: (UiDeleteConfirmation) -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember(scope) { mutableStateOf<UiDeleteScope?>(null) }
    val confirmedScope = selected?.takeIf { it in allowed }
    LaunchedEffect(allowed) { if (confirmedScope == null) selected = null }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete message?") },
        text = {
            Column {
                UiDeleteScope.entries.filter { it in allowed }.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth()
                            .selectable(
                                selected = option == confirmedScope,
                                role = Role.RadioButton,
                                onClick = { selected = option },
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = option == confirmedScope, onClick = null)
                        Spacer(Modifier.width(10.dp))
                        Text(if (option == UiDeleteScope.LocalOnly) "Only for me" else "For everyone")
                    }
                }
                if (allowed.isEmpty()) Text("This message cannot be deleted.")
            }
        },
        confirmButton = {
            TextButton(enabled = confirmedScope != null, onClick = {
                confirmedScope?.let { choice ->
                    selected = null
                    onConfirm(UiDeleteConfirmation(scope, choice))
                }
            }) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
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

