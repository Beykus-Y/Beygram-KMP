package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.TIMELINE_TEXT_MAX_ENTITIES
import com.beykus.beygram.kmp.ui.TimelineTextSpan
import com.beykus.beygram.kmp.ui.TimelineTextStyle
import com.beykus.beygram.kmp.ui.validTimelineTextRange
import io.xbot.tdlib.api.*

internal const val CONCEALED_MESSAGE_TEXT = "Скрытый текст"
private const val MAX_NATIVE_TEXT_UNITS = 16_384

internal data class NativeMessageText(
    val text: String,
    val styles: List<TimelineTextSpan> = emptyList(),
    val concealed: Boolean = false,
)

/** Only payloads already supported by chatBody; no new native fetches. */
internal fun MessageContent.nativeFormattedText(): FormattedText? = when (this) {
    is MessageText -> text
    is MessagePhoto -> caption
    is MessageVideo -> caption
    is MessageAnimation -> caption
    is MessageAudio -> caption
    is MessageVoiceNote -> caption
    is MessageDocument -> caption
    else -> null
}

private fun FormattedText.overDisplayBudget(): Boolean =
    text.length > MAX_NATIVE_TEXT_UNITS || entities.size > TIMELINE_TEXT_MAX_ENTITIES

/** Unknown/malformed over-budget entity arrays fail closed, because one of the
 * entries may be a spoiler. Keep this check separate from media eligibility. */
internal fun FormattedText.hasConcealedDisplayText(): Boolean =
    overDisplayBudget() || entities.any { it.type is TextEntityTypeSpoiler }

internal fun MessageContent.hasConcealedDisplayText(): Boolean =
    nativeFormattedText()?.hasConcealedDisplayText() == true

/** TDLib entities use UTF-16. Invalid ordinary ranges are ignored; an invalid
 * spoiler range conceals the entire payload instead of disclosing its bytes.
 * Spoilers are inert, unrevealable bullets for now. Raw hidden text is never
 * part of the projected String, span metadata, layout, or accessibility text. */
internal fun FormattedText.nativeMessageText(includeStyles: Boolean = true): NativeMessageText {
    if (overDisplayBudget()) return NativeMessageText(CONCEALED_MESSAGE_TEXT, concealed = true)
    if (entities.isEmpty()) return NativeMessageText(text)
    val styles = ArrayList<TimelineTextSpan>()
    val hidden = ArrayList<Pair<Int, Int>>()
    for (entity in entities) {
        // Widen before addition to reject signed overflows.
        val end = entity.offset.toLong() + entity.length.toLong()
        val spoiler = entity.type is TextEntityTypeSpoiler
        if (!spoiler && !includeStyles) continue
        if (entity.length <= 0 || end > text.length || end < 0 ||
            !validTimelineTextRange(text, entity.offset, end.toInt())) {
            if (spoiler) return NativeMessageText(CONCEALED_MESSAGE_TEXT, concealed = true)
            continue
        }
        val finish = end.toInt()
        if (spoiler) {
            hidden += entity.offset to finish
            continue
        }
        val style = when (entity.type) {
            is TextEntityTypeBold -> TimelineTextStyle.Bold
            is TextEntityTypeItalic -> TimelineTextStyle.Italic
            is TextEntityTypeUnderline -> TimelineTextStyle.Underline
            is TextEntityTypeStrikethrough -> TimelineTextStyle.Strike
            is TextEntityTypeCode -> TimelineTextStyle.Code
            else -> null
        }
        if (style != null) styles += TimelineTextSpan(entity.offset, finish, style)
    }
    if (hidden.isEmpty()) return NativeMessageText(text, styles.toList())
    val masked = text.toCharArray()
    // Sorted intervals ensure overlapping/malicious duplicate spoilers never
    // cause more masking writes than the bounded string length.
    var concealedThrough = 0
    for ((start, finish) in hidden.sortedBy { it.first }) {
        for (index in maxOf(start, concealedThrough) until finish) {
            if (masked[index] != '\n') masked[index] = '•'
        }
        concealedThrough = maxOf(concealedThrough, finish)
    }
    return NativeMessageText(masked.concatToString(), styles.toList(), concealed = true)
}

internal fun MessageContent.nativeMessageText(includeStyles: Boolean = true): NativeMessageText =
    nativeFormattedText()?.nativeMessageText(includeStyles) ?: NativeMessageText("[Media]")
