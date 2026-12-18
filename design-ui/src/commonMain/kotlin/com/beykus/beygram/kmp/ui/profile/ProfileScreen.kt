package com.beykus.beygram.kmp.ui.profile

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.UiChatMedia
import com.beykus.beygram.kmp.ui.UiMediaRef
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.WorkspaceAvatar
import com.beykus.beygram.kmp.ui.workspaceBar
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

private data class ProfileInfoRowData(
    val label: String,
    val value: String,
    val accent: Boolean = false,
)

/**
 * Profile screen styled after Android BeyGram: collapsing toolbar, quick action bar
 * (Call / Search / Mute / Notifications), grouped info cards, members strip, and shared media grid/cards.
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
    muted: Boolean = false,
    onCall: (() -> Unit)? = null,
    onSearch: (() -> Unit)? = null,
    onToggleMute: (() -> Unit)? = null,
    onNotifications: (() -> Unit)? = null,
    statusBanner: String? = null,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val listState = rememberLazyListState()
    val scrolled by remember {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 140 }
    }
    var fullPhotoRef by remember(profile.chatId) { mutableStateOf<UiMediaRef?>(null) }

    Column(modifier.fillMaxSize().background(p.background)) {
        ProfileToolbar(
            profile = profile,
            compact = scrolled,
            onBack = onBack,
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(bottom = 28.dp),
        ) {
            item(key = "header") {
                ProfileHeroHeader(
                    profile = profile,
                    onAvatarClick = {
                        if (profile.avatar?.allowed == true) fullPhotoRef = profile.avatar
                    },
                )
            }

            if (onCall != null || onSearch != null || onToggleMute != null || onNotifications != null) {
                item(key = "actions") {
                    ProfileQuickActionsBar(
                        muted = muted,
                        onCall = onCall,
                        onSearch = onSearch,
                        onToggleMute = onToggleMute,
                        onNotifications = onNotifications,
                    )
                }
            }

            if (!statusBanner.isNullOrBlank()) {
                item(key = "status-banner") {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(p.soft)
                            .border(1.dp, p.line, RoundedCornerShape(14.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Text(statusBanner, color = p.text, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }

            val infoRows = buildProfileInfoRows(profile)
            if (infoRows.isNotEmpty()) {
                item(key = "info-card") {
                    ProfileInfoCard(infoRows)
                }
            }

            val isGroup = profile.kind == UiProfileKind.Group || profile.kind == UiProfileKind.Channel
            if (isGroup && profile.members.isNotEmpty()) {
                item(key = "members-card") {
                    ProfileMembersCard(profile.members, onMemberClick)
                }
            }

            item(key = "tabs") {
                Spacer(Modifier.height(6.dp))
                SharedMediaTabs(profile.counts, selectedTab, onTabSelected)
            }

            when (selectedTab) {
                UiSharedMediaTab.Media -> {
                    if (tabState.items.isNotEmpty()) {
                        item(key = "media-grid") {
                            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                                val columns = (maxWidth / 124.dp).toInt().coerceIn(3, 6)
                                val rows = tabState.items.chunked(columns)
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    rows.forEach { row ->
                                        Row(
                                            Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            row.forEach { item ->
                                                Box(Modifier.weight(1f)) {
                                                    SharedMediaPhotoCell(
                                                        item = item,
                                                        surface = p.surface,
                                                        onItemClick = { clicked ->
                                                            val photoRef = clicked.media?.file ?: clicked.media?.thumbnail
                                                            if (photoRef?.allowed == true) fullPhotoRef = photoRef
                                                            else onItemClick(clicked)
                                                        },
                                                    )
                                                }
                                            }
                                            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                UiSharedMediaTab.Files, UiSharedMediaTab.Music, UiSharedMediaTab.Links -> {
                    if (tabState.items.isNotEmpty()) {
                        item(key = "media-list-card") {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 4.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(p.surface)
                                    .border(1.dp, p.line, RoundedCornerShape(20.dp))
                                    .padding(vertical = 4.dp),
                            ) {
                                tabState.items.forEachIndexed { index, item ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            color = p.line,
                                            modifier = Modifier.padding(start = 70.dp),
                                        )
                                    }
                                    SharedMediaListRow(item, selectedTab, onItemClick)
                                }
                            }
                        }
                    }
                }
            }

            item(key = "status") {
                SharedMediaFooter(tabState, onLoadMore)
            }
        }
    }

    fullPhotoRef?.let { ref ->
        ProfilePhotoDialog(ref = ref, title = profile.title, onDismiss = { fullPhotoRef = null })
    }
}

@Composable
private fun ProfileToolbar(
    profile: UiProfile,
    compact: Boolean,
    onBack: () -> Unit,
) {
    val p = workspacePalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .workspaceBar()
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        TextButton(onClick = onBack) { Text("← Back", color = p.accentInk) }
        Spacer(Modifier.width(4.dp))
        if (compact) {
            WorkspaceAvatar(profile.title, profile.avatar, 36.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    profile.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = p.text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (profile.subtitle.isNotBlank()) {
                    Text(
                        profile.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = p.muted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        } else {
            Text(
                "Profile",
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = p.text,
            )
        }
    }
}

@Composable
private fun ProfileHeroHeader(
    profile: UiProfile,
    onAvatarClick: () -> Unit,
) {
    val p = workspacePalette.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val avatarModifier = if (profile.avatar?.allowed == true) {
            Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onAvatarClick)
        } else {
            Modifier
        }
        Box(avatarModifier) {
            WorkspaceAvatar(profile.title, profile.avatar, 112.dp)
        }
        Spacer(Modifier.height(14.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(
                profile.title,
                style = MaterialTheme.typography.headlineSmall.copy(fontSize = 24.sp),
                fontWeight = FontWeight.Bold,
                color = p.text,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (profile.verified) {
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(p.selection)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text("✓", color = p.accentInk, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                }
            }
        }
        if (profile.subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                profile.subtitle,
                color = p.muted,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
        val stats = buildList {
            profile.memberCount?.let { add("$it members") }
            profile.administratorCount?.takeIf { it > 0 }?.let { add("$it admins") }
        }
        if (stats.isNotEmpty()) {
            Spacer(Modifier.height(4.dp))
            Text(
                stats.joinToString(" · "),
                color = p.muted,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun ProfileQuickActionsBar(
    muted: Boolean,
    onCall: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    onToggleMute: (() -> Unit)?,
    onNotifications: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onCall != null) {
            ProfileQuickActionTile(
                icon = "📞",
                label = "Call",
                active = false,
                onClick = onCall,
                modifier = Modifier.weight(1f),
            )
        }
        if (onSearch != null) {
            ProfileQuickActionTile(
                icon = "🔍",
                label = "Search",
                active = false,
                onClick = onSearch,
                modifier = Modifier.weight(1f),
            )
        }
        if (onToggleMute != null) {
            ProfileQuickActionTile(
                icon = if (muted) "🔕" else "🔔",
                label = if (muted) "Unmute" else "Mute",
                active = muted,
                onClick = onToggleMute,
                modifier = Modifier.weight(1f),
            )
        }
        if (onNotifications != null) {
            ProfileQuickActionTile(
                icon = "⚙",
                label = "Alerts",
                active = false,
                onClick = onNotifications,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun ProfileQuickActionTile(
    icon: String,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = modifier
            .heightIn(min = 66.dp)
            .clip(shape)
            .background(if (active) p.selection else p.surface)
            .border(1.dp, p.line, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(icon, fontSize = 18.sp)
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            color = if (active) p.accentInk else p.accentInk,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun buildProfileInfoRows(profile: UiProfile): List<ProfileInfoRowData> = buildList {
    if (profile.username.isNotBlank()) {
        add(ProfileInfoRowData("Username", "@" + profile.username.removePrefix("@"), accent = true))
    }
    if (profile.bio.isNotBlank()) {
        val label = if (profile.kind == UiProfileKind.Group || profile.kind == UiProfileKind.Channel) "Description" else "Bio"
        add(ProfileInfoRowData(label, profile.bio))
    }
    profile.memberCount?.let {
        val label = if (profile.kind == UiProfileKind.Channel) "Subscribers" else "Members"
        add(ProfileInfoRowData(label, it.toString()))
    }
    profile.administratorCount?.takeIf { it > 0 }?.let {
        add(ProfileInfoRowData("Administrators", it.toString()))
    }
    val typeLabel = when (profile.kind) {
        UiProfileKind.Person -> "Private chat"
        UiProfileKind.Bot -> "Bot"
        UiProfileKind.Group -> "Group"
        UiProfileKind.Channel -> "Channel"
        UiProfileKind.Secret -> "Secret chat"
    }
    add(ProfileInfoRowData("Chat type", typeLabel))
}

@Composable
private fun ProfileInfoCard(rows: List<ProfileInfoRowData>) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(shape)
            .background(p.surface)
            .border(1.dp, p.line, shape)
            .padding(vertical = 4.dp),
    ) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(color = p.line, modifier = Modifier.padding(start = 20.dp))
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
                Text(
                    row.label,
                    color = p.accentInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    row.value,
                    color = if (row.accent) p.accentInk else p.text,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                )
            }
        }
    }
}

@Composable
private fun ProfileMembersCard(
    members: List<UiProfileMember>,
    onMemberClick: (UiProfileMember) -> Unit,
) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(shape)
            .background(p.surface)
            .border(1.dp, p.line, shape)
            .padding(vertical = 12.dp),
    ) {
        Text(
            "Members",
            modifier = Modifier.padding(horizontal = 20.dp),
            color = p.accentInk,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            members.forEach { member ->
                Column(
                    Modifier
                        .width(72.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Button) { onMemberClick(member) }
                        .padding(vertical = 6.dp, horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        WorkspaceAvatar(member.name, member.avatar, 48.dp)
                        if (member.online) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .size(12.dp)
                                    .clip(CircleShape)
                                    .background(p.surface)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(p.accent),
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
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
}

@Composable
private fun SharedMediaTabs(
    counts: Map<UiSharedMediaTab, Int>,
    selected: UiSharedMediaTab,
    onSelected: (UiSharedMediaTab) -> Unit,
) {
    val p = workspacePalette.current
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        UiSharedMediaTab.entries.forEach { tab ->
            val active = tab == selected
            val count = counts[tab]
            val label = if (count != null) "${tab.label} · $count" else tab.label
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(if (active) p.selection else p.surface)
                    .border(1.dp, if (active) p.accent.copy(alpha = 0.35f) else p.line, CircleShape)
                    .clickable(role = Role.Tab) { onSelected(tab) }
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text(
                    label,
                    color = if (active) p.accentInk else p.muted,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
    Spacer(Modifier.height(4.dp))
}

@Composable
private fun SharedMediaPhotoCell(
    item: UiSharedMediaItem,
    surface: Color,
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
            .border(0.5.dp, p.line, RoundedCornerShape(10.dp))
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
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(p.selection),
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
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (item.subtitle.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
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
                TextButton(onClick = onLoadMore) { Text("Retry", color = p.accentInk) }
            }
            state.loading || state.loadingMore -> {
                CircularProgressIndicator(Modifier.size(24.dp), color = p.accent)
            }
            state.items.isEmpty() -> {
                Text("Nothing here yet", color = p.muted, style = MaterialTheme.typography.bodyMedium)
            }
            state.hasMore -> {
                TextButton(onClick = onLoadMore) { Text("Load more", color = p.accentInk) }
            }
        }
    }
}

@Composable
private fun ProfilePhotoDialog(
    ref: UiMediaRef,
    title: String,
    onDismiss: () -> Unit,
) {
    val loader = LocalChatMediaLoader.current
    var attempts by remember(ref) { mutableStateOf(1) }
    val state = key(ref, loader, attempts) {
        produceState<UiMediaState?>(null) {
            if (ref.allowed && loader != null) {
                loader.load(ref).collect { value = it }
            }
        }.value
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(Modifier.fillMaxSize().background(Color(0xFF141418)).windowInsetsPadding(WindowInsets.safeDrawing)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    color = Color.White,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                val image = (state as? UiMediaState.Cached)?.image
                if (image != null) {
                    Image(image, contentDescription = title, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            if (state == UiMediaState.Failed) "Could not load photo." else "Loading photo…",
                            color = Color.White,
                        )
                        if (state == UiMediaState.Failed) {
                            TextButton(onClick = { attempts++ }) { Text("Retry", color = Color.White) }
                        }
                    }
                }
            }
        }
    }
}
