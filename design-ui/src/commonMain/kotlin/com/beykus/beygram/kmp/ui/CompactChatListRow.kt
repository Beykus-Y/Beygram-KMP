package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Only the compact chat-list host supplies this; wide folder widgets keep their existing treatment. */
internal val LocalCompactChatList = staticCompositionLocalOf { false }

/** The real row action slot is presented as labelled menu actions, not permanent row-width chrome. */
internal class ChatRowActionContext(
    val close: () -> Boolean,
    val directAccessibleAction: Boolean = false,
)
internal val LocalChatRowActionContext = staticCompositionLocalOf<ChatRowActionContext?> { null }

private class CompactMenuLifetime { var mounted = true }

/** Based on Android 0.0.9.0 ChatsScreen.ChatListItem. Preserve existing TDLib data and actions. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CompactChatListRow(
    chat: UiChat,
    active: Boolean,
    shortWindow: Boolean,
    labels: ChatLabels,
    open: (Long) -> Unit,
    trailingAction: (@Composable (UiChat) -> Unit)?,
    menuScope: Any? = null,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val normalAvatar = if (geometry.classic) 48.dp else if (geometry.tonal) 52.dp else 54.dp
    val avatarSize = if (shortWindow) minOf(normalAvatar, 44.dp) else normalAvatar
    val vertical = if (shortWindow) 6.dp else 8.dp
    val unread = chat.unreadCount > 0 || chat.isMarkedAsUnread
    val hasOutgoingStatus = !chat.isSecret && chat.lastMessageOutgoing
    val preview = when {
        // Original Android explicitly suppresses secret chat text from the list.
        chat.isSecret -> if (labels === ChatLabels.English) "Secret chat" else "Секретный чат"
        chat.lastMessage.isBlank() -> if (chat.kind == UiChatKind.Group) {
            if (labels === ChatLabels.English) "Group" else "Группа"
        } else if (labels === ChatLabels.English) "Start a conversation" else "Начните общение"
        hasOutgoingStatus -> (if (labels === ChatLabels.English) "You: " else "Вы: ") + chat.lastMessage
        else -> chat.lastMessage
    }
    val hasActions = trailingAction != null
    val menuLifetime = remember(chat.id, menuScope, hasActions) { CompactMenuLifetime() }
    DisposableEffect(menuLifetime) { onDispose { menuLifetime.mounted = false } }
    var openAction by remember(menuLifetime) { mutableStateOf<Any?>(null) }
    val openedAction = openAction

    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = avatarSize + vertical * 2f)
                .background(if (active) p.activeRow else Color.Transparent)
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = chat.title,
                    onLongClickLabel = if (hasActions) "Действия с чатом" else null,
                    onLongClick = if (hasActions) ({ if (menuLifetime.mounted) openAction = Any() }) else null,
                    onClick = { open(chat.id) },
                )
                .semantics { selected = active }
                .testTag("chatListRow-${chat.id}")
                .padding(horizontal = 20.dp, vertical = vertical),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CompactChatListAvatar(chat, avatarSize)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        chat.title,
                        modifier = Modifier.weight(1f).testTag("compactListTitle-${chat.id}"),
                        color = p.text,
                        style = workspaceChatTextStyle(),
                        fontSize = 16.sp,
                        lineHeight = 20.sp,
                        fontWeight = if (geometry.classic || geometry.tonal) FontWeight.Medium else FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chat.lastMessageTime.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            chat.lastMessageTime,
                            Modifier.widthIn(max = 72.dp).testTag("compactListTime-${chat.id}"),
                            color = if (unread) p.accent else p.muted,
                            style = workspaceChatTextStyle(),
                            fontSize = 12.sp,
                            lineHeight = 15.sp,
                            fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.height(3.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (chat.nativeMuted == true) {
                        DesktopGlyphIcon(DesktopGlyph.BellOff, p.muted,
                            Modifier.padding(end = 6.dp).size(16.dp)
                                .testTag("chatMuted-${chat.id}").semantics { contentDescription = "Без уведомлений" })
                    }
                    Text(
                        preview, Modifier.weight(1f).testTag("compactListPreview-${chat.id}"),
                        color = p.muted, fontSize = 14.sp, lineHeight = 18.sp,
                        style = workspaceChatTextStyle(),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    if (chat.isPinned || hasOutgoingStatus || unread) {
                        Row(
                            Modifier.padding(start = 8.dp).testTag("compactListIndicators-${chat.id}"),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            // Existing KMP real chat-pin state stays visible. Never confuse it with message pinning.
                            if (chat.isPinned) DesktopGlyphIcon(
                                DesktopGlyph.Pin, p.muted,
                                Modifier.size(13.dp).semantics { contentDescription = "Закреплено" },
                                strokeScale = 1.2f,
                            )
                            if (hasOutgoingStatus) DesktopGlyphIcon(
                                if (chat.lastMessageRead) DesktopGlyph.CheckDouble else DesktopGlyph.Check,
                                if (chat.lastMessageRead) p.accent else p.muted,
                                Modifier.size(15.dp).clearAndSetSemantics {
                                    contentDescription = if (chat.lastMessageRead) "Прочитано" else "Отправлено"
                                },
                                strokeScale = 1.1f,
                            )
                            if (chat.unreadCount > 0) {
                                val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                                val badge = 22.dp * scale
                                Box(
                                    Modifier.heightIn(min = badge).widthIn(min = badge)
                                        .clip(RoundedCornerShape(11.dp * scale))
                                        .background(if (chat.nativeMuted == true) p.muted else p.accent).testTag("compactListUnread-${chat.id}")
                                        .clearAndSetSemantics { contentDescription = labels.unread(chat.unreadCount) }
                                        .padding(horizontal = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (chat.unreadCount > 99) "99+" else chat.unreadCount.toString(),
                                        color = if (chat.nativeMuted == true) p.panel else p.onAccent, fontSize = 12.sp, lineHeight = 15.sp,
                                        style = workspaceChatTextStyle(),
                                        fontWeight = FontWeight.Bold, maxLines = 1,
                                    )
                                }
                            } else if (chat.isMarkedAsUnread) {
                                Box(Modifier.size(10.dp).clip(CircleShape).background(if (chat.nativeMuted == true) p.muted else p.accent)
                                    .testTag("compactListMarkedUnread-${chat.id}")
                                    .clearAndSetSemantics { contentDescription = labels.markedUnread })
                            }
                        }
                    }
                }
            }
        }
        // Exactly the supplied action and its current enabled/owner gate. No fake
        // swipe action, implicit move, or hidden action under a 48dp trailing icon.
        if (trailingAction != null) DropdownMenu(
            expanded = openedAction != null,
            onDismissRequest = { if (openAction === openedAction) openAction = null },
            modifier = Modifier.testTag("compactListActions-${chat.id}"),
        ) {
            CompositionLocalProvider(LocalChatRowActionContext provides ChatRowActionContext(
                close = {
                    val current = menuLifetime.mounted && openedAction != null && openAction === openedAction
                    if (current) openAction = null
                    current
                },
                directAccessibleAction = true,
            )) {
                trailingAction(chat)
            }
        }
    }
}
