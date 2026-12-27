package com.beykus.beygram.kmp.profiles

import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.ChatMediaSummary

enum class ProfileKind { Person, Bot, Group, Channel, Secret }

/** Presence of a user, as TDLib reports it. */
sealed interface ProfilePresence {
    data object Bot : ProfilePresence
    data object DeletedAccount : ProfilePresence
    data object Online : ProfilePresence
    data class LastSeen(val wasOnlineSeconds: Long) : ProfilePresence
    data object Recently : ProfilePresence
    data object LastWeek : ProfilePresence
    data object LastMonth : ProfilePresence
    data object LongAgo : ProfilePresence
}

enum class ProfileMemberRole { Owner, Admin, Member }

data class ProfileMember(
    val userId: Long,
    val name: String,
    val username: String = "",
    val role: ProfileMemberRole = ProfileMemberRole.Member,
    val online: Boolean = false,
    val isBot: Boolean = false,
    val avatar: ChatMediaRef? = null,
)

data class ProfileInfo(
    val chatId: Long,
    val title: String,
    val kind: ProfileKind = ProfileKind.Person,
    val avatar: ChatMediaRef? = null,
    val firstName: String = "",
    val lastName: String = "",
    val username: String = "",
    val usernames: List<String> = emptyList(),
    val bio: String = "",
    val status: ProfilePresence? = null,
    val memberCount: Int? = null,
    val administratorCount: Int? = null,
    val canListMembers: Boolean = false,
    val members: List<ProfileMember> = emptyList(),
    val isVerified: Boolean = false,
    val isSelf: Boolean = false,
    val phone: String = "",
)

/** Shared media tabs of a profile or a chat. */
enum class SharedMediaKind { PhotoVideo, Files, Music, Links }

data class SharedMediaCounts(
    val photoVideo: Int? = null,
    val files: Int? = null,
    val music: Int? = null,
    val links: Int? = null,
)

data class SharedMediaItem(
    val messageId: Long,
    val kind: SharedMediaKind,
    val title: String,
    val text: String = "",
    val subtitle: String = "",
    val dateSeconds: Int = 0,
    val media: ChatMediaSummary? = null,
    val url: String? = null,
    val previewVersion: Long = 0L,
)

data class SharedMediaPage(
    val items: List<SharedMediaItem> = emptyList(),
    val nextFromMessageId: Long = 0L,
    val totalCount: Int = 0,
    val hasMore: Boolean = false,
)

/**
 * Profile and shared media data for the profile screen.
 * Everything here comes from TDLib; raw TDLib objects stay inside the adapter.
 */
interface ProfileGateway {
    /** Loads the signed-in user's own profile (TDLib getMe). */
    suspend fun selfProfile(): ProfileInfo? = null

    /** Loads user, basic group or supergroup profile with full info and a member preview for groups. */
    suspend fun chatProfile(chatId: Long): ProfileInfo

    /** Loads one page of group or channel members. Returns an empty list when TDLib hides members. */
    suspend fun loadMembers(chatId: Long, offset: Int, limit: Int): List<ProfileMember>

    /** Number of messages in each shared media tab. A failed count is null. */
    suspend fun sharedMediaCounts(chatId: Long): SharedMediaCounts

    /** Searches messages of one shared media kind, newest first. */
    suspend fun sharedMedia(
        chatId: Long,
        kind: SharedMediaKind,
        fromMessageId: Long = 0L,
        limit: Int = 30,
    ): SharedMediaPage

    /** Mutes or unmutes notifications for [chatId] through TDLib. */
    suspend fun setMuted(chatId: Long, muted: Boolean): Result<Unit> =
        Result.failure(UnsupportedOperationException("Mute unavailable"))
}
