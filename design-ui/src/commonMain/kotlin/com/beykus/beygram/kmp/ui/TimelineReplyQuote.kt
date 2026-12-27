package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Runtime ReplyQuote from Android 0.0.9.0, without a fake jump affordance.
 * A caller may display only already verified, read-only metadata. */
@Composable
fun TimelineReplyQuote(title: String, text: String, modifier: Modifier = Modifier, compact: Boolean = false) {
    val p = workspaceColors()
    val g = workspaceGeometry()
    val radius = if (g.classic) 4.dp else if (g.tonal) 12.dp else 14.dp
    Column(
        modifier.fillMaxWidth().testTag("timelineReplyQuote")
            .clip(RoundedCornerShape(radius))
            .background(p.accent.copy(alpha = 0.10f))
            .drawBehind {
                val stripe = 3.dp.toPx().coerceAtMost(size.width)
                drawRect(p.accent,
                    topLeft = Offset(if (layoutDirection == LayoutDirection.Ltr) 0f else size.width - stripe, 0f),
                    size = Size(stripe, size.height))
            }
            .padding(start = 11.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
    ) {
        Text(title, Modifier.fillMaxWidth().testTag("timelineReplyTitle"), color = p.accentInk,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold, style = workspaceChatTextStyle(compact), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(text, Modifier.fillMaxWidth().testTag("timelineReplyText"), color = p.muted,
            fontSize = 13.sp, lineHeight = 17.sp, style = workspaceChatTextStyle(compact), maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
