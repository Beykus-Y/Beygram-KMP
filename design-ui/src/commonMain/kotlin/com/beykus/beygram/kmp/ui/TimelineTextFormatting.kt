package com.beykus.beygram.kmp.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration

/** Bounded, inert formatting of an already authorized TDLib text snapshot.
 * No entity arguments, native IDs, URLs, custom emoji or media capabilities. */
enum class TimelineTextStyle { Bold, Italic, Underline, Strike, Code }

data class TimelineTextSpan(val start: Int, val endExclusive: Int, val style: TimelineTextStyle)

const val TIMELINE_TEXT_MAX_ENTITIES = 256

/** TDLib offsets and lengths are UTF-16 code units, not code points.
 * Never split a surrogate pair, including at a spoiler boundary. */
fun validTimelineTextRange(text: String, start: Int, endExclusive: Int): Boolean {
    if (start < 0 || endExclusive <= start || endExclusive > text.length) return false
    fun boundary(index: Int): Boolean =
        index == 0 || index == text.length || !(text[index - 1].isHighSurrogate() && text[index].isLowSurrogate())
    return boundary(start) && boundary(endExclusive)
}

/** Merge overlapping native styles using a sorted boundary sweep, including
 * overlapping underline + strikethrough. Bounded by 2 events per entity.
 * The string is already redacted at the adapter (no transparent raw spoilers). */
internal fun buildTimelineAnnotatedText(text: String, spans: List<TimelineTextSpan>): AnnotatedString {
    if (spans.isEmpty() || spans.size > TIMELINE_TEXT_MAX_ENTITIES) return AnnotatedString(text)
    val events = mutableMapOf<Int, IntArray>()
    for (span in spans) {
        if (!validTimelineTextRange(text, span.start, span.endExclusive)) continue
        events.getOrPut(span.start) { IntArray(TimelineTextStyle.entries.size) }[span.style.ordinal]++
        events.getOrPut(span.endExclusive) { IntArray(TimelineTextStyle.entries.size) }[span.style.ordinal]--
    }
    if (events.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        val active = IntArray(TimelineTextStyle.entries.size)
        fun has(style: TimelineTextStyle) = active[style.ordinal] > 0
        var cursor = 0
        for ((boundary, delta) in events.entries.sortedBy { it.key }) {
            if (boundary > cursor && active.any { it > 0 }) {
                val underline = has(TimelineTextStyle.Underline)
                val strike = has(TimelineTextStyle.Strike)
                addStyle(
                    SpanStyle(
                        fontWeight = FontWeight.Bold.takeIf { has(TimelineTextStyle.Bold) },
                        fontStyle = FontStyle.Italic.takeIf { has(TimelineTextStyle.Italic) },
                        textDecoration = when {
                            underline && strike -> TextDecoration.Underline + TextDecoration.LineThrough
                            underline -> TextDecoration.Underline
                            strike -> TextDecoration.LineThrough
                            else -> null
                        },
                        fontFamily = FontFamily.Monospace.takeIf { has(TimelineTextStyle.Code) },
                        fontFeatureSettings = "liga=0".takeIf { has(TimelineTextStyle.Code) },
                    ),
                    cursor, boundary,
                )
            }
            for (index in active.indices) active[index] += delta[index]
            cursor = boundary
        }
    }
}
