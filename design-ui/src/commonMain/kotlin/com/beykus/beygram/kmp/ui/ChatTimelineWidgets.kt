package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Compact time + check marks used inline or at the bubble's bottom-right corner. */
@Composable
internal fun WorkspaceMessageMetaRow(
    message: UiMessage,
    modifier: Modifier = Modifier,
) {
    val sent = message.outgoing && message.status == UiMessageStatus.Sent
    if (message.timeLabel.isBlank() && !sent) return
    val p = workspacePalette.current
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (message.timeLabel.isNotBlank()) {
            Text(
                text = message.timeLabel,
                color = p.muted,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                maxLines = 1,
            )
        }
        if (sent) {
            Spacer(Modifier.width(3.dp))
            DesktopGlyphIcon(
                glyph = if (message.read) DesktopGlyph.CheckDouble else DesktopGlyph.Check,
                tint = if (message.read) p.accent else p.muted,
                modifier = Modifier
                    .size(13.dp)
                    .clearAndSetSemantics { contentDescription = if (message.read) "Прочитано" else "Отправлено" },
                strokeScale = 1.15f,
            )
        }
    }
}

@Composable
internal fun ColumnScope.WorkspaceMessageMeta(message: UiMessage) {
    if (message.timeLabel.isBlank() && !(message.outgoing && message.status == UiMessageStatus.Sent)) return
    WorkspaceMessageMetaRow(
        message = message,
        modifier = Modifier.align(Alignment.End).padding(top = 1.dp),
    )
}
