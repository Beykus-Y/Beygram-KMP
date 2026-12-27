package com.beykus.beygram.kmp.music.lyrics.ui

import com.beykus.beygram.kmp.music.LyricWord
import com.beykus.beygram.kmp.music.lyrics.LyricsDocument
import com.beykus.beygram.kmp.music.lyrics.LyricsLine

/** Ink phrase grouping from Android KineticPhrase, restricted to verified source words.
 * Unsupported shaping and line-only text stay intact; no guessed word timestamps are made.
 */
internal data class InkWord(val text: String, val cue: LyricWord)
internal data class InkPhrase(
    val lineIndex: Int,
    val text: String,
    val words: List<InkWord>,
    val startMs: Long,
    val endMs: Long,
)

internal class InkKineticTimeline(document: LyricsDocument) {
    val phrases: List<InkPhrase> = buildInkPhrases(document)
    fun activeAt(positionMs: Long): Int {
        var low = 0
        var high = phrases.lastIndex
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (phrases[mid].startMs <= positionMs) {
                found = mid
                low = mid + 1
            } else high = mid - 1
        }
        return found.takeIf { it >= 0 && positionMs < phrases[it].endMs } ?: -1
    }

    fun previewAfter(index: Int): InkPhrase? {
        val current = phrases.getOrNull(index) ?: return null
        return phrases.getOrNull(index + 1)?.takeIf {
            it.lineIndex - current.lineIndex in 0..1 &&
                it.startMs - current.endMs in 0L..1_200L
        }
    }
}

/** Half-open exact word cue: a pause/seek uses the same sampled deck position. */
internal fun inkProgress(cue: LyricWord, positionMs: Long): Float? {
    if (cue.startMs < 0 || cue.endMs <= cue.startMs ||
        positionMs < cue.startMs || positionMs >= cue.endMs) return null
    return ((positionMs - cue.startMs).toDouble() / (cue.endMs - cue.startMs)).toFloat()
}

private fun buildInkPhrases(document: LyricsDocument): List<InkPhrase> {
    if (!document.isSynced) return emptyList()
    val timestamps = document.lines.map { it.timestampMs ?: return emptyList() }
    // Duplicate/out-of-order starts cannot form a safe non-overlapping stage. Keep the list.
    if (timestamps.any { it < 0 || it > Long.MAX_VALUE - 5_000L } ||
        timestamps.zipWithNext().any { (a,b) -> a >= b }) return emptyList()
    return buildList {
        document.lines.forEachIndexed { index, line ->
            if (line.text.isBlank()) return@forEachIndexed
            val start = timestamps[index]
            val next = timestamps.getOrNull(index + 1)
            val words = line.validatedWords(next)
            val lineEnd = next ?: maxOf(start + 5_000L, words.lastOrNull()?.endMs ?: start)
            val split = safeInkWords(line, words)
            if (split.isEmpty()) {
                add(InkPhrase(index,line.text,emptyList(),start,lineEnd))
            } else {
                val groups = groupInkWords(split)
                groups.forEachIndexed { groupIndex, group ->
                    val first = group.first().cue
                    val last = group.last().cue
                    val phraseText = line.text.substring(first.startCharIndex,last.endCharIndexExclusive)
                    val from = if (groupIndex == 0) start else first.startMs
                    val end = if (groupIndex == groups.lastIndex) lineEnd else last.endMs
                    add(InkPhrase(index,phraseText,group,from,end))
                }
            }
        }
    }
}

/** Original Ink refuses bidi word targeting. Keep those runs as a single shaped line.
 * For portability, also keep unspaced and unrepresented punctuation runs whole rather
 * than breaking a grapheme/ligature or silently dropping source characters.
 */
private fun safeInkWords(line: LyricsLine, words: List<LyricWord>): List<InkWord> {
    if (words.isEmpty() || line.text.any { c ->
            c.code in 0x0590..0x08FF || c.code in 0xFB1D..0xFDFF ||
                c.code in 0xFE70..0xFEFF || c.code in 0x202A..0x202E ||
                c.code in 0x2066..0x2069 || c.code in 0xD800..0xDFFF
        }) return emptyList()
    var cursor = 0
    val result = ArrayList<InkWord>(words.size)
    for (cue in words) {
        val from = cue.startCharIndex
        val to = cue.endCharIndexExclusive
        val gap = line.text.substring(cursor,from)
        if (gap.any { !it.isWhitespace() } || (cursor > 0 && gap.isEmpty())) return emptyList()
        val text = line.text.substring(from,to)
        if (text.any { it.isWhitespace() }) return emptyList()
        result += InkWord(text,cue)
        cursor = to
    }
    if (line.text.substring(cursor).any { !it.isWhitespace() }) return emptyList()
    return result
}

private fun groupInkWords(cues: List<InkWord>): List<List<InkWord>> {
    val groups = ArrayList<MutableList<InkWord>>()
    var current = ArrayList<InkWord>()
    cues.forEachIndexed { index, word ->
        current += word
        val next = cues.getOrNull(index + 1)
        val terminal = word.text.lastOrNull() in setOf('.', '!', '?', '…', ',', ';', ':', '—', '–')
        val gap = next?.let { it.cue.startMs - word.cue.endMs } ?: 0L
        val duration = word.cue.endMs - current.first().cue.startMs
        if (current.size >= 5 || (current.size >= 2 && (terminal || gap > 420L || duration > 3_200L)) || next == null) {
            groups += current
            current = ArrayList()
        }
    }
    if (groups.size > 1 && groups.last().size == 1 && groups[groups.lastIndex - 1].size > 2) {
        val previous = groups[groups.lastIndex - 1]
        groups.last().add(0,previous.removeAt(previous.lastIndex))
    }
    return groups
}
