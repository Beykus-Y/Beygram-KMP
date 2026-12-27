package com.beykus.beygram.kmp.notifications

import com.beykus.beygram.kmp.ChatMediaRef
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Decides what a notification may reveal. Secret chats hide their title and sender entirely;
 * chats with protected content keep their title but never show message text or the sender.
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
    /** TDLib user id of the message sender, when the sender is a user. Used to resolve names per notice. */
    val senderUserId: Long? = null,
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

data class NotificationsState(
    val groups: List<NotificationPayload> = emptyList(),
    val totalUnreadChats: Int = 0,
    val initialized: Boolean = false,
    val hasPending: Boolean = false,
    val snapshot: Boolean = false,
)

data class NotificationPresentation(
    val foreground: Boolean = false,
    val openedChats: Set<Long> = emptySet(),
)

data class NotificationPreferences(
    val enabled: Boolean = true,
    val background: Boolean = true,
    val previews: Boolean = true,
    val archiveSound: Boolean = false,
)

data class NotificationOpenTarget(
    val chatId: Long,
    val topicId: Long = 0L,
    val accountId: String = "legacy",
    val owner: NotificationOwner? = null,
)

/** Cache bytes only for a currently valid grant in this specific account generation. */
internal data class NotificationAvatarKey(val authEpoch: Long, val ref: ChatMediaRef)

internal fun notificationAvatarKey(
    group: NotificationPayload,
    authorized: Boolean,
    authEpoch: Long,
): NotificationAvatarKey? {
    if (!authorized || !group.metadataReady || group.isSecret || group.hasProtectedContent) return null
    val ref = group.avatar?.takeIf {
        it.canDownload && it.chatId == group.chatId && it.kind == com.beykus.beygram.kmp.ChatMediaKind.Avatar
    } ?: return null
    return NotificationAvatarKey(authEpoch, ref)
}

internal fun notificationWithAvatar(
    group: NotificationPayload,
    authorized: Boolean,
    authEpoch: Long,
    cache: Map<NotificationAvatarKey, ByteArray>,
): NotificationPayload = group.copy(avatarBytes = notificationAvatarKey(group, authorized, authEpoch)?.let(cache::get))

/** Positive GetMe authority, not a local account label. Generation changes on every identity probe. */
data class NotificationOwner(val userId: Long,val authEpoch: Long,val generation: Long)

enum class OwnedNotificationResult { NotDispatched, Accepted, FailedOrAmbiguous }

/**
 * Isolated gateway contract for TDLib notifications, presentation state, and reply/dismiss actions.
 * Implemented by [com.beykus.beygram.kmp.TdGateway].
 */
interface NotificationsController {
    /** Temporary identity quarantine is not logout: do not discard alert history. */
    val notificationIdentityVerified: StateFlow<Boolean>? get() = null
    val notificationOwner: StateFlow<NotificationOwner?>? get() = null
    val notificationSessionRetired: StateFlow<Boolean>? get() = null
    fun notificationOwnerCurrent(owner: NotificationOwner): Boolean = false

    /** Scoped Android actions must dispatch against the exact verified native source.
     * Default implementations fail closed, never fall back to unscoped methods. */
    suspend fun dismissOwnedNotification(owner: NotificationOwner,groupId: Int,maxId: Int,current: () -> Boolean): OwnedNotificationResult =
        OwnedNotificationResult.NotDispatched
    suspend fun replyOwnedNotification(owner: NotificationOwner,chatId: Long,text: String,replyToMessageId: Long,topicId: Long,current: () -> Boolean): OwnedNotificationResult =
        OwnedNotificationResult.NotDispatched

    val notificationsState: StateFlow<NotificationsState>
        get() = MutableStateFlow(NotificationsState())
    val notificationPresentation: StateFlow<NotificationPresentation>
        get() = MutableStateFlow(NotificationPresentation())

    fun updatePresentation(presentation: NotificationPresentation) {}

    suspend fun dismissNotificationGroup(groupId: Int, maxId: Int): Result<Unit> =
        Result.failure(UnsupportedOperationException("Уведомления недоступны"))

    suspend fun replyFromNotification(
        chatId: Long,
        text: String,
        replyToMessageId: Long = 0L,
        topicId: Long = 0L,
    ): Result<Unit> = Result.failure(UnsupportedOperationException("Уведомления недоступны"))
}
