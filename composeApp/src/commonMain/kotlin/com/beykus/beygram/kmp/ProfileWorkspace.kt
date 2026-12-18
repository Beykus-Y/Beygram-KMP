package com.beykus.beygram.kmp

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.beykus.beygram.kmp.profiles.ProfileGateway
import com.beykus.beygram.kmp.profiles.ProfileInfo
import com.beykus.beygram.kmp.ui.profile.ProfileScreen
import com.beykus.beygram.kmp.ui.profile.verifiedProfileHttps
import kotlinx.coroutines.CancellationException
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
)

private fun ProfileInfo.subtitle(): String = when (kind) {
    ProfileKind.Person, ProfileKind.Bot, ProfileKind.Secret -> status?.toLabel().orEmpty()
    ProfileKind.Group, ProfileKind.Channel -> ""
}

fun ProfilePresence.toLabel(): String = when (this) {
    ProfilePresence.Bot -> "Bot"
    ProfilePresence.DeletedAccount -> "Deleted account"
    ProfilePresence.Online -> "Online"
    is ProfilePresence.LastSeen -> "Last seen recently"
    ProfilePresence.Recently -> "Last seen recently"
    ProfilePresence.LastWeek -> "Last seen last week"
    ProfilePresence.LastMonth -> "Last seen last month"
    ProfilePresence.LongAgo -> "Last seen a long time ago"
}

fun ProfileMember.toUiMember(): UiProfileMember = UiProfileMember(
    id = userId,
    name = name,
    username = username,
    role = when (role) {
        ProfileMemberRole.Owner -> "Owner"
        ProfileMemberRole.Admin -> "Admin"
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
    url = url,
    isAudio = kind == SharedMediaKind.Music,
    dateSeconds = dateSeconds,
)

/**
 * Appends one loaded page to the current tab state and keeps the next-page cursor in [hasMore].
 * Put [nextFromMessageId] in your screen state to request the next page with [ProfileGateway.sharedMedia].
 */
fun SharedMediaPage.appendTo(current: UiSharedMediaTabState): UiSharedMediaTabState = current.copy(
    items = (current.items + items.map { it.toUiItem() }).distinctBy { it.messageId }.take(200),
    loading = false,
    loadingMore = false,
    hasMore = hasMore,
    error = null,
)

/** Mount only for the currently visible profile and dispose on Back/logout. */
@Composable
fun ScopedProfileWorkspace(
    gateway: ProfileGateway,
    chatId: Long,
    onBack: () -> Unit,
    onOpenOriginalMessage: ((Long, Long) -> Unit)? = null,
    onOpenHttpsLink: ((String) -> Unit)? = null,
) {
    val versions = remember(gateway, chatId) { gateway.revision(chatId) }
    val version by versions.collectAsState(remember(gateway, chatId) { gateway.currentRevision(chatId) })
    key(gateway, chatId, version) {
        var profile by remember { mutableStateOf<UiProfile?>(null) }
        var unavailable by remember { mutableStateOf(false) }
        var tab by remember { mutableStateOf(UiSharedMediaTab.Media) }
        fun isCurrent() = gateway.currentRevision(chatId) == version
        LaunchedEffect(gateway, chatId) {
            profile = try {
                gateway.chatProfile(chatId).toUiProfile().takeIf { isCurrent() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unavailable = true
                null
            }
        }
        val visible = profile
        if (visible == null) {
            androidx.compose.foundation.layout.Column {
                androidx.compose.material3.TextButton(onClick = onBack) { Text("Back") }
                Text(if (unavailable) "Profile unavailable" else "Loading profile…")
            }
        } else key(tab) {
            var page by remember { mutableStateOf(UiSharedMediaTabState(loading = true)) }
            var cursor by remember { mutableStateOf(0L) }
            var pages by remember { mutableIntStateOf(0) }
            var request by remember { mutableIntStateOf(0) }
            LaunchedEffect(request) {
                page = page.copy(loading = pages == 0, loadingMore = pages > 0, error = null)
                try {
                    val response = gateway.sharedMedia(chatId, tab.toSharedMediaKind(), cursor)
                    if (isCurrent()) {
                        pages += 1
                        cursor = response.nextFromMessageId
                        page = response.appendTo(page).let {
                            it.copy(hasMore = it.hasMore && pages < 8 && it.items.size < 200)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isCurrent()) page = page.copy(
                        loading = false, loadingMore = false,
                        error = "Shared items are unavailable. Try again.",
                    )
                }
            }
            ProfileScreen(
                visible, tab, page, onBack, { tab = it },
                onLoadMore = {
                    if (isCurrent() && !page.loading && !page.loadingMore) {
                        page = page.copy(loadingMore = true, error = null)
                        request += 1
                    }
                },
                onItemClick = onOpenOriginalMessage?.let { open ->
                    { item -> if (isCurrent() && page.items.any { it == item }) open(chatId, item.messageId) }
                },
                onOpenHttpsLink = onOpenHttpsLink?.let { open ->
                    { target -> if (isCurrent() && page.items.any { verifiedProfileHttps(it.url) == target }) open(target) }
                },
            )
        }
    }
}
