package com.beykus.beygram.kmp.notifications

import com.beykus.beygram.kmp.ChatMediaRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Platforms consume the controller's redacted projection. Unknown metadata, secret or protected
 * content, and notices opted out of previews cannot reveal their title, sender, or message body.
 */
object NotificationPreviewPolicy {
    fun hideTitle(isSecret: Boolean, metadataReady: Boolean): Boolean = isSecret || !metadataReady

    fun hideText(
        previews: Boolean,
        previewAllowed: Boolean,
        isSecret: Boolean,
        metadataReady: Boolean,
        hasProtectedContent: Boolean,
    ): Boolean = !previews || !previewAllowed || hideTitle(isSecret, metadataReady) || hasProtectedContent

    fun hideSender(
        isSecret: Boolean,
        metadataReady: Boolean,
        hasProtectedContent: Boolean,
    ): Boolean = hideTitle(isSecret, metadataReady) || hasProtectedContent
}

data class NotificationNoticeItem(
    val id: Int,
    val dateSeconds: Long,
    val sender: String,
    val text: String,
    val previewAllowed: Boolean,
    val messageId: Long = 0L,
    val topicId: Long = 0L,
    internal val senderUserId: Long? = null,
)

data class NotificationPayload(
    val groupId: Int,
    val chatId: Long,
    val title: String = "Telegram",
    val isGroup: Boolean = false,
    val isSecret: Boolean = false,
    val totalCount: Int,
    val notices: List<NotificationNoticeItem>,
    val alertId: Int = 0,
    val metadataReady: Boolean = false,
    val archived: Boolean = false,
    val replyable: Boolean = false,
    val hasProtectedContent: Boolean = false,
    val isMuted: Boolean = false,
    val avatar: ChatMediaRef? = null,
    val avatarBytes: ByteArray? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NotificationPayload) return false
        return groupId == other.groupId &&
            chatId == other.chatId &&
            title == other.title &&
            isGroup == other.isGroup &&
            isSecret == other.isSecret &&
            totalCount == other.totalCount &&
            notices == other.notices &&
            alertId == other.alertId &&
            metadataReady == other.metadataReady &&
            archived == other.archived &&
            replyable == other.replyable &&
            hasProtectedContent == other.hasProtectedContent &&
            isMuted == other.isMuted &&
            avatar == other.avatar &&
            (avatarBytes contentEquals other.avatarBytes)
    }

    override fun hashCode(): Int {
        var result = groupId
        result = 31 * result + chatId.hashCode()
        result = 31 * result + title.hashCode()
        result = 31 * result + isGroup.hashCode()
        result = 31 * result + isSecret.hashCode()
        result = 31 * result + totalCount
        result = 31 * result + notices.hashCode()
        result = 31 * result + alertId
        result = 31 * result + metadataReady.hashCode()
        result = 31 * result + archived.hashCode()
        result = 31 * result + replyable.hashCode()
        result = 31 * result + hasProtectedContent.hashCode()
        result = 31 * result + isMuted.hashCode()
        result = 31 * result + (avatar?.hashCode() ?: 0)
        result = 31 * result + (avatarBytes?.contentHashCode() ?: 0)
        return result
    }
}

/** Verified GetMe identity, valid only for this controller's currently active auth generation. */
data class NotificationSession(val generation: Long, val userId: Long)

data class NotificationsState(
    val groups: List<NotificationPayload> = emptyList(),
    val totalUnreadChats: Int = 0,
    val initialized: Boolean = false,
    val hasPending: Boolean = false,
    val snapshot: Boolean = false,
    val session: NotificationSession? = null,
)

data class NotificationPresentation(
    val foreground: Boolean = false,
    val openedChats: Set<Long> = emptySet(),
)

data class NotificationPreferences(
    val enabled: Boolean = false,
    val background: Boolean = false,
    val previews: Boolean = false,
    val archiveSound: Boolean = false,
)

data class NotificationOpenTarget(
    val chatId: Long,
    val topicId: Long = 0L,
    val accountId: String = "legacy",
)

/**
 * Isolated gateway contract for TDLib notifications, presentation state, and reply/dismiss actions.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface NotificationsController {
    val notificationsState: StateFlow<NotificationsState>
        get() = MutableStateFlow(NotificationsState())
    val notificationPresentation: StateFlow<NotificationPresentation>
        get() = MutableStateFlow(NotificationPresentation())

    fun updatePresentation(presentation: NotificationPresentation) {}

    suspend fun dismissNotificationGroup(groupId: Int, maxId: Int): Result<Unit> =
        Result.failure(UnsupportedOperationException("Notifications unavailable"))

    suspend fun replyFromNotification(
        chatId: Long,
        text: String,
        replyToMessageId: Long = 0L,
        topicId: Long = 0L,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Notifications unavailable"))
}

/** A route must be explicitly published for the active session; never infer authority from an ID. */
internal fun NotificationsState.openTarget(
    session: NotificationSession,
    groupId: Int,
    maxNotificationId: Int,
    chatId: Long,
    topicId: Long,
): NotificationOpenTarget? {
    if (this.session != session || !initialized || groupId <= 0 || maxNotificationId <= 0 ||
        chatId == 0L || chatId !in -9_007_199_254_740_991L..9_007_199_254_740_991L ||
        topicId !in 0..Int.MAX_VALUE.toLong()) return null
    val group = groups.singleOrNull { it.groupId == groupId && it.chatId == chatId }
        ?.takeIf { it.metadataReady && !it.isSecret && !it.hasProtectedContent } ?: return null
    val notice = group.notices.maxByOrNull(NotificationNoticeItem::id) ?: return null
    if (notice.id != maxNotificationId || notice.topicId != topicId || !notice.previewAllowed) return null
    return NotificationOpenTarget(chatId, topicId)
}
