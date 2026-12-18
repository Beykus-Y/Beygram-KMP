package com.beykus.beygram.kmp.ui.folders

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopMetrics
import com.beykus.beygram.kmp.ui.workspacePalette

internal fun folderRailGlyph(title: String, isMain: Boolean): DesktopGlyph {
    if (isMain) return DesktopGlyph.Chat
    val lower = title.lowercase()
    return when {
        "архив" in lower || "archive" in lower -> DesktopGlyph.Archive
        "личн" in lower || "personal" in lower || "микан" in lower -> DesktopGlyph.Saved
        "групп" in lower || "group" in lower || "team" in lower || "флуд" in lower || "flood" in lower -> DesktopGlyph.Users
        "канал" in lower || "channel" in lower || "новост" in lower || "news" in lower -> DesktopGlyph.Channel
        else -> DesktopGlyph.Folder
    }
}

/**
 * Vertical folder list of the 68dp desktop rail. Items are 56dp tall, show a 20dp icon with a
 * compact unread badge over its corner and a 3dp active bar at the left edge. The parent paints
 * the rail background and hosts the pinned top/bottom controls.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderRail(
    tabs: List<UiChatFolderTab>,
    selectedFolderId: Int?,
    onSelectFolder: (Int?) -> Unit,
    modifier: Modifier = Modifier,
    labels: UiFolderTabLabels = UiFolderTabLabels.English,
    onLongPressFolder: ((Int?) -> Unit)? = null,
) {
    if (tabs.isEmpty()) return
    val p = workspacePalette.current
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 4.dp, bottom = 4.dp),
    ) {
        items(
            items = tabs,
            key = { tab -> tab.id?.let { "rail_folder_$it" } ?: "rail_folder_main" },
        ) { tab ->
            val active = tab.id == selectedFolderId
            val displayTitle = if (tab.isMain && tab.title.isBlank()) labels.allChats else tab.title
            val unread = tab.unreadCount?.takeIf { it > 0 }
            val interaction = remember(tab.id) { MutableInteractionSource() }
            val hovered by interaction.collectIsHoveredAsState()
            val pressed by interaction.collectIsPressedAsState()
            val bg = when {
                active -> p.activeRow.copy(alpha = if (hovered) 0.86f else 1f)
                pressed -> p.line
                hovered -> p.hover
                else -> Color.Transparent
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(DesktopMetrics.railItemHeight)
                    .background(bg)
                    .hoverable(interaction)
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelectFolder(tab.id) },
                        onLongClick = onLongPressFolder?.let { handler -> { handler(tab.id) } },
                    )
                    .pointerHoverIcon(PointerIcon.Hand)
                    .semantics {
                        selected = active
                        if (unread != null) stateDescription = labels.unread(unread)
                    },
            ) {
                if (active) {
                    Box(
                        Modifier
                            .align(Alignment.CenterStart)
                            .width(3.dp)
                            .height(30.dp)
                            .background(p.accent),
                    )
                }
                Column(
                    Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(Modifier.size(30.dp)) {
                        DesktopGlyphIcon(
                            glyph = folderRailGlyph(tab.title, tab.isMain),
                            tint = when {
                                active -> p.accent
                                hovered -> p.text
                                else -> p.muted
                            },
                            modifier = Modifier.align(Alignment.Center).size(20.dp),
                            strokeScale = 1f,
                        )
                        if (unread != null) {
                            Text(
                                text = if (unread > 99) "99+" else unread.toString(),
                                color = p.onAccent,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .offset(x = 7.dp, y = (-3).dp)
                                    .height(16.dp)
                                    .widthIn(min = 16.dp)
                                    .clip(CircleShape)
                                    .background(p.accent)
                                    .padding(horizontal = 4.dp, vertical = 1.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = displayTitle,
                        color = when {
                            active -> p.accent
                            hovered -> p.text
                            else -> p.muted
                        },
                        fontSize = 10.sp,
                        lineHeight = 12.sp,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 3.dp),
                    )
                }
            }
        }
    }
}
