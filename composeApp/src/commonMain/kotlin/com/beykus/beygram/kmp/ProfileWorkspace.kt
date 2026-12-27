package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.profiles.ProfileInfo
import com.beykus.beygram.kmp.profiles.ProfileKind
import com.beykus.beygram.kmp.profiles.ProfileMember
import com.beykus.beygram.kmp.profiles.ProfileMemberRole
import com.beykus.beygram.kmp.profiles.ProfilePresence
import com.beykus.beygram.kmp.profiles.SharedMediaCounts
import com.beykus.beygram.kmp.profiles.SharedMediaItem
import com.beykus.beygram.kmp.profiles.SharedMediaKind
import com.beykus.beygram.kmp.profiles.SharedMediaPage
import com.beykus.beygram.kmp.ui.profile.UiProfile
import com.beykus.beygram.kmp.ui.profile.UiProfileKind
import com.beykus.beygram.kmp.ui.profile.UiProfileMember
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaItem
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTab
import com.beykus.beygram.kmp.ui.profile.UiSharedMediaTabState

/** Maps gateway profile models to design-ui models. */
fun ProfileInfo.toUiProfile(): UiProfile = UiProfile(
    chatId = chatId,
    title = title,
    kind = when (kind) {
        ProfileKind.Person -> UiProfileKind.Person
        ProfileKind.Bot -> UiProfileKind.Bot
        ProfileKind.Group -> UiProfileKind.Group
        ProfileKind.Channel -> UiProfileKind.Channel
        ProfileKind.Secret -> UiProfileKind.Secret
    },
    subtitle = subtitle(),
    avatar = avatar?.workspaceRef(),
    username = username,
    bio = bio,
    memberCount = memberCount,
    administratorCount = administratorCount,
    verified = isVerified,
    canListMembers = canListMembers,
    members = members.map { it.toUiMember() },
    counts = emptyMap(),
    phone = phone,
)

private fun ProfileInfo.subtitle(): String = when (kind) {
    ProfileKind.Person, ProfileKind.Bot, ProfileKind.Secret -> status?.toLabel().orEmpty()
    ProfileKind.Group, ProfileKind.Channel -> ""
}

fun ProfilePresence.toLabel(): String = when (this) {
    ProfilePresence.Bot -> "Бот"
    ProfilePresence.DeletedAccount -> "Удалённый аккаунт"
    ProfilePresence.Online -> "В сети"
    is ProfilePresence.LastSeen -> "Был(а) недавно"
    ProfilePresence.Recently -> "Был(а) недавно"
    ProfilePresence.LastWeek -> "Был(а) на прошлой неделе"
    ProfilePresence.LastMonth -> "Был(а) в прошлом месяце"
    ProfilePresence.LongAgo -> "Был(а) давно"
}

fun ProfileMember.toUiMember(): UiProfileMember = UiProfileMember(
    id = userId,
    name = name,
    username = username,
    role = when (role) {
        ProfileMemberRole.Owner -> "Владелец"
        ProfileMemberRole.Admin -> "Администратор"
        ProfileMemberRole.Member -> ""
    },
    online = online,
    isBot = isBot,
    avatar = avatar?.workspaceRef(),
)

fun SharedMediaCounts.toUiCounts(): Map<UiSharedMediaTab, Int> = buildMap {
    photoVideo?.let { put(UiSharedMediaTab.Media, it) }
    files?.let { put(UiSharedMediaTab.Files, it) }
    music?.let { put(UiSharedMediaTab.Music, it) }
    links?.let { put(UiSharedMediaTab.Links, it) }
}

fun SharedMediaKind.toUiTab(): UiSharedMediaTab = when (this) {
    SharedMediaKind.PhotoVideo -> UiSharedMediaTab.Media
    SharedMediaKind.Files -> UiSharedMediaTab.Files
    SharedMediaKind.Music -> UiSharedMediaTab.Music
    SharedMediaKind.Links -> UiSharedMediaTab.Links
}

fun UiSharedMediaTab.toSharedMediaKind(): SharedMediaKind = when (this) {
    UiSharedMediaTab.Media -> SharedMediaKind.PhotoVideo
    UiSharedMediaTab.Files -> SharedMediaKind.Files
    UiSharedMediaTab.Music -> SharedMediaKind.Music
    UiSharedMediaTab.Links -> SharedMediaKind.Links
}

fun SharedMediaItem.toUiItem(): UiSharedMediaItem = UiSharedMediaItem(
    messageId = messageId,
    title = title,
    subtitle = subtitle,
    text = text,
    media = media?.workspaceMedia(),
    url = url,
    isAudio = kind == SharedMediaKind.Music,
    dateSeconds = dateSeconds,
    previewVersion = previewVersion,
)

/**
 * Appends one loaded page to the current tab state and keeps the next-page cursor in [hasMore].
 * Put [nextFromMessageId] in your screen state to request the next page with [ProfileGateway.sharedMedia].
 */
fun SharedMediaPage.appendTo(current: UiSharedMediaTabState): UiSharedMediaTabState = current.copy(
    items = (current.items + items.map { it.toUiItem() }).distinctBy { it.messageId },
    loading = false,
    loadingMore = false,
    hasMore = hasMore,
    error = null,
)
