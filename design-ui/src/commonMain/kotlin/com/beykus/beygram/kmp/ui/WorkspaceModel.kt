package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.interactions.UiReaction

data class UiChat(
    val id: Long,
    val title: String,
    val lastMessage: String = "",
    val unreadCount: Int = 0,
    val avatar: UiMediaRef? = null,
    val isPinned: Boolean = false,
)
enum class UiMessageStatus { Sent, Pending, Failed }
data class UiMessage(
    val id: Long,
    val text: String,
    val outgoing: Boolean,
    val status: UiMessageStatus = UiMessageStatus.Sent,
    val media: UiChatMedia? = null,
    val timeLabel: String = "",
    val read: Boolean = false,
    val deleted: Boolean = false,
    val edited: Boolean = false,
    val originalText: String? = null,
    val reactions: List<UiReaction> = emptyList(),
)
data class UiTrack(val title: String, val artist: String, val playing: Boolean)
data class ChatWorkspaceState(
    val chats: List<UiChat>,
    val selectedChatId: Long?,
    /** Chronological order: oldest first. */
    val messages: List<UiMessage>,
    val track: UiTrack? = null,
    val sendEnabled: Boolean = true,
    val loading: Boolean = false,
    val errorText: String? = null,
    val canLoadOlder: Boolean = false,
    val loadingOlder: Boolean = false,
    val paginationError: Boolean = false,
    val canLoadMoreChats: Boolean = false,
    val loadingMoreChats: Boolean = false,
    val chatsPaginationError: Boolean = false,
)
data class ChatWorkspaceActions(
    val openChat: (Long) -> Unit,
    val closeChat: () -> Unit,
    /** Complete only when the transport accepts this send; throw to retain a retryable draft. */
    val sendMessage: suspend (Long, String) -> Unit,
    val togglePlayback: () -> Unit = {},
    val loadOlder: () -> Unit = {},
    val attachDocument: (() -> Unit)? = null,
    val loadMoreChats: () -> Unit = {},
)

/** Optional composable hooks so feature modules can plug into [ChatWorkspace] without breaking existing callers. */
data class ChatWorkspaceHooks(
    val chatListHeaderTrailing: (@Composable () -> Unit)? = null,
    val folderTabsSlot: (@Composable () -> Unit)? = null,
    val chatListOverride: (@Composable (Modifier) -> Unit)? = null,
    val onOpenProfile: ((Long) -> Unit)? = null,
    val messageBubbleDecorator: (@Composable (UiMessage, @Composable () -> Unit) -> Unit)? = null,
    val messageCustomMedia: (@Composable (UiMessage) -> Boolean)? = null,
    val messageFooterSlot: (@Composable (UiMessage) -> Unit)? = null,
    val composerTopSlot: (@Composable () -> Unit)? = null,
    val voiceRecorderSlot: (@Composable () -> Unit)? = null,
    val draftOverride: Pair<Long, String>? = null,
    val onConsumeDraftOverride: (() -> Unit)? = null,
)
internal fun canSubmit(text: String, enabled: Boolean) = enabled && text.isNotBlank() && text.length <= 4096
internal fun isTwoPane(widthDp: Float) = widthDp >= 760f
