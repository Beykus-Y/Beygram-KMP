package com.beykus.beygram.kmp.notifications

import com.beykus.beygram.kmp.ChatMediaRef
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private enum class ScopeKey { Private, Group, Channel }

/** Native notification input is private. Publish only verified account- and chat-scoped projections. */
internal class TdNotificationsController(
    private val td: TdClient,
    private val scope: CoroutineScope,
    private val onChatLoaded: (Chat) -> Unit,
    @Suppress("UNUSED_PARAMETER") issueAvatar: (Chat) -> ChatMediaRef?,
) : NotificationsController {
    private val _notificationsState = MutableStateFlow(NotificationsState())
    override val notificationsState: StateFlow<NotificationsState> = _notificationsState.asStateFlow()
    private val _notificationPresentation = MutableStateFlow(NotificationPresentation())
    override val notificationPresentation: StateFlow<NotificationPresentation> = _notificationPresentation.asStateFlow()

    private val lock = Mutex()
    private val groups = linkedMapOf<Int, NotificationPayload>()
    private val chats = mutableMapOf<Long, Chat>()
    private val chatMutes = mutableMapOf<Long, ChatNotificationSettings>()
    private val protection = mutableMapOf<Long, Boolean>()
    private val scopeMutes = mutableMapOf<ScopeKey, ScopeNotificationSettings>()
    private val senderNames = mutableMapOf<Long, String>()
    private val resolvingChats = mutableSetOf<Long>()
    private val resolvingSenders = mutableSetOf<Long>()
    private var generation = 0L
    private var ready = false
    private var session: NotificationSession? = null
    private var initialized = false
    private var unread = 0
    private var pending = false
    private var snapshot = false

    override fun updatePresentation(presentation: NotificationPresentation) {
        if (td.authorizationState.value is AuthorizationStateReady) _notificationPresentation.value = presentation
    }

    // Incoming notification UI does not mutate Telegram state. Reply and native dismiss are disabled.
    suspend fun handleUpdate(update: Update) {
        if (update is UpdateAuthorizationState) {
            val verify = lock.withLock {
                if (update.authorizationState !is AuthorizationStateReady) {
                    resetLocked()
                    null
                } else if (!ready) {
                    ready = true
                    ++generation
                } else null
            }
            if (verify != null) verifyAccount(verify)
            return
        }

        val lookups = lock.withLock {
            if (!currentLocked(generation)) return
            when (update) {
                is UpdateUnreadChatCount -> if (update.chatList is ChatListMain) unread = update.unreadCount.coerceAtLeast(0)
                is UpdateHavePendingNotifications ->
                    pending = update.haveDelayedNotifications || update.haveUnreceivedNotifications
                is UpdateScopeNotificationSettings -> scopeMutes[scopeKeyOf(update.scope)] = update.notificationSettings
                is UpdateChatNotificationSettings -> chatMutes[update.chatId] = update.notificationSettings
                is UpdateChatTitle -> chats[update.chatId]?.let { chats[update.chatId] = it.copy(title = update.title) }
                is UpdateChatHasProtectedContent -> protection[update.chatId] = update.hasProtectedContent
                is UpdateChatPosition -> if (update.position.list is ChatListArchive) {
                    chats[update.chatId]?.let {
                        chats[update.chatId] = it.copy(positions = it.positions.filterNot { pos ->
                            pos.list is ChatListArchive
                        } + update.position)
                    }
                }
                is UpdateActiveNotifications -> {
                    val previous = groups.toMap()
                    groups.clear()
                    update.groups.takeLast(25).filterNot { it.type is NotificationGroupTypeCalls }.forEach { group ->
                        val notices = group.notifications.takeLast(10).mapNotNull { toNotice(it, group.chatId) }
                            .distinctBy(NotificationNoticeItem::id).sortedBy(NotificationNoticeItem::id)
                        if (notices.isNotEmpty()) {
                            val alert = previous[group.id]?.takeIf { it.chatId == group.chatId }?.alertId ?: 0
                            groups[group.id] = NotificationPayload(
                                groupId = group.id,
                                chatId = group.chatId,
                                totalCount = group.totalCount,
                                notices = notices,
                                alertId = alert.takeIf { id -> notices.any { it.id == id } } ?: 0,
                                isSecret = group.type is NotificationGroupTypeSecretChat,
                            )
                        }
                    }
                    initialized = true
                    snapshot = true
                }
                is UpdateNotificationGroup -> onGroupLocked(update)
                is UpdateNotification -> {
                    val group = groups[update.notificationGroupId]
                    if (group != null) {
                        val changed = toNotice(update.notification, group.chatId)
                        val notices = group.notices.mapNotNull {
                            if (it.id == update.notification.id) changed else it
                        }
                        if (notices.isEmpty()) groups.remove(group.groupId)
                        else groups[group.groupId] = group.copy(notices = notices)
                    }
                }
                is UpdateDeleteMessages -> if (!update.fromCache) removeNoticesLocked(update.chatId, update.messageIds.toSet())
                is UpdateMessageContent -> removeNoticesLocked(update.chatId, setOf(update.messageId))
                is UpdateMessageEdited -> removeNoticesLocked(update.chatId, setOf(update.messageId))
                else -> return
            }
            trimLocked()
            publishLocked()
            resolveLocked()
        }
        launchLookups(lookups)
    }

    private fun onGroupLocked(update: UpdateNotificationGroup) {
        initialized = true
        if (update.type is NotificationGroupTypeCalls) {
            groups.remove(update.notificationGroupId)
            return
        }
        val old = groups[update.notificationGroupId]?.takeIf { it.chatId == update.chatId }
        val removed = update.removedNotificationIds.toSet()
        val added = update.addedNotifications.takeLast(10)
        val merged = (old?.notices.orEmpty().filterNot { it.id in removed } + added.mapNotNull {
            toNotice(it, update.chatId)
        }).associateBy { it.id }.values.sortedBy { it.id }.takeLast(10)
        val oldMax = old?.notices?.maxOfOrNull { it.id } ?: 0
        val alert = if (update.notificationSoundId != 0L) added.filter { item ->
            !item.isSilent && item.id > oldMax && merged.any { it.id == item.id }
        }.maxOfOrNull { it.id } ?: 0 else 0
        val previousAlert = old?.alertId?.takeIf { id -> merged.any { it.id == id } } ?: 0
        if (merged.isEmpty() || update.totalCount <= 0) groups.remove(update.notificationGroupId)
        else groups[update.notificationGroupId] = NotificationPayload(
            groupId = update.notificationGroupId,
            chatId = update.chatId,
            totalCount = update.totalCount,
            notices = merged,
            alertId = maxOf(previousAlert, alert),
            isSecret = update.type is NotificationGroupTypeSecretChat,
        )
    }

    private fun removeNoticesLocked(chatId: Long, changed: Set<Long>) {
        val affected = groups.values.filter { it.chatId == chatId }
        for (group in affected) {
            val remaining = group.notices.filterNot { it.messageId in changed }
            if (remaining.isEmpty()) groups.remove(group.groupId)
            else if (remaining.size != group.notices.size) groups[group.groupId] = group.copy(notices = remaining)
        }
    }

    private fun verifyAccount(epoch: Long) = scope.launch {
        val user = native { td.send(GetMe()) } ?: return@launch
        if (user.id <= 0L) return@launch
        val lookups = lock.withLock {
            if (!currentLocked(epoch)) return@launch
            session = NotificationSession(epoch, user.id)
            publishLocked()
            resolveLocked()
        }
        launchLookups(lookups)
        // These are local TDLib options enabling bounded notification updates, not OS permission or posting.
        for ((name, value) in listOf("notification_group_size_max" to 10L, "notification_group_count_max" to 25L)) {
            if (!lock.withLock { currentLocked(epoch) }) return@launch
            native { td.send(SetOption(name = name, value = OptionValueInteger(value = value))) }
        }
        for ((key, notificationScope) in listOf(
            ScopeKey.Private to NotificationSettingsScopePrivateChats,
            ScopeKey.Group to NotificationSettingsScopeGroupChats,
            ScopeKey.Channel to NotificationSettingsScopeChannelChats,
        )) {
            if (!lock.withLock { currentLocked(epoch) }) return@launch
            val settings = native { td.send(GetScopeNotificationSettings(scope = notificationScope)) } ?: continue
            lock.withLock {
                if (!currentLocked(epoch)) return@launch
                scopeMutes[key] = settings
                publishLocked()
            }
        }
    }

    private data class Lookups(val epoch: Long, val chats: List<Long>, val senders: List<Long>)
    private fun resolveLocked(includeChats: Boolean = true): Lookups {
        if (session == null) return Lookups(generation, emptyList(), emptyList())
        val chatIds = if (includeChats) groups.values.filterNot { it.isSecret }.map { it.chatId }.distinct()
            .filter { it !in chats && resolvingChats.add(it) } else emptyList()
        val senderIds = groups.values.filter { hasKnownSafeChat(it) }.flatMap { it.notices }
            .mapNotNull { it.senderUserId?.takeIf { _ -> it.previewAllowed } }.distinct()
            .filter { it !in senderNames && resolvingSenders.add(it) }
        return Lookups(generation, chatIds, senderIds)
    }

    private fun launchLookups(todo: Lookups) {
        todo.chats.forEach { id ->
            scope.launch {
                val chat = if (lock.withLock { currentLocked(todo.epoch) }) native { td.send(GetChat(chatId = id)) } else null
                val next = lock.withLock {
                    if (!currentLocked(todo.epoch)) return@launch
                    resolvingChats.remove(id)
                    if (chat?.id != id || groups.values.none { it.chatId == id }) return@launch
                    chats[id] = chat
                    onChatLoaded(chat)
                    publishLocked()
                    val senders = resolveLocked(includeChats = false).senders
                    Lookups(todo.epoch, emptyList(), senders)
                }
                launchLookups(next)
            }
        }
        todo.senders.forEach { id ->
            scope.launch {
                val user = if (lock.withLock { currentLocked(todo.epoch) }) native { td.send(GetUser(userId = id)) } else null
                lock.withLock {
                    if (!currentLocked(todo.epoch)) return@launch
                    resolvingSenders.remove(id)
                    if (user?.id != id || groups.values.none { group ->
                        group.notices.any { it.senderUserId == id }
                    }) return@launch
                    senderNames[id] = listOf(user.firstName, user.lastName).filter(String::isNotBlank).joinToString(" ").take(120)
                    publishLocked()
                }
            }
        }
    }

    private fun trimLocked() {
        while (groups.size > 25) groups.remove(groups.keys.first())
        val referencedChats = groups.values.map { it.chatId }.toSet()
        val referencedSenders = groups.values.flatMap { it.notices }.mapNotNull { it.senderUserId }.toSet()
        chats.keys.retainAll(referencedChats)
        if (protection.size > 250) protection.keys.retainAll(referencedChats)
        if (chatMutes.size > 250) chatMutes.keys.retainAll(referencedChats)
        senderNames.keys.retainAll(referencedSenders)
    }

    private fun hasKnownSafeChat(group: NotificationPayload): Boolean {
        val c = chats[group.chatId] ?: return false
        return !group.isSecret && c.type !is ChatTypeSecret && !c.hasProtectedContent &&
            protection[group.chatId] != true
    }

    private fun publicGroupLocked(group: NotificationPayload): NotificationPayload {
        val chat = chats[group.chatId]
        val protected = chat?.hasProtectedContent == true || protection[group.chatId] == true
        val secret = group.isSecret || chat?.type is ChatTypeSecret
        val safe = hasKnownSafeChat(group)
        val visibleTitle = safe && group.notices.lastOrNull()?.previewAllowed == true
        val settings = chatMutes[group.chatId] ?: chat?.notificationSettings
        val muted = settings?.let { if (it.useDefaultMuteFor && chat != null)
            (scopeMutes[scopeKeyOf(chat)]?.muteFor ?: 0) > 0 else it.muteFor > 0 } ?: false
        val projected = group.notices.map { item ->
            val canShow = safe && item.previewAllowed
            item.copy(
                sender = if (canShow) item.senderUserId?.let(senderNames::get).orEmpty() else "",
                text = if (canShow) item.text else "New message",
                previewAllowed = canShow,
                messageId = item.messageId.takeIf { canShow } ?: 0L,
                topicId = item.topicId.takeIf { canShow } ?: 0L,
                senderUserId = null,
            )
        }
        return group.copy(
            title = if (visibleTitle) chat?.title?.take(160)?.ifBlank { "BeyGram" } ?: "BeyGram" else "BeyGram",
            metadataReady = visibleTitle,
            isGroup = visibleTitle && (chat?.type is ChatTypeBasicGroup || chat?.type is ChatTypeSupergroup),
            isSecret = secret,
            notices = projected,
            archived = chat?.positions?.any { it.list is ChatListArchive && it.order > 0L } == true,
            hasProtectedContent = protected,
            isMuted = muted,
        )
    }

    private fun publishLocked() {
        val valid = session?.takeIf { currentLocked(it.generation) }
        _notificationsState.value = if (valid == null) NotificationsState() else NotificationsState(
            groups = groups.values.sortedBy { it.groupId }.map(::publicGroupLocked),
            totalUnreadChats = unread,
            initialized = initialized,
            hasPending = pending,
            snapshot = snapshot,
            session = valid,
        )
    }

    private fun currentLocked(epoch: Long): Boolean =
        ready && generation == epoch && td.authorizationState.value is AuthorizationStateReady

    private fun resetLocked() {
        generation++
        ready = false
        session = null
        groups.clear()
        chats.clear()
        protection.clear()
        chatMutes.clear()
        scopeMutes.clear()
        senderNames.clear()
        resolvingChats.clear()
        resolvingSenders.clear()
        initialized = false
        unread = 0
        pending = false
        snapshot = false
        _notificationPresentation.value = NotificationPresentation()
        _notificationsState.value = NotificationsState()
    }

    private fun toNotice(notification: Notification, chatId: Long): NotificationNoticeItem? {
        if (notification.id <= 0 || chatId == 0L) return null
        return when (val type = notification.type) {
            is NotificationTypeNewMessage -> {
                val msg = type.message
                if (msg.id <= 0L || msg.chatId != chatId) return null
                val preview = type.showPreview && msg.canBeSaved && msg.selfDestructType == null &&
                    msg.selfDestructIn <= 0.0 && msg.ephemeralContent == null && msg.ephemeralMessageId == 0 &&
                    msg.restrictionInfo == null
                NotificationNoticeItem(
                    id = notification.id,
                    dateSeconds = notification.date.toLong(),
                    sender = "",
                    text = if (preview) formatNotificationPreview(msg) else "New message",
                    previewAllowed = preview,
                    messageId = msg.id,
                    topicId = (msg.topicId as? MessageTopicForum)?.forumTopicId?.toLong() ?: 0L,
                    senderUserId = (msg.senderId as? MessageSenderUser)?.userId?.takeIf { it > 0L },
                )
            }
            is NotificationTypeNewSecretChat ->
                NotificationNoticeItem(notification.id, notification.date.toLong(), "", "New message", false)
            else -> null
        }
    }
}

private suspend inline fun <T> native(request: () -> T): T? = try {
    request()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    null
}

private fun scopeKeyOf(scope: NotificationSettingsScope): ScopeKey = when (scope) {
    NotificationSettingsScopePrivateChats -> ScopeKey.Private
    NotificationSettingsScopeGroupChats -> ScopeKey.Group
    NotificationSettingsScopeChannelChats -> ScopeKey.Channel
}

private fun scopeKeyOf(chat: Chat): ScopeKey = when (val t = chat.type) {
    is ChatTypePrivate, is ChatTypeSecret -> ScopeKey.Private
    is ChatTypeBasicGroup -> ScopeKey.Group
    is ChatTypeSupergroup -> if (t.isChannel) ScopeKey.Channel else ScopeKey.Group
}

private fun formatNotificationPreview(message: Message): String = when (val content = message.content) {
    is MessageText -> content.text.text.ifBlank { "New message" }.take(1000)
    is MessagePhoto -> content.caption.text.takeIf { it.isNotBlank() }?.let { "Photo: ${it.take(1000)}" } ?: "Photo"
    is MessageVideo -> content.caption.text.takeIf { it.isNotBlank() }?.let { "Video: ${it.take(1000)}" } ?: "Video"
    is MessageAnimation -> "GIF"
    is MessageVoiceNote -> "Voice message"
    is MessageVideoNote -> "Video message"
    is MessageAudio -> "Audio"
    is MessageDocument -> "File"
    is MessageSticker -> "Sticker"
    else -> "New message"
}
