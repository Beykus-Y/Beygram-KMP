package com.beykus.beygram.kmp.ui

data class UiChat(val id: Long, val title: String, val lastMessage: String = "", val unreadCount: Int = 0, val avatar: UiMediaRef? = null)
enum class UiMessageStatus { Sent, Pending, Failed }
data class UiMessage(val id: Long, val text: String, val outgoing: Boolean, val status: UiMessageStatus = UiMessageStatus.Sent, val media: UiChatMedia? = null,
    val timeLabel: String = "", val read: Boolean = false)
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
)
data class ChatWorkspaceActions(
    val openChat: (Long) -> Unit,
    val closeChat: () -> Unit,
    /** Complete only when the transport accepts this send; throw to retain a retryable draft. */
    val sendMessage: suspend (Long, String) -> Unit,
    val togglePlayback: () -> Unit = {},
    val loadOlder: () -> Unit = {},
    val attachDocument: (() -> Unit)? = null,
)
internal fun canSubmit(text: String, enabled: Boolean) = enabled && text.isNotBlank() && text.length <= 4096
internal fun isTwoPane(widthDp: Float) = widthDp >= 760f
