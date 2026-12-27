package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import com.beykus.beygram.kmp.ui.workspaceColors

@Composable
private fun MusicProviderTab(
    title: String,
    selected: Boolean,
    tag: String,
    accent: Color,
    selectedContent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    val geometry = com.beykus.beygram.kmp.ui.workspaceGeometry()
    val shape = RoundedCornerShape(if (geometry.classic) 8.dp else geometry.buttonRadius)
    val background = if (selected) accent else p.soft
    val content = if (selected) selectedContent else p.text
    Box(
        modifier
            .clip(shape)
            .background(background)
            .border(1.dp, if (selected) Color.Transparent else p.text.copy(alpha = 0.12f), shape)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .testTag(tag)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, color = content, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

/** Soft single segmented surface, matching the original Android MusicSourceSwitch. */
@Composable
private fun CompactMusicProviderTab(
    title: String,
    selected: Boolean,
    tag: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(if (selected) p.accent.copy(alpha = 0.18f) else Color.Transparent)
            .clickable(role = Role.Tab, onClick = onClick)
            .semantics { this.selected = selected }
            .testTag(tag)
            .padding(horizontal = 8.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(title, color = if (selected) p.accentInk else p.muted,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun MusicCatalogPanel(session: MusicSession) {
    // 0 = Яндекс Музыка, 1 = SoundCloud, 2 = Telegram.
    val library = LocalTelegramMusicLibrary.current
    var provider by remember(library?.gateway) { mutableStateOf(if (library != null) 2 else 0) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (LocalCompactMusicLayout.current) {
            val p = workspaceColors()
            val shape = RoundedCornerShape(16.dp)
            Row(
                Modifier.fillMaxWidth().clip(shape).background(p.soft).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (library != null) CompactMusicProviderTab("Telegram", provider == 2, "musicTabTelegram", Modifier.weight(1f)) { provider = 2 }
                CompactMusicProviderTab(if (library != null) "Яндекс" else "Яндекс Музыка", provider == 0, "musicTabYandex", Modifier.weight(1f)) { provider = 0 }
                CompactMusicProviderTab("SoundCloud", provider == 1, "musicTabSoundCloud", Modifier.weight(1f)) { provider = 1 }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (library != null) MusicProviderTab("Telegram", provider == 2, "musicTabTelegram", workspaceColors().accent, workspaceColors().onAccent, Modifier.weight(1f)) { provider = 2 }
                MusicProviderTab(
                    title = if (library != null) "Яндекс" else "Яндекс Музыка",
                    selected = provider == 0,
                    tag = "musicTabYandex",
                    accent = Color(0xffffcc00),
                    selectedContent = Color(0xff1a1610),
                    modifier = Modifier.weight(1f),
                    onClick = { provider = 0 },
                )
                MusicProviderTab(
                    title = "SoundCloud",
                    selected = provider == 1,
                    tag = "musicTabSoundCloud",
                    accent = Color(0xffff5500),
                    selectedContent = Color.White,
                    modifier = Modifier.weight(1f),
                    onClick = { provider = 1 },
                )
            }
        }
        when {
            provider == 2 && library != null -> TelegramMusicLibraryPanel(library)
            provider == 1 -> SoundCloudPanel(session)
            else -> YandexMusicPanel(session)
        }
    }
}
