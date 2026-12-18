package com.beykus.beygram.kmp.profiles

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.ChatMediaSummary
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
    private val onChatSeen: (Chat) -> Unit = {},
    private val avatarRef: (Long, File?) -> ChatMediaRef? = { _, _ -> null },
    private val scopeMedia: (Long, Message) -> ChatMediaSummary? = { _, _ -> null },
) : ProfileGateway {
    override suspend fun selfProfile(): ProfileInfo? {
        val user = try {
            td.send(GetMe)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val full = try {
            td.send(GetUserFullInfo(userId = user.id))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val usernames = user.usernames?.activeUsernames.orEmpty().filter { it.isNotBlank() }
        val name = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
        return ProfileInfo(
            chatId = 0L,
            title = name.ifBlank { "BeyGram" },
            kind = ProfileKind.Person,
            avatar = avatarRef(0L, user.profilePhoto?.small),
            firstName = user.firstName,
            lastName = user.lastName,
            username = usernames.firstOrNull().orEmpty(),
            usernames = usernames,
            bio = full?.bio?.text.orEmpty(),
            status = presenceOf(user),
            isVerified = user.verificationStatus?.isVerified == true,
            isSelf = true,
            phone = user.phoneNumber.takeIf { it.isNotBlank() && user.haveAccess }.orEmpty(),
        )
    }

    override suspend fun chatProfile(chatId: Long): ProfileInfo {
        val chat = td.send(GetChat(chatId = chatId))
        onChatSeen(chat)
        return when (val type = chat.type) {
            is ChatTypePrivate -> userProfile(chatId, chat, type.userId)
            is ChatTypeSecret -> userProfile(chatId, chat, type.userId).copy(kind = ProfileKind.Secret)
            is ChatTypeBasicGroup -> basicGroupProfile(chatId, chat, type.basicGroupId)
            is ChatTypeSupergroup -> supergroupProfile(chatId, chat, type)
            else -> ProfileInfo(chatId = chatId, title = chat.title, avatar = avatarRef(chatId, chat.photo?.small))
        }
    }

    private suspend fun userProfile(chatId: Long, chat: Chat, userId: Long): ProfileInfo {
        val user = td.send(GetUser(userId = userId))
        val full = try {
            td.send(GetUserFullInfo(userId = userId))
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
        val photo = user.profilePhoto?.small ?: chat.photo?.small
        return ProfileInfo(
            chatId = chatId,
            title = name.ifBlank { chat.title },
            kind = if (user.type is UserTypeBot) ProfileKind.Bot else ProfileKind.Person,
            avatar = avatarRef(chatId, photo),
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

    private suspend fun basicGroupProfile(chatId: Long, chat: Chat, groupId: Long): ProfileInfo {
        val group = td.send(GetBasicGroup(basicGroupId = groupId))
        val full = td.send(GetBasicGroupFullInfo(basicGroupId = groupId))
        val preview = try {
            resolveMembers(chatId, full.members.orEmpty().take(PREVIEW_MEMBERS))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
        val admins = full.members.orEmpty().count { it.status.isStaff() }
        return ProfileInfo(
            chatId = chatId,
            title = chat.title,
            kind = ProfileKind.Group,
            avatar = avatarRef(chatId, full.photo.largestFile() ?: chat.photo?.small),
            bio = full.description,
            memberCount = group.memberCount,
            administratorCount = admins,
            canListMembers = full.members.orEmpty().isNotEmpty(),
            members = preview,
            isVerified = false,
        )
    }

    private suspend fun supergroupProfile(chatId: Long, chat: Chat, type: ChatTypeSupergroup): ProfileInfo {
        val supergroup = td.send(GetSupergroup(supergroupId = type.supergroupId))
        val full = td.send(GetSupergroupFullInfo(supergroupId = type.supergroupId))
        val hidden = full.hasHiddenMembers
        val canList = full.canGetMembers && !hidden
        val preview = if (canList) {
            try {
                loadSupergroupMembers(chatId, type.supergroupId, 0, PREVIEW_MEMBERS)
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
            avatar = avatarRef(chatId, full.photo.largestFile() ?: chat.photo?.small),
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
        if (offset < 0 || limit !in 1..200) return emptyList()
        val chat = td.send(GetChat(chatId = chatId))
        onChatSeen(chat)
        return when (val type = chat.type) {
            is ChatTypeBasicGroup -> {
                val full = td.send(GetBasicGroupFullInfo(basicGroupId = type.basicGroupId))
                resolveMembers(chatId, full.members.orEmpty().drop(offset).take(limit))
            }
            is ChatTypeSupergroup -> loadSupergroupMembers(chatId, type.supergroupId, offset, limit)
            else -> emptyList()
        }
    }

    private suspend fun loadSupergroupMembers(chatId: Long, supergroupId: Long, offset: Int, limit: Int): List<ProfileMember> {
        val page = td.send(
            GetSupergroupMembers(
                supergroupId = supergroupId,
                filter = SupergroupMembersFilterRecent,
                offset = offset,
                limit = limit,
            ),
        )
        return resolveMembers(chatId, page.members.orEmpty())
    }

    private suspend fun resolveMembers(chatId: Long, members: List<ChatMember>): List<ProfileMember> =
        members.mapNotNull { member -> resolveMember(chatId, member) }

    private suspend fun resolveMember(chatId: Long, member: ChatMember): ProfileMember? {
        val sender = member.memberId as? MessageSenderUser ?: return null
        val user = try {
            td.send(GetUser(userId = sender.userId))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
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
            avatar = avatarRef(chatId, user.profilePhoto?.small),
        )
    }

    override suspend fun sharedMediaCounts(chatId: Long): SharedMediaCounts = SharedMediaCounts(
        photoVideo = count(chatId, SearchMessagesFilterPhotoAndVideo),
        files = count(chatId, SearchMessagesFilterDocument),
        music = count(chatId, SearchMessagesFilterAudio),
        links = count(chatId, SearchMessagesFilterUrl),
    )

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
        val bounded = limit.coerceIn(1, 100)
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
        val messages = found.messages.orEmpty().filterNotNull()
        val items = messages.map { message -> sharedMediaItem(chatId, kind, message) }
        val next = found.nextFromMessageId
        return SharedMediaPage(
            items = items,
            nextFromMessageId = next,
            totalCount = found.totalCount,
            hasMore = messages.isNotEmpty() && next != 0L && next != fromMessageId,
        )
    }

    private fun filterFor(kind: SharedMediaKind): SearchMessagesFilter = when (kind) {
        SharedMediaKind.PhotoVideo -> SearchMessagesFilterPhotoAndVideo
        SharedMediaKind.Files -> SearchMessagesFilterDocument
        SharedMediaKind.Music -> SearchMessagesFilterAudio
        SharedMediaKind.Links -> SearchMessagesFilterUrl
    }

    private fun sharedMediaItem(chatId: Long, kind: SharedMediaKind, message: Message): SharedMediaItem {
        val media = scopeMedia(chatId, message)
        return when (kind) {
            SharedMediaKind.PhotoVideo -> {
                val label = when (message.content) {
                    is MessagePhoto -> "Photo"
                    is MessageVideo -> "Video"
                    else -> "Media"
                }
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = message.chatBody().ifBlank { label },
                    text = message.chatBody(),
                    subtitle = label,
                    dateSeconds = message.date,
                    media = media,
                )
            }
            SharedMediaKind.Files -> {
                val document = (message.content as? MessageDocument)?.document
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = document?.fileName.orEmpty().ifBlank { "File" },
                    text = message.chatBody(),
                    subtitle = document?.document?.let { formatBytes(maxOf(it.size, it.expectedSize)) }.orEmpty(),
                    dateSeconds = message.date,
                    media = media,
                )
            }
            SharedMediaKind.Music -> {
                val audio = (message.content as? MessageAudio)?.audio
                val performer = audio?.performer.orEmpty()
                val duration = audio?.duration?.takeIf { it > 0 }?.let(::formatDuration).orEmpty()
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = audio?.title.orEmpty().ifBlank { audio?.fileName.orEmpty().ifBlank { "Audio" } },
                    text = message.chatBody(),
                    subtitle = listOf(performer, duration).filter { it.isNotBlank() }.joinToString(" · "),
                    dateSeconds = message.date,
                    media = media,
                )
            }
            SharedMediaKind.Links -> {
                val url = extractUrl(message)
                SharedMediaItem(
                    messageId = message.id,
                    kind = kind,
                    title = url ?: message.chatBody().take(80),
                    text = message.chatBody(),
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
                is TextEntityTypeTextUrl -> if (type.url.isNotBlank()) return type.url
                is TextEntityTypeUrl -> {
                    val end = (entity.offset + entity.length).coerceAtMost(text.length)
                    if (entity.offset in 0 until end) return text.substring(entity.offset, end)
                }
                else -> Unit
            }
        }
        return URL_PATTERN.find(text)?.value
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

    private fun ChatPhoto?.largestFile(): File? = this?.sizes.orEmpty()
        .filter { it.photo.id > 0 }
        .maxByOrNull { it.width.toLong() * it.height }
        ?.photo

    private fun formatBytes(bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    private fun formatDuration(seconds: Int): String = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"

    private companion object {
        const val PREVIEW_MEMBERS = 10
        val URL_PATTERN = Regex("https?://[^\\s]+")
    }
}
