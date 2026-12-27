package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LastBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Compact-only source geometry from Android Stable DesignPresets/BubbleMetrics.
 * Do not change the wide WorkspaceGeometry consumers or infer sender/date facts. */
internal fun compactThreadBubbleShape(outgoing: Boolean, geometry: WorkspaceGeometry): RoundedCornerShape {
    val corner = when {
        geometry.classic -> 6.dp
        geometry.glass -> 20.dp
        else -> 18.dp
    }
    val tail = when {
        geometry.classic -> 2.dp
        geometry.glass -> 8.dp
        else -> 4.dp
    }
    return if (outgoing) RoundedCornerShape(corner,corner,tail,corner)
    else RoundedCornerShape(corner,corner,corner,tail)
}

internal fun compactThreadCadence(first: Boolean, directionChanged: Boolean): Dp =
    if (first) 0.dp else if (directionChanged) 12.dp else 8.dp

/** The original bubble has no decorative rim; material chrome remains distinct
 * through its existing style and exact corner/tail geometry. */
internal fun Modifier.compactThreadBubble(shape: RoundedCornerShape, fill: Color): Modifier =
    clip(shape).background(fill,shape)

internal val LocalCompactReplyChrome = staticCompositionLocalOf { false }

/** Measure text and actual metadata separately. If both fit, align their last
 * baselines; otherwise reserve a separate bottom/right metadata row. No text
 * length guess, no fake timestamp, no overlap at enlarged font sizes. */
@Composable
internal fun CompactThreadText(message: UiMessage, annotatedText: AnnotatedString) {
    val p = workspacePalette.current
    val hasMeta = message.timeLabel.isNotBlank() || (message.outgoing && message.status == UiMessageStatus.Sent)
    val body: @Composable () -> Unit = {
        Text(annotatedText,color=p.text,fontSize=16.sp,lineHeight=22.sp,
            style=workspaceChatTextStyle(),modifier=Modifier.testTag("compactMessageText-${message.id}"))
    }
    if (!hasMeta) { body(); return }
    Layout(content = {
        Box { body() }
        Box { WorkspaceMessageMetaRow(message,Modifier.testTag("compactMessageMeta-${message.id}"),compact=true) }
    }) { measurables,constraints ->
        val loose = constraints.copy(minWidth=0,minHeight=0)
        val text = measurables[0].measure(loose)
        val meta = measurables[1].measure(loose)
        val gap = 6.dp.roundToPx()
        val inline = text.width > 0 && meta.width > 0 && meta.width <= loose.maxWidth - text.width - gap
        val width = (if (inline) text.width + gap + meta.width else maxOf(text.width,meta.width))
            .coerceIn(constraints.minWidth,constraints.maxWidth)
        val bodyBaseline = text[LastBaseline]
        val metaBaseline = meta[LastBaseline]
        val baseline = if (bodyBaseline != AlignmentLine.Unspecified && metaBaseline != AlignmentLine.Unspecified)
            bodyBaseline - metaBaseline else text.height - meta.height
        val metaTop = if (inline) baseline.coerceAtLeast(0) else text.height + 2.dp.roundToPx()
        val height = maxOf(text.height,metaTop + meta.height).coerceIn(constraints.minHeight,constraints.maxHeight)
        layout(width,height) {
            text.placeRelative(0,0)
            meta.placeRelative((width-meta.width).coerceAtLeast(0),metaTop)
        }
    }
}
