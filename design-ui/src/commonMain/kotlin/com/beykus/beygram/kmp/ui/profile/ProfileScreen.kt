package com.beykus.beygram.kmp.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.UiChatMedia
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.WorkspaceAvatar
import com.beykus.beygram.kmp.ui.workspacePalette
import kotlinx.coroutines.flow.collect

enum class UiProfileKind { Person, Bot, Group, Channel, Secret }

/** Tabs of shared media. */
enum class UiSharedMediaTab(val label: String) {
    Media("Media"),
    Files("Files"),
    Music("Music"),
    Links("Links"),
}

data class UiProfileMember(
    val id: Long,
    val name: String,
    val username: String = "",
    val role: String = "",
    val online: Boolean = false,
    val isBot: Boolean = false,
    val avatar: UiMediaRef? = null,
)

data class UiSharedMediaItem(
    val messageId: Long,
    val title: String,
    val subtitle: String = "",
    val text: String = "",
    val media: UiChatMedia? = null,
    val url: String? = null,
    val isAudio: Boolean = false,
    val dateSeconds: Int = 0,
)

data class UiSharedMediaTabState(
    val items: List<UiSharedMediaItem> = emptyList(),
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val hasMore: Boolean = false,
    val error: String? = null,
)

data class UiProfile(
    val chatId: Long,
    val title: String,
    val kind: UiProfileKind = UiProfileKind.Person,
    val subtitle: String = "",
    val avatar: UiMediaRef? = null,
    val username: String = "",
    val bio: String = "",
    val memberCount: Int? = null,
    val administratorCount: Int? = null,
    val verified: Boolean = false,
    val canListMembers: Boolean = false,
    val members: List<UiProfileMember> = emptyList(),
    val counts: Map<UiSharedMediaTab, Int> = emptyMap(),
)

/**
 * Isolated profile screen with shared media tabs.
 * Open it from the chat header: pass the loaded [UiProfile] and the state of the selected tab.
 */
@Composable
fun ProfileScreen(
    profile: UiProfile,
    selectedTab: UiSharedMediaTab = UiSharedMediaTab.Media,
    tabState: UiSharedMediaTabState = UiSharedMediaTabState(),
    onBack: () -> Unit = {},
    onTabSelected: (UiSharedMediaTab) -> Unit = {},
    onLoadMore: () -> Unit = {},
    onMemberClick: (UiProfileMember) -> Unit = {},
    onItemClick: (UiSharedMediaItem) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    Column(modifier.fillMaxSize().background(p.background)) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack) { Text("Back", color = p.accent) }
            Text(
                "Profile",
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = p.text,
            )
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 16.dp),
        ) {
            item(key = "header") { ProfileHeader(profile, onMemberClick) }
            item(key = "tabs") {
                SharedMediaTabs(profile.counts, selectedTab, onTabSelected)
            }
            when (selectedTab) {
                UiSharedMediaTab.Media -> {
                    if (tabState.items.isNotEmpty()) {
                        item(key = "media-grid") {
                            Column(Modifier.padding(horizontal = 12.dp)) {
                                val rows = tabState.items.chunked(3)
                                rows.forEach { row ->
                                    Row(
                                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        row.forEach { item ->
                                            Box(Modifier.weight(1f)) {
                                                SharedMediaPhotoCell(item, p.surface, onItemClick)
                                            }
                                        }
                                        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            }
                        }
                    }
                }
                else -> items(tabState.items, key = { it.messageId }) { item ->
                    when (selectedTab) {
                        UiSharedMediaTab.Files, UiSharedMediaTab.Music, UiSharedMediaTab.Links ->
                            SharedMediaListRow(item, selectedTab, onItemClick)
                        else -> Unit
                    }
                }
            }
            item(key = "status") {
                SharedMediaFooter(tabState, selectedTab, onLoadMore)
            }
        }
    }
}

@Composable
private fun ProfileHeader(profile: UiProfile, onMemberClick: (UiProfileMember) -> Unit) {
    val p = workspacePalette.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        WorkspaceAvatar(profile.title, profile.avatar, 96.dp)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                profile.title,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = p.text,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (profile.verified) {
                Spacer(Modifier.width(6.dp))
                Text("✓", color = p.accent, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (profile.subtitle.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(profile.subtitle, color = p.muted, style = MaterialTheme.typography.bodyMedium)
        }
        val stats = buildList {
            profile.memberCount?.let { add("$it members") }
            profile.administratorCount?.takeIf { it > 0 }?.let { add("$it admins") }
        }
        if (stats.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(stats.joinToString(" · "), color = p.muted, style = MaterialTheme.typography.bodySmall)
        }
        if (profile.username.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text("@" + profile.username.removePrefix("@"), color = p.accent, style = MaterialTheme.typography.bodyMedium)
        }
        if (profile.bio.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                profile.bio,
                modifier = Modifier.fillMaxWidth(),
                color = p.text,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val isGroup = profile.kind == UiProfileKind.Group || profile.kind == UiProfileKind.Channel
        if (isGroup && profile.members.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text(
                "Members",
                modifier = Modifier.fillMaxWidth(),
                color = p.muted,
                style = MaterialTheme.typography.labelLarge,
            )
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                profile.members.forEach { member ->
                    Column(
                        Modifier.width(68.dp).clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button) { onMemberClick(member) }
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box {
                            WorkspaceAvatar(member.name, member.avatar, 44.dp)
                            if (member.online) {
                                Box(
                                    Modifier.align(Alignment.BottomEnd).size(11.dp)
                                        .clip(CircleShape).background(p.accent),
                                )
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            member.name,
                            color = p.text,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (member.role.isNotBlank()) {
                            Text(
                                member.role,
                                color = p.muted,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun SharedMediaTabs(
    counts: Map<UiSharedMediaTab, Int>,
    selected: UiSharedMediaTab,
    onSelected: (UiSharedMediaTab) -> Unit,
) {
    val p = workspacePalette.current
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        UiSharedMediaTab.entries.forEach { tab ->
            val active = tab == selected
            val count = counts[tab]
            val label = if (count != null) "${tab.label} · $count" else tab.label
            Box(
                Modifier
                    .clip(RoundedCornerShape(14.dp))
                    .background(if (active) p.selection else p.soft)
                    .clickable(role = Role.Tab) { onSelected(tab) }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Text(
                    label,
                    color = if (active) p.accentInk else p.muted,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun SharedMediaPhotoCell(
    item: UiSharedMediaItem,
    surface: androidx.compose.ui.graphics.Color,
    onItemClick: (UiSharedMediaItem) -> Unit,
) {
    val p = workspacePalette.current
    val ref = item.media?.thumbnail ?: item.media?.file
    val loader = LocalChatMediaLoader.current
    val bitmap = key(ref, loader) {
        produceState<UiMediaState?>(null) {
            if (ref != null && ref.allowed && loader != null) {
                loader.load(ref).collect { value = it }
            }
        }.value
    }.let { (it as? UiMediaState.Cached)?.image }
    Box(
        Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(surface)
            .clickable(role = Role.Button) { onItemClick(item) },
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = item.title,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
        } else {
            Text("Photo", color = p.muted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun SharedMediaListRow(
    item: UiSharedMediaItem,
    tab: UiSharedMediaTab,
    onItemClick: (UiSharedMediaItem) -> Unit,
) {
    val p = workspacePalette.current
    val lead = when (tab) {
        UiSharedMediaTab.Music -> "♫"
        UiSharedMediaTab.Links -> "🔗"
        else -> "📄"
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onItemClick(item) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(p.selection),
            contentAlignment = Alignment.Center,
        ) {
            Text(lead, color = p.accentInk, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                item.title,
                color = p.text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Text(
                    item.subtitle,
                    color = p.muted,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SharedMediaFooter(
    state: UiSharedMediaTabState,
    tab: UiSharedMediaTab,
    onLoadMore: () -> Unit,
) {
    val p = workspacePalette.current
    Column(
        Modifier.fillMaxWidth().padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        when {
            state.error != null -> {
                Text(state.error, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onLoadMore) { Text("Retry", color = p.accent) }
            }
            state.loading || state.loadingMore -> {
                CircularProgressIndicator(Modifier.size(24.dp), color = p.accent)
            }
            state.items.isEmpty() -> {
                Text("Nothing here yet", color = p.muted, style = MaterialTheme.typography.bodyMedium)
            }
            state.hasMore -> {
                TextButton(onClick = onLoadMore) { Text("Load more", color = p.accent) }
            }
        }
    }
}
