package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable internal fun ColumnScope.WorkspaceMessageMeta(message: UiMessage) {
    val sent = message.outgoing && message.status == UiMessageStatus.Sent
    if (message.timeLabel.isBlank() && !sent) return
    val p = workspacePalette.current
    Row(Modifier.align(Alignment.End).padding(top=3.dp), horizontalArrangement=Arrangement.End,
        verticalAlignment = Alignment.CenterVertically) {
        if (message.timeLabel.isNotBlank()) Text(message.timeLabel,color=p.muted,
            style=MaterialTheme.typography.labelSmall)
        if (sent) Text(if (message.read) "✓✓" else "✓", color=if(message.read) p.accentInk else p.muted,
            style=MaterialTheme.typography.labelSmall, modifier=Modifier.padding(start=5.dp)
                .clearAndSetSemantics { contentDescription=if(message.read) "Read" else "Sent" })
    }
}
