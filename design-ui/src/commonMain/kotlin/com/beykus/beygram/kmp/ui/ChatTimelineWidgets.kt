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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Compact time + check marks used inline or at the bubble's bottom-right corner. */
@Composable
internal fun WorkspaceMessageMetaRow(
    message: UiMessage,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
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
                fontSize = if (compact) 12.sp else 11.sp,
                lineHeight = if (compact) 16.sp else 13.sp,
                style = workspaceChatTextStyle(compact),
                fontWeight = if (compact) FontWeight.Medium else null,
                modifier = if (compact) Modifier.testTag("compactMessageTime-${message.id}") else Modifier,
                maxLines = 1,
            )
        }
        if (sent) {
            Spacer(Modifier.width(3.dp))
            DesktopGlyphIcon(
                glyph = if (message.read) DesktopGlyph.CheckDouble else DesktopGlyph.Check,
                tint = if (compact || message.read) p.accent else p.muted,
                modifier = Modifier
                    .size(if (compact) 16.dp else 13.dp)
                    .clearAndSetSemantics { contentDescription = if (message.read) "Прочитано" else "Отправлено" },
                strokeScale = 1.15f,
            )
        }
    }
}

@Composable
internal fun ColumnScope.WorkspaceMessageMeta(message: UiMessage, compact: Boolean = false) {
    if (message.timeLabel.isBlank() && !(message.outgoing && message.status == UiMessageStatus.Sent)) return
    WorkspaceMessageMetaRow(
        message = message,
        modifier = Modifier.align(Alignment.End).padding(top = if (compact) 2.dp else 1.dp),
        compact = compact,
    )
}
