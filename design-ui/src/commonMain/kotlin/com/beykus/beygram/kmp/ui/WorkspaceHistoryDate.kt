package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Chronological order. A chapter belongs to an actual message key, never a
 * synthetic list item. Unknown timestamps interrupt the evidence of a boundary;
 * don't invent an oldest chapter for a partial native history window. */
internal fun timelineDaySeparators(messages: List<UiMessage>, oldestKnown: Boolean): Map<Long, UiMessageDay> =
    buildMap {
        var older: UiMessageDay? = null
        messages.forEachIndexed { index, message ->
            val day = message.day?.takeUnless { message.deleted || it.key.isBlank() || it.label.isBlank() }
            if (day != null && ((index == 0 && oldestKnown) || (older != null && older?.key != day.key))) {
                put(message.id, day)
            }
            older = day
        }
    }

private fun chapterLegibleColor(preferred: Color, foreground: Color, surface: Color, minimum: Float): Color {
    val opaqueSurface = surface.copy(alpha = 1f)
    fun contrast(color: Color): Float {
        val a = color.compositeOver(opaqueSurface).luminance()
        val b = opaqueSurface.luminance()
        return (maxOf(a,b) + 0.05f) / (minOf(a,b) + 0.05f)
    }
    if (contrast(preferred) >= minimum) return preferred
    val fallback = if (contrast(foreground) >= minimum) foreground else
        if (contrast(Color.Black) >= contrast(Color.White)) Color.Black else Color.White
    var low = 0f
    var high = 1f
    repeat(8) {
        val middle = (low + high) / 2f
        if (contrast(lerp(preferred, fallback, middle)) >= minimum) high = middle else low = middle
    }
    return lerp(preferred, fallback, high)
}

/** Production Android ChatEditorialDateLabel geometry (not the appearance
 * preview's smaller decorative chip). Matte 7% accent face, readable label,
 * centered rails/dot at ordinary widths; omit rails with accessibility fonts. */
@Composable
internal fun WorkspaceHistoryDateLabel(day: UiMessageDay, messageId: Long) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(if (workspaceGeometry().classic) 4.dp else 17.dp)
    val face = lerp(p.surface.copy(alpha = 1f), p.accent.copy(alpha = 1f), 0.07f)
    val ink = chapterLegibleColor(p.text, p.muted, face, 4.5f)
    val marker = chapterLegibleColor(p.accent, p.text, face, 3f)
    val rail = p.muted.copy(alpha = 0.27f)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("historyDate-$messageId"),
        contentAlignment = Alignment.Center,
    ) {
        val withRails = maxWidth >= 310.dp && fontScale <= 1.3f
        Row(
            Modifier.widthIn(max = 360.dp).then(if (withRails) Modifier.fillMaxWidth(0.92f) else Modifier)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (withRails) {
                Spacer(Modifier.weight(1f).height(1.dp).background(rail).testTag("historyDateRail-$messageId-start"))
                Spacer(Modifier.width(10.dp))
            }
            Row(
                Modifier.clip(shape).background(face).border(1.dp, marker.copy(alpha = 0.35f), shape)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (withRails) {
                    Spacer(Modifier.size(5.dp).clip(CircleShape).background(marker))
                    Spacer(Modifier.width(7.dp))
                }
                Text(
                    day.label, color = ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                    style = workspaceChatTextStyle(),
                    textAlign = TextAlign.Center, modifier = Modifier.testTag("historyDateLabel-$messageId"),
                )
            }
            if (withRails) {
                Spacer(Modifier.width(10.dp))
                Spacer(Modifier.weight(1f).height(1.dp).background(rail).testTag("historyDateRail-$messageId-end"))
            }
        }
    }
}
