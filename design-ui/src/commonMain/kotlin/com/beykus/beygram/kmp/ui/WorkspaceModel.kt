package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.interactions.UiReaction

enum class UiChatKind { Private, Group, Channel, Saved }

data class UiChat(
    val id: Long,
    val title: String,
    val lastMessage: String = "",
    val unreadCount: Int = 0,
    val avatar: UiMediaRef? = null,
    val isPinned: Boolean = false,
    val kind: UiChatKind = UiChatKind.Private,
    val isOnline: Boolean = false,
    val lastMessageTime: String = "",
    val statusText: String = "",
    val lastMessageOutgoing: Boolean = false,
    val lastMessageRead: Boolean = false,
    /** Native folder summary marks secret chats; compact previews must not display their text. */
    val isSecret: Boolean = false,
    /** Native manual unread marker, not a synthetic unread count. */
    val isMarkedAsUnread: Boolean = false,
    /** Null until the exact native owner and inherited scope are verified. */
    val nativeMuted: Boolean? = null,
)

enum class UiMessageStatus { Sent, Pending, Failed }

/** A civil day projected from the existing authorized message timestamp, not from its display time. */
@Immutable
data class UiMessageDay(val key: String, val label: String)

/** Inert server-provided card text. No address, URI handler or media capability. */
@Immutable
data class UiTimelineLinkPreview(val site: String, val title: String, val description: String)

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
    val day: UiMessageDay? = null,
    val replyTargetId: Long? = null,
    val textStyles: List<TimelineTextSpan> = emptyList(),
    val hasConcealedText: Boolean = false,
    val linkPreview: UiTimelineLinkPreview? = null,
)

data class UiTrack(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val progress: Float = 0f,
)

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
    /** When set, the thread scrolls to this message id (voice/note bar "jump to message"). */
    val scrollToMessageId: Long? = null,
    /** Explicit navigation between distant history windows, including a return to latest. */
    val historyScrollRevision: Long = 0L,
    /** A private chat opened from contacts may not yet be in the active folder. */
    val selectedChat: UiChat? = null,
    /** True only when the loaded history has a proven native beginning, not merely a disabled paging button. */
    val historyStartKnown: Boolean = false,
    /** Opaque current Main/custom list and verified-owner scope for automatic page deduplication. */
    val chatListPagingKey: Any? = null,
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
    val searchInChat: ((Long) -> Unit)? = null,
    val callChat: ((Long) -> Unit)? = null,
    val startVoiceMessage: ((Long) -> Unit)? = null,
)

/** Optional composable hooks so feature modules can plug into [ChatWorkspace] without breaking existing callers. */
/** An owner-bound plain composer draft; transient message edit text remains separate. */
class UiTextDraftBinding(
    val chatId: Long,
    val text: String,
    val revision: Long,
    val statusText: String?,
    val isCurrent: () -> Boolean,
    val isUnchanged: () -> Boolean,
    val edit: (String) -> Unit,
    val submit: suspend (Long, String) -> Unit,
    val retry: (() -> Unit)? = null,
    val consumeAttachmentCaption: (suspend (Long, String) -> Boolean)? = null,
) {
    override fun toString() = "UiTextDraftBinding(chatId=$chatId, revision=$revision)"
}

/** Editing is a transient, separately authorized message operation, not a
 * replacement for the chat's ordinary local or synchronized draft. */
class UiMessageEditBinding(
    val chatId: Long,
    val sessionKey: Any,
    val text: String,
    val isCurrent: () -> Boolean,
    val isUnchanged: () -> Boolean,
    val edit: (String) -> Unit,
    val submit: suspend (String) -> Unit,
)

/** The same composer action sends either text or the reviewed attachment snapshot. */
class UiAttachmentComposerBinding(
    val active: Boolean,
    val canSend: Boolean,
    val submit: suspend (String, () -> Boolean, suspend () -> Unit) -> Unit,
)

fun attachmentCaptionLength(text: String): Int {
    var count = 0
    var i = 0
    while (i < text.length) {
        val ch = text[i++]
        if (ch.isHighSurrogate() && i < text.length && text[i].isLowSurrogate()) i++
        count++
    }
    return count
}

const val ATTACHMENT_CAPTION_LIMIT = 1024

data class ChatWorkspaceHooks(
    val chatListHeaderTrailing: (@Composable () -> Unit)? = null,
    val folderTabsSlot: (@Composable () -> Unit)? = null,
    val chatListOverride: (@Composable (Modifier) -> Unit)? = null,
    val onOpenProfile: ((Long) -> Unit)? = null,
    val messageBubbleDecorator: (@Composable (UiMessage, @Composable () -> Unit) -> Unit)? = null,
    val messageCustomMedia: (@Composable (UiMessage) -> Boolean)? = null,
    val messageFooterSlot: (@Composable (UiMessage) -> Unit)? = null,
    val composerTopSlot: (@Composable () -> Unit)? = null,
    /** Review is rendered only inside the selected thread composer, never above the workspace. */
    val attachmentReviewSlot: (@Composable () -> Unit)? = null,
    val attachmentComposer: UiAttachmentComposerBinding? = null,
    val voiceRecorderSlot: (@Composable () -> Unit)? = null,
    /** True while the inline voice recorder replaces the composer contents. */
    val composerVoiceActive: Boolean = false,
    val composerVoiceError: String? = null,
    val onClearComposerVoiceError: (() -> Unit)? = null,
    val draftOverride: Pair<Long, String>? = null,
    val draftManaged: Boolean = false,
    val textDraft: UiTextDraftBinding? = null,
    val onConsumeDraftOverride: (() -> Unit)? = null,
    /** Desktop-only vertical folder rail rendered in the 68dp left rail. */
    val folderRailSlot: (@Composable () -> Unit)? = null,
    val folderRailTopSlot: (@Composable () -> Unit)? = null,
    val folderRailBottomSlot: (@Composable () -> Unit)? = null,
    /** Slim 36dp player strip rendered directly under the chat header. */
    val chatTopPlayerSlot: (@Composable () -> Unit)? = null,
    /** Actual native pinned-message preview, independent of the media player strip. */
    val pinnedMessagesSlot: (@Composable () -> Unit)? = null,
    /** Desktop right inspector panel (chat profile), rendered beside the message feed. */
    val rightInspectorSlot: (@Composable () -> Unit)? = null,
    val onOpenSearch: (() -> Unit)? = null,
    /** Native archive navigation and explicit per-row actions; no local membership simulation. */
    val chatListLeadingSlot: (@Composable () -> Unit)? = null,
    val chatRowTrailingSlot: (@Composable (UiChat) -> Unit)? = null,
    val historyContextSlot: (@Composable () -> Unit)? = null,
    /** Real compact host routes; no inactive fake destinations. */
    val compactContactsAvailable: Boolean = false,
    val compactContactsSelected: Boolean = false,
    val onCompactChats: (() -> Unit)? = null,
    /** Read-only in-message reply preview; separate from the composer reply/edit strip. */
    val messageReplySlot: (@Composable (UiMessage, Boolean) -> Unit)? = null,
    val compactCallsAvailable: Boolean = false,
    val compactCallsSelected: Boolean = false,
    /** Scope for closing a wide row context menu on real owner/list changes, including Archive. */
    val chatRowMenuScope: Any? = null,
    val messageEdit: UiMessageEditBinding? = null,
    /** Dedicated compact search surface uses the full height; ordinary chat list chrome remains unchanged. */
    val fullHeightCompactListOverride: Boolean = false,
    val onOpenChatSettings: ((Long) -> Unit)? = null,
    /** A bot's metadata menu edits the ordinary composer; it can never submit it. */
    val botCommandSlot: (@Composable (Boolean, Boolean, (String) -> Unit) -> Unit)? = null,
)

/** Slots supplied by the desktop host (MusicFrame) so the rail and chat chrome stay in one window grid. */
@Immutable
data class DesktopChromeSlots(
    val railTop: (@Composable () -> Unit)? = null,
    val railBottom: (@Composable () -> Unit)? = null,
    val chatTopPlayer: (@Composable () -> Unit)? = null,
    val chatListBottomDock: (@Composable () -> Unit)? = null,
    val rightPanel: (@Composable () -> Unit)? = null,
    val rightPanelWidth: androidx.compose.ui.unit.Dp = androidx.compose.ui.unit.Dp(380f),
    /** Same host navigation actions, horizontally on the compact chat list only. */
    val compactNavigation: (@Composable () -> Unit)? = null,
    /** Header actions are separate from the bottom navigation on narrow screens. */
    val compactHeaderActions: (@Composable () -> Unit)? = null,
    val compactListNavigation: (@Composable (contactsAvailable: Boolean, contactsSelected: Boolean, callsAvailable: Boolean, callsSelected: Boolean, onChats: () -> Unit) -> Unit)? = null,
    val compactLayout: Boolean = false,
    /** A visible host overlay owns system Back instead of the covered chat. */
    val chatBackEnabled: Boolean = true,
    /** Platform presentation is independent of the number of panes that fit. */
    val desktopWorkspace: Boolean = false,
    val desktopInspectorFits: Boolean = false,
    /** A desktop destination occupies the workspace feed; the rail stays mounted. */
    val desktopMusicPane: (@Composable () -> Unit)? = null,
    val onReturnToChats: (() -> Unit)? = null,
)

val LocalDesktopChrome = staticCompositionLocalOf { DesktopChromeSlots() }

internal fun canSubmit(text: String, enabled: Boolean) = enabled && text.isNotBlank() && text.length <= 4096
internal fun isTwoPane(widthDp: Float) = widthDp >= 880f

/** Desktop keeps its navigation at every width, collapsing only the content panes. */
fun desktopTwoPane(widthDp: Float) = widthDp >= 760f
fun desktopMusicKeepsChatList(widthDp: Float) = widthDp >= 1050f
fun desktopSidePanelFits(widthDp: Float, music: Boolean = false) =
    widthDp >= (if (music) 1440f else 1120f)
