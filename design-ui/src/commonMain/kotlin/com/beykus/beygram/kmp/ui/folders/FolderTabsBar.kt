package com.beykus.beygram.kmp.ui.folders

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.BeyGramStyle
import com.beykus.beygram.kmp.ui.LocalCompactChatList
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspacePalette
import com.beykus.beygram.kmp.ui.workspaceStyle

@Immutable
data class UiChatFolderTab(
    val id: Int?,
    val title: String,
    val unreadCount: Int? = null,
    val isMain: Boolean = id == null,
)

@Immutable
data class UiFolderTabLabels(
    val allChats: String,
    val unread: (Int) -> String,
) {
    companion object {
        val English = UiFolderTabLabels(
            allChats = "All chats",
            unread = { "$it unread" },
        )
        val Russian = UiFolderTabLabels(
            allChats = "Все",
            unread = { "Непрочитанных: $it" },
        )
    }
}

/**
 * Isolated horizontal folder tab bar ready to be mounted above the chat list in [ChatWorkspace].
 * [selectedFolderId] == null selects the Main ("All") chat list; a non-null id selects that server folder.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderTabsBar(
    tabs: List<UiChatFolderTab>,
    selectedFolderId: Int?,
    onSelectFolder: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    labels: UiFolderTabLabels = UiFolderTabLabels.Russian,
    onLongPressFolder: ((Int?) -> Unit)? = null,
) {
    if (tabs.isEmpty()) return
    val p = workspacePalette.current
    val geometry = com.beykus.beygram.kmp.ui.workspaceGeometry()
    val isGlass = workspaceStyle.current == BeyGramStyle.LiquidGlass
    val compact = LocalCompactChatList.current
    val listState = rememberLazyListState()
    val selectedIndex = tabs.indexOfFirst { it.id == selectedFolderId }.takeIf { it >= 0 } ?: 0

    LaunchedEffect(selectedIndex, tabs.size) {
        if (selectedIndex in tabs.indices) {
            val info = listState.layoutInfo
            val visible = info.visibleItemsInfo.firstOrNull { it.index == selectedIndex }
            val fullyVisible = visible != null &&
                visible.offset >= info.viewportStartOffset &&
                visible.offset + visible.size <= info.viewportEndOffset
            if (!fullyVisible) {
                listState.animateScrollToItem(selectedIndex)
            }
        }
    }

    LazyRow(
        modifier = if (compact) modifier.fillMaxWidth().testTag("compactFolderTabs") else modifier.fillMaxWidth().workspaceBar(),
        state = listState,
        contentPadding = if (compact) PaddingValues(horizontal = 20.dp, vertical = 4.dp) else PaddingValues(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        itemsIndexed(
            items = tabs,
            key = { _, tab -> tab.id?.let { "folder_$it" } ?: "folder_main" },
        ) { _, tab ->
            val active = tab.id == selectedFolderId
            val displayTitle = if (tab.isMain && tab.title.isBlank()) labels.allChats else tab.title
            val unread = tab.unreadCount?.takeIf { it > 0 }
            if (compact) {
                val title = if (tab.isMain && labels === UiFolderTabLabels.Russian && displayTitle == labels.allChats) "Все чаты" else displayTitle
                CompactFolderTab(title, tab.id, unread, active, labels, onSelectFolder, onLongPressFolder)
                return@itemsIndexed
            }
            val chipShape = RoundedCornerShape(if (geometry.classic) 6.dp else geometry.buttonRadius)
            val containerColor = when {
                active && isGlass -> p.selection
                active -> p.accent
                isGlass -> p.soft.copy(alpha = 0.7f)
                else -> p.soft
            }
            val textColor = when {
                active && isGlass -> p.accentInk
                active -> p.onAccent
                else -> p.text
            }
            val badgeBg = when {
                active && isGlass -> p.accent
                active -> p.onAccent.copy(alpha = 0.22f)
                else -> p.accent
            }
            val badgeText = when {
                active && isGlass -> p.onAccent
                active -> p.onAccent
                else -> p.onAccent
            }
            val accessibilitySummary = if (unread != null) {
                "$displayTitle, ${labels.unread(unread)}"
            } else {
                displayTitle
            }

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clip(chipShape)
                    .combinedClickable(
                        role = Role.Tab,
                        onClick = { onSelectFolder(tab.id) },
                        onLongClickLabel = if (onLongPressFolder != null) "Управление папками" else null,
                        onLongClick = onLongPressFolder?.let { handler -> { handler(tab.id) } },
                    )
                    .semantics {
                        selected = active
                        if (unread != null) stateDescription = labels.unread(unread)
                    },
            ) {
                Row(
                    modifier = Modifier
                        .background(containerColor, chipShape)
                        .padding(horizontal = 14.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = displayTitle,
                        color = textColor,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (unread != null) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (unread > 99) "99+" else unread.toString(),
                            color = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .background(badgeBg, CircleShape)
                                .padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                Box(
                    Modifier
                        .padding(top = 2.dp)
                        .height(2.dp)
                        .width(if (active) 24.dp else 0.dp)
                        .background(if (active) p.accent else Color.Transparent, CircleShape)
                )
            }
        }
    }
}


/** 0.0.9.0 ServerFolderChip, Material3FolderChip and DesignPresets, mapped only to
 * the three existing KMP styles. Count is the authoritative nullable server value. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactFolderTab(
    title: String, id: Int?, unread: Int?, active: Boolean, labels: UiFolderTabLabels,
    select: (Int?) -> Unit, longPress: ((Int?) -> Unit)?,
) {
    val p = workspacePalette.current
    val g = com.beykus.beygram.kmp.ui.workspaceGeometry()
    val classic = g.classic
    val material = g.tonal
    val shape = RoundedCornerShape(if (classic) 2.dp else if (material) 8.dp else 14.dp)
    val fill = when {
        classic -> p.soft
        active -> p.selection
        material -> Color.Transparent
        else -> p.text.copy(alpha = .08f)
    }
    val ink = when {
        active -> p.accentInk
        material -> p.muted
        else -> p.text
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.heightIn(min = 48.dp)
                .clip(shape).combinedClickable(
                    role = Role.Tab, onClick = { select(id) },
                    onLongClickLabel = if (longPress != null) "Управление папками" else null,
                    onLongClick = longPress?.let { handler -> { handler(id) } },
                )
                .semantics {
                    selected = active
                    if (unread != null) stateDescription = labels.unread(unread)
                }
                .testTag("compactFolderTab-${id ?: "main"}"),
            contentAlignment = Alignment.Center,
        ) {
            Row(
                Modifier.heightIn(min = if (material) 32.dp else 48.dp)
                    .clip(shape).background(fill)
                    .then(if (material && !active) Modifier.border(1.dp, p.line, shape) else Modifier)
                    .padding(start = if (material && active) 8.dp else 14.dp, end = if (material) 16.dp else 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (material && active) {
                    DesktopGlyphIcon(DesktopGlyph.Check, ink, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    title, Modifier.widthIn(max = 144.dp),
                    color = ink, fontSize = 14.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (unread != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        unread.toString(), color = if (active) p.accentInk else p.accent,
                        fontSize = if (material) 14.sp else 12.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        modifier = Modifier.testTag("compactFolderUnread-${id ?: "main"}"),
                    )
                }
            }
        }
        // Only Material 2's selection is a literal rule, with an invariant
        // height so selecting a folder never shifts the list.
        if (classic) Box(
            Modifier.padding(top = 2.dp).height(2.dp).width(if (active) 28.dp else 0.dp)
                .background(if (active) p.accent else Color.Transparent)
        )
    }
}
