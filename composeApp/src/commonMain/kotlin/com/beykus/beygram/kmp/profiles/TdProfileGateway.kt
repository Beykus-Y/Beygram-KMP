package com.beykus.beygram.kmp.profiles

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.ui.profile.verifiedProfileHttps
import com.beykus.beygram.kmp.chatBody
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException

/**
 * TDLib adapter for profiles and shared media.
 * Uses GetUserFullInfo / GetBasicGroupFullInfo / GetSupergroupFullInfo and SearchChatMessages.
 */
internal class TdProfileGateway(
    private val td: TdClient,
    private val access: ProfileAccessWindow,
    private val allowChatMedia: (Long) -> Boolean,
    private val canExposeMessage: (Long, Long) -> Boolean,
    private val avatarRef: (Chat) -> ChatMediaRef?,
) : ProfileGateway {
    override fun revision(chatId: Long) = access.revision(chatId)
    override fun currentRevision(chatId: Long) = access.current(chatId)

    private fun requireCurrent(chatId: Long, revision: ProfileRevision) {
        if (td.authorizationState.value !is AuthorizationStateReady || access.current(chatId) != revision) {
            throw ProfileUnavailable()
        }
    }

    private suspend fun verifiedChat(chatId: Long, revision: ProfileRevision): Chat {
        requireCurrent(chatId, revision)
        if (chatId == 0L) throw ProfileUnavailable()
        val chat = td.send(GetChat(chatId = chatId))
        requireCurrent(chatId, revision)
        if (chat.id != chatId) throw ProfileUnavailable()
        when (val type = chat.type) {
            is ChatTypeBasicGroup -> access.bindGroup(chatId, -type.basicGroupId)
            is ChatTypeSupergroup -> access.bindGroup(chatId, type.supergroupId)
            else -> Unit
        }
        requireCurrent(chatId, revision)
        return chat
    }

    private fun Chat.mediaAllowed(): Boolean =
        allowChatMedia(id) && !hasProtectedContent &&
            (type is ChatTypePrivate || type is ChatTypeBasicGroup || type is ChatTypeSupergroup)

    override suspend fun chatProfile(chatId: Long): ProfileInfo {
        val captured = currentRevision(chatId)
        val chat = verifiedChat(chatId, captured)
        val result = when (val type = chat.type) {
            is ChatTypePrivate -> userProfile(chatId, chat, type.userId, captured)
            is ChatTypeSecret -> ProfileInfo(chatId = chatId, title = chat.title, kind = ProfileKind.Secret)
            is ChatTypeBasicGroup -> basicGroupProfile(chatId, chat, type.basicGroupId, captured)
            is ChatTypeSupergroup -> supergroupProfile(chatId, chat, type, captured)
            else -> throw ProfileUnavailable()
        }
        requireCurrent(chatId, captured)
        return result.copy(avatar = if (chat.mediaAllowed()) avatarRef(chat) else null)
    }

    private suspend fun userProfile(chatId: Long, chat: Chat, userId: Long, captured: ProfileRevision): ProfileInfo {
        val user = td.send(GetUser(userId = userId))
        requireCurrent(chatId, captured)
        if (user.id != userId) throw ProfileUnavailable()
        val full = try {
            if (user.haveAccess) td.send(GetUserFullInfo(userId = userId)) else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val usernames = user.usernames?.activeUsernames.orEmpty().filter { it.isNotBlank() }
        val name = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
        val deleted = user.type is UserTypeDeleted
        val status = when {
            user.type is UserTypeBot -> ProfilePresence.Bot
            deleted -> ProfilePresence.DeletedAccount
            else -> presenceOf(user)
        }
        return ProfileInfo(
            chatId = chatId,
            title = name.ifBlank { chat.title },
            kind = if (user.type is UserTypeBot) ProfileKind.Bot else ProfileKind.Person,
            firstName = user.firstName,
            lastName = user.lastName,
            username = usernames.firstOrNull().orEmpty(),
            usernames = usernames,
            bio = full?.bio?.text.orEmpty(),
            status = status,
            isVerified = user.verificationStatus?.isVerified == true,
            isSelf = false,
            phone = user.phoneNumber.takeIf { it.isNotBlank() && user.haveAccess }.orEmpty(),
        )
    }

    private suspend fun basicGroupProfile(chatId: Long, chat: Chat, groupId: Long, captured: ProfileRevision): ProfileInfo {
        val group = td.send(GetBasicGroup(basicGroupId = groupId))
        requireCurrent(chatId, captured)
        val full = td.send(GetBasicGroupFullInfo(basicGroupId = groupId))
        requireCurrent(chatId, captured)
        val canList = chat.mediaAllowed() && access.memberViewNotRevoked(-groupId) && group.id == groupId && group.isActive &&
            group.status !is ChatMemberStatusLeft && group.status !is ChatMemberStatusBanned
        val preview = try {
            if (canList) resolveMembers(chatId, captured, full.members.orEmpty().take(PREVIEW_MEMBERS)) else emptyList()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val admins = if (canList) full.members.orEmpty().count { it.status.isStaff() } else null
        return ProfileInfo(
            chatId = chatId,
            title = chat.title,
            kind = ProfileKind.Group,
            bio = full.description,
            memberCount = group.memberCount,
            administratorCount = admins,
            canListMembers = canList,
            members = preview,
            isVerified = false,
        )
    }

    private suspend fun supergroupProfile(chatId: Long, chat: Chat, type: ChatTypeSupergroup, captured: ProfileRevision): ProfileInfo {
        val supergroup = td.send(GetSupergroup(supergroupId = type.supergroupId))
        requireCurrent(chatId, captured)
        if (supergroup.id != type.supergroupId) throw ProfileUnavailable()
        val full = td.send(GetSupergroupFullInfo(supergroupId = type.supergroupId))
        requireCurrent(chatId, captured)
        val canList = chat.mediaAllowed() && access.memberViewNotRevoked(type.supergroupId) && full.canGetMembers && !full.hasHiddenMembers
        val preview = if (canList) {
            try {
                loadSupergroupMembers(chatId, captured, type.supergroupId, 0, PREVIEW_MEMBERS)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        } else emptyList()
        val usernames = supergroup.usernames?.activeUsernames.orEmpty().filter { it.isNotBlank() }
        val isChannel = type.isChannel || supergroup.isChannel
        return ProfileInfo(
            chatId = chatId,
            title = chat.title,
            kind = if (isChannel) ProfileKind.Channel else ProfileKind.Group,
            username = usernames.firstOrNull().orEmpty(),
            usernames = usernames,
            bio = full.description,
            memberCount = full.memberCount ?: supergroup.memberCount,
            administratorCount = full.administratorCount,
            canListMembers = canList,
            members = preview,
            isVerified = supergroup.verificationStatus?.isVerified == true,
        )
    }

    override suspend fun loadMembers(chatId: Long, offset: Int, limit: Int): List<ProfileMember> {
        if (offset !in 0..10_000 || limit !in 1..50) return emptyList()
        val captured = currentRevision(chatId)
        val chat = verifiedChat(chatId, captured)
        if (!chat.mediaAllowed()) return emptyList()
        val result = when (val type = chat.type) {
            is ChatTypeBasicGroup -> {
                val group = td.send(GetBasicGroup(basicGroupId = type.basicGroupId))
                requireCurrent(chatId, captured)
                if (!access.memberViewNotRevoked(-type.basicGroupId) || group.id != type.basicGroupId || !group.isActive ||
                    group.status is ChatMemberStatusLeft || group.status is ChatMemberStatusBanned
                ) return emptyList()
                val full = td.send(GetBasicGroupFullInfo(basicGroupId = type.basicGroupId))
                requireCurrent(chatId, captured)
                resolveMembers(chatId, captured, full.members.orEmpty().drop(offset).take(limit))
            }
            is ChatTypeSupergroup -> {
                val full = td.send(GetSupergroupFullInfo(supergroupId = type.supergroupId))
                requireCurrent(chatId, captured)
                if (!access.memberViewNotRevoked(type.supergroupId) || !full.canGetMembers || full.hasHiddenMembers) return emptyList()
                loadSupergroupMembers(chatId, captured, type.supergroupId, offset, limit)
            }
            else -> emptyList()
        }
        requireCurrent(chatId, captured)
        return result
    }

    private suspend fun loadSupergroupMembers(
        chatId: Long, captured: ProfileRevision, supergroupId: Long, offset: Int, limit: Int,
    ): List<ProfileMember> {
        requireCurrent(chatId, captured)
        val page = td.send(
            GetSupergroupMembers(
                supergroupId = supergroupId,
                filter = SupergroupMembersFilterRecent,
                offset = offset,
                limit = limit,
            ),
        )
        return resolveMembers(chatId, captured, page.members.orEmpty().take(limit))
    }

    private suspend fun resolveMembers(chatId: Long, captured: ProfileRevision, members: List<ChatMember>): List<ProfileMember> =
        members.mapNotNull { member ->
            requireCurrent(chatId, captured)
            resolveMember(member)
        }.distinctBy { it.userId }

    private suspend fun resolveMembers(chatId: Long, members: List<ChatMember>): List<ProfileMember> =
        members.mapNotNull { member -> resolveMember(chatId, member) }

    private suspend fun resolveMember(member: ChatMember): ProfileMember? {
        val sender = member.memberId as? MessageSenderUser ?: return null
        val user = try {
            td.send(GetUser(userId = sender.userId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (user.id != sender.userId || !user.haveAccess) return null
        val role = when (member.status) {
            is ChatMemberStatusCreator -> ProfileMemberRole.Owner
            is ChatMemberStatusAdministrator -> ProfileMemberRole.Admin
            is ChatMemberStatusLeft, is ChatMemberStatusBanned -> return null
            else -> ProfileMemberRole.Member
        }
        val name = when {
            user.type is UserTypeDeleted -> "Deleted account"
            else -> listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "User ${user.id}" }
        }
        return ProfileMember(
            userId = user.id,
            name = name,
            username = user.usernames?.activeUsernames.orEmpty().firstOrNull { it.isNotBlank() }.orEmpty(),
            role = role,
            online = user.status is UserStatusOnline,
            isBot = user.type is UserTypeBot,
        )
    }

    override suspend fun sharedMediaCounts(chatId: Long): SharedMediaCounts {
        val captured = currentRevision(chatId)
        val chat = verifiedChat(chatId, captured)
        if (!chat.mediaAllowed()) return SharedMediaCounts()
        suspend fun scopedCount(filter: SearchMessagesFilter): Int? {
            requireCurrent(chatId, captured)
            return count(chatId, filter)?.takeIf { it >= 0 }
        }
        val counts = SharedMediaCounts(
            photoVideo = scopedCount(SearchMessagesFilterPhotoAndVideo),
            files = scopedCount(SearchMessagesFilterDocument),
            music = scopedCount(SearchMessagesFilterAudio),
            links = scopedCount(SearchMessagesFilterUrl),
        )
        requireCurrent(chatId, captured)
        return counts
    }

    private suspend fun count(chatId: Long, filter: SearchMessagesFilter): Int? = try {
        td.send(
            GetChatMessageCount(
                chatId = chatId,
                topicId = null,
                filter = filter,
                returnLocal = false,
            ),
        ).count
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    override suspend fun sharedMedia(
        chatId: Long,
        kind: SharedMediaKind,
        fromMessageId: Long,
        limit: Int,
    ): SharedMediaPage {
        val bounded = limit.coerceIn(1, 50)
        val captured = currentRevision(chatId)
        val chat = verifiedChat(chatId, captured)
        if (!chat.mediaAllowed() || fromMessageId < 0L) return SharedMediaPage()
        val found = td.send(
            SearchChatMessages(
                chatId = chatId,
                topicId = null,
                query = "",
                senderId = null,
                fromMessageId = fromMessageId,
                offset = 0,
                limit = bounded,
                filter = filterFor(kind),
            ),
        )
        requireCurrent(chatId, captured)
        val items = found.messages.orEmpty().filterNotNull().asSequence().take(bounded)
            .filter { message ->
                message.chatId == chatId && message.id > 0L && message.id != fromMessageId &&
                    allowedProfileMessage(message) && canExposeMessage(chatId, message.id)
            }
            .distinctBy { it.id }
            .mapNotNull { message -> sharedMediaItem(kind, message) }
            .toList()
        val next = found.nextFromMessageId.takeIf { it > 0L && (fromMessageId == 0L || it < fromMessageId) } ?: 0L
        requireCurrent(chatId, captured)
        return SharedMediaPage(items, next, found.totalCount.coerceAtLeast(0), next != 0L)
    }

    private fun filterFor(kind: SharedMediaKind): SearchMessagesFilter = when (kind) {
        SharedMediaKind.PhotoVideo -> SearchMessagesFilterPhotoAndVideo
        SharedMediaKind.Files -> SearchMessagesFilterDocument
        SharedMediaKind.Music -> SearchMessagesFilterAudio
        SharedMediaKind.Links -> SearchMessagesFilterUrl
    }

    private fun sharedMediaItem(kind: SharedMediaKind, message: Message): SharedMediaItem? {
        return when (kind) {
            SharedMediaKind.PhotoVideo -> {
                val label = when (message.content) {
                    is MessagePhoto -> "Photo"
                    is MessageVideo -> "Video"
                    else -> return null
                }
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = label,
                    text = message.chatBody().take(240),
                    subtitle = label,
                    dateSeconds = message.date,
                )
            }
            SharedMediaKind.Files -> {
                val document = (message.content as? MessageDocument)?.document ?: return null
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = document.fileName.take(120).ifBlank { "File" },
                    text = message.chatBody().take(240),
                    subtitle = document.document.let { formatBytes(maxOf(it.size, it.expectedSize)) },
                    dateSeconds = message.date,
                )
            }
            SharedMediaKind.Music -> {
                val audio = (message.content as? MessageAudio)?.audio ?: return null
                val performer = audio.performer.take(100)
                val duration = audio.duration.takeIf { it > 0 }?.let(::formatDuration).orEmpty()
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = audio.title.ifBlank { audio.fileName.ifBlank { "Audio" } }.take(120),
                    text = message.chatBody().take(240),
                    subtitle = listOf(performer, duration).filter { it.isNotBlank() }.joinToString(" · "),
                    dateSeconds = message.date,
                )
            }
            SharedMediaKind.Links -> {
                val url = extractUrl(message) ?: return null
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = url,
                    text = message.chatBody().take(240),
                    subtitle = "Link",
                    dateSeconds = message.date,
                    url = url,
                )
            }
        }
    }

    private fun extractUrl(message: Message): String? {
        val formatted = when (val content = message.content) {
            is MessageText -> content.text
            is MessagePhoto -> content.caption
            is MessageVideo -> content.caption
            is MessageAnimation -> content.caption
            is MessageAudio -> content.caption
            is MessageDocument -> content.caption
            is MessageVoiceNote -> content.caption
            else -> null
        } ?: return null
        val text = formatted.text
        for (entity in formatted.entities.orEmpty()) {
            when (val type = entity.type) {
                is TextEntityTypeTextUrl -> verifiedProfileHttps(type.url)?.let { return it }
                is TextEntityTypeUrl -> {
                    if (entity.offset in text.indices && entity.length in 1..(text.length - entity.offset)) {
                        verifiedProfileHttps(text.substring(entity.offset, entity.offset + entity.length))?.let { return it }
                    }
                }
                else -> Unit
            }
        }
        return null // Unrecognized text is not an external navigation target.
    }

    private fun presenceOf(user: User): ProfilePresence = when (val status = user.status) {
        is UserStatusOnline -> ProfilePresence.Online
        is UserStatusOffline -> if (status.wasOnline > 0) ProfilePresence.LastSeen(status.wasOnline.toLong()) else ProfilePresence.LongAgo
        is UserStatusRecently -> ProfilePresence.Recently
        is UserStatusLastWeek -> ProfilePresence.LastWeek
        is UserStatusLastMonth -> ProfilePresence.LastMonth
        else -> ProfilePresence.LongAgo
    }

    private fun ChatMemberStatus.isStaff(): Boolean =
        this is ChatMemberStatusCreator || this is ChatMemberStatusAdministrator

    private fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    private fun formatDuration(seconds: Int): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    private companion object {
        const val PREVIEW_MEMBERS = 10
    }
}

internal fun allowedProfileMessage(message: Message): Boolean =
    message.canBeSaved && message.selfDestructType == null && message.ephemeralContent == null &&
        message.restrictionInfo == null && when (val content = message.content) {
        is MessagePhoto -> !content.isSecret && !content.hasSpoiler
        is MessageVideo -> !content.isSecret && !content.hasSpoiler
        is MessageText, is MessageDocument, is MessageAudio -> true
        else -> false
    }
