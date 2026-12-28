package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Stable Android's compact hierarchy, adapted to a bounded desktop bubble.
 * Deliberately inert: no clicks, URI handler, thumbnail or background effects. */
@Composable
internal fun WorkspaceTimelineLinkPreview(
    message: Long,
    preview: UiTimelineLinkPreview,
    palette: WorkspacePalette,
    compact: Boolean,
) {
    val shape = RoundedCornerShape(minOf(workspaceGeometry().bubbleInnerRadius, 8.dp))
    Column(
        Modifier.padding(top = 6.dp)
            .widthIn(max = if (compact) 290.dp else 320.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(palette.accent.copy(alpha = 0.08f))
            .testTag("timelineLinkPreview-$message")
            .padding(horizontal = 8.dp, vertical = 6.dp),
    ) {
        Text(preview.site, color = palette.accentInk, fontSize = 11.sp,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (preview.title.isNotBlank()) Text(preview.title, color = palette.text,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 17.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (preview.description.isNotBlank()) Text(preview.description, color = palette.muted,
            fontSize = 12.sp, lineHeight = 16.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }
}
