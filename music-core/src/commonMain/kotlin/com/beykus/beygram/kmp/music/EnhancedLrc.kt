package com.beykus.beygram.kmp.music

enum class LyricsSyncMode {
    Plain,
    LineSynced,
    WordSynced,
}

enum class LyricsSourceId {
    YandexMusic,
    EmbeddedTags,
    LrcLib,
    LocalSpeech,
}

/**
 * Timing for a single word or syllable inside [RichLyricLine.text].
 * Indices are validated UTF-16 character offsets so surrogate pairs are never split.
 * Word timings must come from real source data and must never be synthesized uniformly.
 */
data class LyricWord(
    val startMs: Long,
    val endMs: Long,
    val startCharIndex: Int,
    val endCharIndexExclusive: Int,
    val isBackgroundVocal: Boolean = false,
) {
    companion object {
        fun validated(
            lineText: String,
            startMs: Long,
            endMs: Long,
            startCharIndex: Int,
            endCharIndexExclusive: Int,
            isBackgroundVocal: Boolean = false,
        ): LyricWord? {
            if (startMs < 0L || endMs < startMs) return null
            if (startCharIndex < 0 || endCharIndexExclusive <= startCharIndex) return null
            if (endCharIndexExclusive > lineText.length) return null
            if (lineText[startCharIndex].code in 0xDC00..0xDFFF) return null
            if (endCharIndexExclusive < lineText.length && lineText[endCharIndexExclusive].code in 0xDC00..0xDFFF) {
                return null
            }
            return LyricWord(
                startMs = startMs,
                endMs = endMs,
                startCharIndex = startCharIndex,
                endCharIndexExclusive = endCharIndexExclusive,
                isBackgroundVocal = isBackgroundVocal,
            )
        }
    }
}

data class RichLyricLine(
    val startMs: Long?,
    val endMs: Long? = null,
    val text: String,
    val isInstrumental: Boolean = false,
    val isBackgroundVocal: Boolean = false,
    val words: List<LyricWord> = emptyList(),
    val translation: String? = null,
    val romanization: String? = null,
)


/**
 * Parses standard LRC and Enhanced LRC (`<mm:ss.xx>word`) into normalized [RichLyricLine] entries.
 * Never synthesizes artificial word timings: [LyricWord] entries are emitted only when explicit
 * inline word timestamps are present and pass [LyricWord.validated].
 */
object EnhancedLrcParser {

    const val MAX_INPUT_CHARS = 256 * 1024

    private val lineTimestamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val wordTimestamp = Regex("""<(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?>""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d{1,7})]$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): Pair<LyricsSyncMode, List<RichLyricLine>> =
        parseBounded(raw, maxLines = 4096, maxExpandedChars = 512 * 1024)

    internal fun parseBounded(raw: String, maxLines: Int, maxExpandedChars: Int): Pair<LyricsSyncMode, List<RichLyricLine>> {
        if (raw.length > MAX_INPUT_CHARS || raw.isBlank()) {
            return LyricsSyncMode.Plain to emptyList()
        }
        var offsetMs = 0L
        var work = 0L
        val pending = mutableListOf<Pair<Long, String>>()
        for (rawLine in raw.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            offsetTag.find(line)?.let { match ->
                offsetMs = match.groupValues[1].toLongOrNull() ?: 0L
                return@let
            }
            val slots = maxLines - pending.size
            val matches = lineTimestamp.findAll(line).take(slots + 1).toList()
            if (matches.size > slots) return LyricsSyncMode.Plain to emptyList()
            if (matches.isEmpty()) continue
            val content = line.substring(matches.last().range.last + 1).trim()
            // Charge all expansions before parsing any rich tail. This also bounds repeating
            // identical absolute word markers at different line starts.
            work += matches.size.toLong() * maxOf(1, content.length)
            if (work > maxExpandedChars) return LyricsSyncMode.Plain to emptyList()
            for (match in matches) {
                val startMs = toMillis(match) ?: continue
                pending += startMs to content
            }
        }
        if (pending.isEmpty()) return LyricsSyncMode.Plain to emptyList()

        var anyWordTimings = false
        val parsedLines = pending.map { (rawStartMs, rawContent) ->
            val startMs = (rawStartMs - offsetMs).coerceAtLeast(0L)
            val (cleanText, words) = parseWords(rawContent, offsetMs, startMs)
            if (words.isNotEmpty()) anyWordTimings = true
            RichLyricLine(
                startMs = startMs,
                text = cleanText,
                isInstrumental = cleanText.isBlank(),
                words = words,
            )
        }.sortedBy { it.startMs ?: 0L }

        val mode = if (anyWordTimings) LyricsSyncMode.WordSynced else LyricsSyncMode.LineSynced
        return mode to parsedLines
    }

    private fun parseWords(
        content: String,
        offsetMs: Long,
        lineStartMs: Long,
    ): Pair<String, List<LyricWord>> {
        val tags = wordTimestamp.findAll(content).toList()
        if (tags.isEmpty()) return content to emptyList()

        val textBuilder = StringBuilder(content.length)
        val rawSegments = mutableListOf<Triple<Long, Int, Int>>()
        var cursor = 0
        for (i in tags.indices) {
            val tag = tags[i]
            if (tag.range.first > cursor && i == 0) {
                // Prefix text before the first inline word timestamp
                textBuilder.append(content, cursor, tag.range.first)
            }
            val segStartIndex = textBuilder.length
            val nextTagStart = if (i + 1 < tags.size) tags[i + 1].range.first else content.length
            val segmentText = content.substring(tag.range.last + 1, nextTagStart)
            textBuilder.append(segmentText)
            val segEndIndex = textBuilder.length
            val wordStartMs = toMillis(tag)?.let { (it - offsetMs).coerceAtLeast(0L) }
            if (wordStartMs != null && segmentText.isNotBlank() && segEndIndex > segStartIndex) {
                rawSegments += Triple(wordStartMs, segStartIndex, segEndIndex)
            }
            cursor = nextTagStart
        }

        val cleanText = textBuilder.toString().trim()
        if (cleanText.isEmpty() || rawSegments.isEmpty()) return cleanText to emptyList()

        val leadingTrim = textBuilder.length - textBuilder.toString().trimStart().length
        val words = mutableListOf<LyricWord>()
        for (i in rawSegments.indices) {
            val (startMs, rawStartIdx, rawEndIdx) = rawSegments[i]
            var startIdx = (rawStartIdx - leadingTrim).coerceAtLeast(0)
            var endIdx = (rawEndIdx - leadingTrim).coerceAtMost(cleanText.length)
            while (startIdx < endIdx && cleanText[startIdx].isWhitespace()) startIdx++
            while (endIdx > startIdx && cleanText[endIdx - 1].isWhitespace()) endIdx--
            if (startIdx >= endIdx) continue
            val finalCue = tags.last().takeIf { it.range.last == content.lastIndex }
                ?.let(::toMillis)?.let { (it - offsetMs).coerceAtLeast(0L) }
            val nextStartMs = rawSegments.getOrNull(i + 1)?.first ?: finalCue ?: maxOf(startMs, lineStartMs)
            val endMs = maxOf(startMs, nextStartMs)
            LyricWord.validated(
                lineText = cleanText,
                startMs = startMs,
                endMs = endMs,
                startCharIndex = startIdx,
                endCharIndexExclusive = endIdx,
            )?.let(words::add)
        }
        return cleanText to words
    }

    private fun toMillis(match: MatchResult): Long? {
        val minutes = match.groupValues[1].toLongOrNull() ?: return null
        val seconds = match.groupValues[2].toLongOrNull() ?: return null
        if (seconds >= 60) return null
        val fraction = match.groupValues[3]
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.toLong()
        }
        return minutes * 60_000L + seconds * 1_000L + fractionMs
    }
}

/** Parse only provider-supplied timestamps. Do not fabricate karaoke timing from plain lyrics. */
fun Lyrics.timedLines(): List<RichLyricLine> = synced?.let { EnhancedLrcParser.parse(it).second }.orEmpty()
