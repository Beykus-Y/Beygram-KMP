package com.beykus.beygram.kmp.notifications

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.avatarRef
import com.beykus.beygram.kmp.chatBody
import io.xbot.tdlib.api.AuthorizationStateReady
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.ChatListArchive
import io.xbot.tdlib.api.ChatListMain
import io.xbot.tdlib.api.ChatNotificationSettings
import io.xbot.tdlib.api.ChatTypeBasicGroup
import io.xbot.tdlib.api.ChatTypePrivate
import io.xbot.tdlib.api.ChatTypeSecret
import io.xbot.tdlib.api.ChatTypeSupergroup
import io.xbot.tdlib.api.FormattedText
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.GetScopeNotificationSettings
import io.xbot.tdlib.api.GetUser
import io.xbot.tdlib.api.InputMessageReplyToMessage
import io.xbot.tdlib.api.InputMessageText
import io.xbot.tdlib.api.Message
import io.xbot.tdlib.api.MessageAnimation
import io.xbot.tdlib.api.MessageAudio
import io.xbot.tdlib.api.MessageDocument
import io.xbot.tdlib.api.MessagePhoto
import io.xbot.tdlib.api.MessageSender
import io.xbot.tdlib.api.MessageSenderChat
import io.xbot.tdlib.api.MessageSenderUser
import io.xbot.tdlib.api.MessageSticker
import io.xbot.tdlib.api.MessageText
import io.xbot.tdlib.api.MessageTopicForum
import io.xbot.tdlib.api.MessageVideo
import io.xbot.tdlib.api.MessageVideoNote
import io.xbot.tdlib.api.MessageVoiceNote
import io.xbot.tdlib.api.Notification
import io.xbot.tdlib.api.NotificationGroupTypeCalls
import io.xbot.tdlib.api.NotificationGroupTypeSecretChat
import io.xbot.tdlib.api.NotificationSettingsScope
import io.xbot.tdlib.api.NotificationSettingsScopeChannelChats
import io.xbot.tdlib.api.NotificationSettingsScopeGroupChats
import io.xbot.tdlib.api.NotificationSettingsScopePrivateChats
import io.xbot.tdlib.api.NotificationTypeNewMessage
import io.xbot.tdlib.api.NotificationTypeNewSecretChat
import io.xbot.tdlib.api.OptionValueInteger
import io.xbot.tdlib.api.RemoveNotificationGroup
import io.xbot.tdlib.api.ScopeNotificationSettings
import io.xbot.tdlib.api.SendMessage
import io.xbot.tdlib.api.SetOption
import io.xbot.tdlib.api.Update
import io.xbot.tdlib.api.UpdateActiveNotifications
import io.xbot.tdlib.api.UpdateAuthorizationState
import io.xbot.tdlib.api.UpdateChatHasProtectedContent
import io.xbot.tdlib.api.UpdateChatNotificationSettings
import io.xbot.tdlib.api.UpdateChatPermissions
import io.xbot.tdlib.api.UpdateChatPosition
import io.xbot.tdlib.api.UpdateChatTitle
import io.xbot.tdlib.api.UpdateHavePendingNotifications
import io.xbot.tdlib.api.UpdateNotification
import io.xbot.tdlib.api.UpdateNotificationGroup
import io.xbot.tdlib.api.UpdateScopeNotificationSettings
import io.xbot.tdlib.api.UpdateUnreadChatCount
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal enum class ScopeKey { Private, Group, Channel }

/**
 * Consumes TDLib's authoritative notification updates (`UpdateActiveNotifications`,
 * `UpdateNotificationGroup`, `UpdateNotification`) and tracks per-chat / per-scope mute settings
 * and unread counts.
 */
internal class TdNotificationsController(
    private val td: TdClient,
    private val scope: CoroutineScope,
    private val onChatLoaded: (Chat) -> Unit,
    private val issueAvatar: (Chat) -> ChatMediaRef?,
    private val loadChat: suspend (TdClient, Long) -> Chat,
) : NotificationsController {
    constructor(td: TdClient, scope: CoroutineScope, onChatLoaded: (Chat) -> Unit, issueAvatar: (Chat) -> ChatMediaRef?) :
        this(td, scope, onChatLoaded, issueAvatar, { client, id -> client.send(GetChat(chatId = id)) })

    private val _notificationsState = MutableStateFlow(NotificationsState())
    override val notificationsState: StateFlow<NotificationsState> = _notificationsState.asStateFlow()

    private val _notificationPresentation = MutableStateFlow(NotificationPresentation())
    override val notificationPresentation: StateFlow<NotificationPresentation> = _notificationPresentation.asStateFlow()

    private val lock = Mutex()
    private val groups = mutableMapOf<Int, NotificationPayload>()
    private val chats = mutableMapOf<Long, Chat>()
    private val chatMutes = mutableMapOf<Long, ChatNotificationSettings>()
    private val scopeMutes = mutableMapOf<ScopeKey, ScopeNotificationSettings>()
    private val senderNames = mutableMapOf<Long, String>()
    private val resolvingChats = mutableSetOf<Long>()
    private val resolvingSenders = mutableSetOf<Long>()
    private val resolutionJobs = mutableSetOf<Job>()
    private var configuredOptions = false

    override fun updatePresentation(presentation: NotificationPresentation) {
        _notificationPresentation.value = presentation
    }

    override suspend fun dismissNotificationGroup(groupId: Int, maxId: Int): Result<Unit> = runCatching {
        td.send(RemoveNotificationGroup(notificationGroupId = groupId, maxNotificationId = maxId))
        acknowledgeNativeDismiss(groupId,maxId)
    }

    /** Local-only acknowledgement of an already accepted exact-source request. */
    internal suspend fun acknowledgeNativeDismiss(groupId: Int,maxId: Int) {
        lock.withLock {
            val current = groups[groupId]
            if (current != null) {
                val remaining = current.notices.filter { it.id > maxId }
                if (remaining.isEmpty()) groups.remove(groupId)
                else groups[groupId] = current.copy(notices = remaining)
                publishLocked()
            }
        }
    }

    override suspend fun replyFromNotification(
        chatId: Long,
        text: String,
        replyToMessageId: Long,
        topicId: Long,
    ): Result<Unit> = runCatching {
        require(chatId != 0L && text.isNotBlank() && text.length <= 4096)
        val replyTo = replyToMessageId.takeIf { it > 0L }?.let { InputMessageReplyToMessage(messageId = it) }
        val topic = topicId.takeIf { it > 0L }?.let { MessageTopicForum(forumTopicId = it.toInt()) }
        td.send(
            SendMessage(
                chatId = chatId,
                topicId = topic,
                replyTo = replyTo,
                inputMessageContent = InputMessageText(text = FormattedText(text = text)),
            )
        )
        Unit
    }

    suspend fun handleUpdate(update: Update) {
        when (update) {
            is UpdateAuthorizationState -> {
                if (update.authorizationState is AuthorizationStateReady) {
                    if (!configuredOptions) {
                        configuredOptions = true
                        scope.launch { configureNotificationOptions() }
                    }
                } else {
                    configuredOptions = false
                    reset()
                }
            }
            is UpdateUnreadChatCount -> if (update.chatList is ChatListMain) {
                _notificationsState.update { it.copy(totalUnreadChats = update.unreadCount.coerceAtLeast(0)) }
            }
            is UpdateHavePendingNotifications -> {
                _notificationsState.update {
                    it.copy(hasPending = update.haveDelayedNotifications || update.haveUnreceivedNotifications)
                }
            }
            is UpdateScopeNotificationSettings -> {
                val key = scopeKeyOf(update.scope)
                lock.withLock {
                    scopeMutes[key] = update.notificationSettings
                    refreshAllGroupMetadataLocked()
                    publishLocked()
                }
            }
            is UpdateChatNotificationSettings -> lock.withLock {
                chatMutes[update.chatId] = update.notificationSettings
                refreshChatGroupMetadataLocked(update.chatId)
                publishLocked()
            }
            is UpdateChatTitle -> lock.withLock {
                chats[update.chatId]?.let { existing ->
                    chats[update.chatId] = existing.copy(title = update.title)
                    refreshChatGroupMetadataLocked(update.chatId)
                    publishLocked()
                }
            }
            is io.xbot.tdlib.api.UpdateChatPhoto -> lock.withLock {
                chats[update.chatId]?.let { existing ->
                    chats[update.chatId] = existing.copy(photo = update.photo)
                    refreshChatGroupMetadataLocked(update.chatId)
                    publishLocked()
                }
            }
            is UpdateChatPermissions -> lock.withLock {
                chats[update.chatId]?.let { existing ->
                    chats[update.chatId] = existing.copy(permissions = update.permissions)
                    refreshChatGroupMetadataLocked(update.chatId)
                    publishLocked()
                }
            }
            is UpdateChatHasProtectedContent -> lock.withLock {
                chats[update.chatId]?.let { existing ->
                    chats[update.chatId] = existing.copy(hasProtectedContent = update.hasProtectedContent)
                    refreshChatGroupMetadataLocked(update.chatId)
                    publishLocked()
                }
            }
            is UpdateChatPosition -> lock.withLock {
                if (update.position.list is ChatListArchive) {
                    chats[update.chatId]?.let { existing ->
                        val updatedPositions = existing.positions.filterNot { it.list is ChatListArchive } + update.position
                        chats[update.chatId] = existing.copy(positions = updatedPositions)
                        refreshChatGroupMetadataLocked(update.chatId)
                        publishLocked()
                    }
                }
            }
            is UpdateActiveNotifications -> onActiveNotifications(update)
            is UpdateNotificationGroup -> onNotificationGroup(update)
            is UpdateNotification -> onSingleNotification(update)
            else -> Unit
        }
    }

    private suspend fun configureNotificationOptions() {
        runCatching { td.send(SetOption(name = "notification_group_size_max", value = OptionValueInteger(value = 10L))) }
        runCatching { td.send(SetOption(name = "notification_group_count_max", value = OptionValueInteger(value = 25L))) }
        loadScopeSettings(NotificationSettingsScopePrivateChats, ScopeKey.Private)
        loadScopeSettings(NotificationSettingsScopeGroupChats, ScopeKey.Group)
        loadScopeSettings(NotificationSettingsScopeChannelChats, ScopeKey.Channel)
    }

    private suspend fun loadScopeSettings(scope: NotificationSettingsScope, key: ScopeKey) {
        try {
            val settings = td.send(GetScopeNotificationSettings(scope = scope))
            lock.withLock {
                scopeMutes[key] = settings
                refreshAllGroupMetadataLocked()
                publishLocked()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    private suspend fun onActiveNotifications(update: UpdateActiveNotifications) {
        val missingChats: List<Long>
        val missingSenders: List<Long>
        lock.withLock {
            val previous = groups.toMap()
            groups.clear()
            update.groups
                .filterNot { it.type is NotificationGroupTypeCalls }
                .forEach { group ->
                    val notices = group.notifications.mapNotNull { toNoticeItem(it) }
                    val prevAlert = previous[group.id]
                        ?.takeIf { it.chatId == group.chatId }
                        ?.alertId
                        ?.takeIf { id -> notices.any { it.id == id } } ?: 0
                    if (notices.isNotEmpty()) {
                        groups[group.id] = enrichWithMetadataLocked(
                            NotificationPayload(
                                groupId = group.id,
                                chatId = group.chatId,
                                totalCount = group.totalCount,
                                notices = notices,
                                alertId = prevAlert,
                                isSecret = group.type is NotificationGroupTypeSecretChat,
                            )
                        )
                    }
                }
            _notificationsState.update { it.copy(initialized = true, snapshot = true) }
            publishLocked()
            missingChats = groups.values.map { it.chatId }.distinct().filter { it !in chats && resolvingChats.add(it) }
            missingSenders = collectMissingSendersLocked(update.groups.flatMap { it.notifications })
        }
        resolveChatsAsync(missingChats)
        resolveSendersAsync(missingSenders)
    }

    private suspend fun onNotificationGroup(update: UpdateNotificationGroup) {
        val missingChats: List<Long>
        val missingSenders: List<Long>
        lock.withLock {
            _notificationsState.update { it.copy(initialized = true) }
            if (update.type is NotificationGroupTypeCalls) {
                groups.remove(update.notificationGroupId)
                publishLocked()
                return
            }
            val old = groups[update.notificationGroupId]?.takeIf { it.chatId == update.chatId }
            val removed = update.removedNotificationIds.toSet()
            val added = update.addedNotifications
            val merged = (old?.notices.orEmpty().filterNot { it.id in removed } + added.mapNotNull { toNoticeItem(it) })
                .associateBy { it.id }.values.sortedBy { it.id }.takeLast(10)
            val oldMaxId = old?.notices?.maxOfOrNull { it.id } ?: 0
            val newAlert = if (update.notificationSoundId != 0L) {
                added.filter { n -> !n.isSilent && merged.any { it.id == n.id } && n.id > oldMaxId }
                    .maxOfOrNull { it.id } ?: 0
            } else 0
            val pendingAlert = old?.alertId?.takeIf { id -> merged.any { it.id == id } } ?: 0
            val alert = maxOf(pendingAlert, newAlert)
            if (update.totalCount == 0 || merged.isEmpty()) {
                groups.remove(update.notificationGroupId)
            } else {
                groups[update.notificationGroupId] = enrichWithMetadataLocked(
                    NotificationPayload(
                        groupId = update.notificationGroupId,
                        chatId = update.chatId,
                        totalCount = update.totalCount,
                        notices = merged,
                        alertId = alert,
                        isSecret = update.type is NotificationGroupTypeSecretChat,
                    )
                )
            }
            publishLocked()
            missingChats = groups.values.map { it.chatId }.distinct().filter { it !in chats && resolvingChats.add(it) }
            missingSenders = collectMissingSendersLocked(added)
        }
        resolveChatsAsync(missingChats)
        resolveSendersAsync(missingSenders)
    }

    private suspend fun onSingleNotification(update: UpdateNotification) {
        val missingSenders: List<Long>
        lock.withLock {
            val group = groups[update.notificationGroupId] ?: return
            val changed = toNoticeItem(update.notification)
            val updatedNotices = group.notices.mapNotNull { if (it.id == update.notification.id) changed else it }
            if (updatedNotices.isEmpty()) groups.remove(update.notificationGroupId)
            else groups[group.groupId] = group.copy(notices = updatedNotices)
            publishLocked()
            missingSenders = collectMissingSendersLocked(listOf(update.notification))
        }
        resolveSendersAsync(missingSenders)
    }

    private fun collectMissingSendersLocked(notifications: List<Notification>): List<Long> =
        notifications.mapNotNull { n ->
            val msg = (n.type as? NotificationTypeNewMessage)?.message ?: return@mapNotNull null
            (msg.senderId as? MessageSenderUser)?.userId
        }.distinct().filter { it !in senderNames && resolvingSenders.add(it) }

    private suspend fun resolveChatsAsync(chatIds: List<Long>) {
        chatIds.forEach { id ->
            launchResolution {
                try {
                    val chat = loadChat(td, id)
                    currentCoroutineContext().ensureActive()
                    onChatLoaded(chat)
                    lock.withLock {
                        chats[chat.id] = chat
                        chatMutes[chat.id] = chat.notificationSettings
                        refreshChatGroupMetadataLocked(chat.id)
                        publishLocked()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    lock.withLock { resolvingChats.remove(id) }
                }
            }
        }
    }

    private suspend fun resolveSendersAsync(userIds: List<Long>) {
        userIds.forEach { uid ->
            launchResolution {
                try {
                    val user = td.send(GetUser(userId = uid))
                    currentCoroutineContext().ensureActive()
                    val name = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
                    if (name.isNotBlank()) {
                        lock.withLock {
                            senderNames[uid] = name
                            for (key in groups.keys.toList()) {
                                val group = groups[key] ?: continue
                                if (group.isSecret || chats[group.chatId]?.type is ChatTypeSecret) continue
                                val updatedNotices = group.notices.map { n ->
                                    if (n.senderUserId == uid && n.sender.isBlank()) n.copy(sender = name) else n
                                }
                                if (updatedNotices != group.notices) {
                                    groups[key] = group.copy(notices = updatedNotices)
                                }
                            }
                            publishLocked()
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    lock.withLock { resolvingSenders.remove(uid) }
                }
            }
        }
    }

    private suspend fun launchResolution(block: suspend () -> Unit) {
        lateinit var job: Job
        lock.withLock {
            job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } finally {
                    lock.withLock { resolutionJobs.remove(job) }
                }
            }
            resolutionJobs += job
        }
        job.start()
    }

    private fun refreshAllGroupMetadataLocked() {
        for (key in groups.keys.toList()) {
            val group = groups[key] ?: continue
            groups[key] = enrichWithMetadataLocked(group)
        }
    }

    private fun refreshChatGroupMetadataLocked(chatId: Long) {
        for (key in groups.keys.toList()) {
            val group = groups[key] ?: continue
            if (group.chatId == chatId) groups[key] = enrichWithMetadataLocked(group)
        }
    }

    private fun enrichWithMetadataLocked(group: NotificationPayload): NotificationPayload {
        val chat = chats[group.chatId] ?: return group
        val isArchived = chat.positions.any { it.list is ChatListArchive && it.order > 0L }
        val isGroup = chat.type is ChatTypeBasicGroup || chat.type is ChatTypeSupergroup
        val isSecret = group.isSecret || chat.type is ChatTypeSecret
        val isChannel = (chat.type as? ChatTypeSupergroup)?.isChannel == true
        val replyable = !isSecret && !isChannel && chat.permissions.canSendBasicMessages
        val muted = isChatMutedLocked(chat)
        return group.copy(
            title = chat.title,
            metadataReady = true,
            isGroup = isGroup,
            isSecret = isSecret,
            archived = isArchived,
            replyable = replyable,
            hasProtectedContent = chat.hasProtectedContent,
            isMuted = muted,
            avatar = issueAvatar(chat),
        )
    }

    private fun isChatMutedLocked(chat: Chat): Boolean {
        val settings = chatMutes[chat.id] ?: chat.notificationSettings
        return effectiveMute(settings, scopeMutes[scopeKeyOf(chat)]?.muteFor) ?: false
    }

    private fun toNoticeItem(notification: Notification): NotificationNoticeItem? = when (val type = notification.type) {
        is NotificationTypeNewMessage -> {
            val msg = type.message
            val previewAllowed = type.showPreview && msg.canBeSaved && msg.selfDestructType == null &&
                msg.ephemeralContent == null && msg.restrictionInfo == null
            val topicId = (msg.topicId as? MessageTopicForum)?.forumTopicId?.toLong() ?: 0L
            NotificationNoticeItem(
                id = notification.id,
                dateSeconds = notification.date.toLong(),
                sender = resolveSenderNameLocked(msg.senderId),
                text = if (previewAllowed) formatNotificationPreview(msg) else "Новое сообщение",
                previewAllowed = previewAllowed,
                messageId = msg.id,
                topicId = topicId,
                senderUserId = (msg.senderId as? MessageSenderUser)?.userId,
            )
        }
        is NotificationTypeNewSecretChat -> NotificationNoticeItem(
            id = notification.id,
            dateSeconds = notification.date.toLong(),
            sender = "",
            text = "Новый секретный чат",
            previewAllowed = false,
        )
        else -> null
    }

    private fun resolveSenderNameLocked(sender: MessageSender): String = when (sender) {
        is MessageSenderUser -> senderNames[sender.userId].orEmpty()
        is MessageSenderChat -> chats[sender.chatId]?.title.orEmpty()
    }

    private fun publishLocked() {
        _notificationsState.update { it.copy(groups = groups.values.sortedBy { g -> g.groupId }) }
    }

    internal suspend fun resetForIdentityChange() {
        reset()
        _notificationPresentation.value = NotificationPresentation()
    }

    private suspend fun reset() {
        val pendingJobs = lock.withLock {
            groups.clear()
            chats.clear()
            chatMutes.clear()
            scopeMutes.clear()
            senderNames.clear()
            resolvingChats.clear()
            resolvingSenders.clear()
            val jobs = resolutionJobs.toList()
            resolutionJobs.clear()
            jobs
        }
        pendingJobs.forEach { it.cancel() }
        _notificationsState.value = NotificationsState()
    }
}

internal fun scopeKeyOf(scope: NotificationSettingsScope): ScopeKey = when (scope) {
    NotificationSettingsScopePrivateChats -> ScopeKey.Private
    NotificationSettingsScopeGroupChats -> ScopeKey.Group
    NotificationSettingsScopeChannelChats -> ScopeKey.Channel
}

internal fun scopeKeyOf(chat: Chat): ScopeKey = when (val t = chat.type) {
    is ChatTypePrivate, is ChatTypeSecret -> ScopeKey.Private
    is ChatTypeBasicGroup -> ScopeKey.Group
    is ChatTypeSupergroup -> if (t.isChannel) ScopeKey.Channel else ScopeKey.Group
}

internal fun ScopeKey.nativeMuteScope(): NotificationSettingsScope = when (this) {
    ScopeKey.Private -> NotificationSettingsScopePrivateChats
    ScopeKey.Group -> NotificationSettingsScopeGroupChats
    ScopeKey.Channel -> NotificationSettingsScopeChannelChats
}

internal fun effectiveMute(settings: ChatNotificationSettings, defaultMuteFor: Int?): Boolean? =
    (if (settings.useDefaultMuteFor) defaultMuteFor else settings.muteFor)?.takeIf { it >= 0 }?.let { it > 0 }

internal fun formatNotificationPreview(message: Message): String = when (val content = message.content) {
    is MessageText -> content.chatBody().take(1000)
    is MessagePhoto -> content.chatBody().takeIf { it.isNotBlank() }?.let { "Фото: ${it.take(1000)}" } ?: "Фото"
    is MessageVideo -> content.chatBody().takeIf { it.isNotBlank() }?.let { "Видео: ${it.take(1000)}" } ?: "Видео"
    is MessageAnimation -> "GIF"
    is MessageVoiceNote -> "Голосовое сообщение"
    is MessageVideoNote -> "Видеосообщение"
    is MessageAudio -> "Аудио"
    is MessageDocument -> "Файл: ${content.document.fileName.take(1000)}"
    is MessageSticker -> "Стикер ${content.sticker.emoji}".trim()
    else -> message.chatBody().takeIf { it.isNotBlank() } ?: "Новое сообщение"
}
