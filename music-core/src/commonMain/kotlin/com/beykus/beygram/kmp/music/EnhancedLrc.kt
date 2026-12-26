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
    // Only closed, numeric clock-like markers are unambiguous enough to strip from text.
    private val numericWordMarker = Regex("""<\s*[+-]?\d+:\s*[+-]?\d+(?:[.:]\d+)?\s*>""")
    private val timeLikePrefix = Regex("""<\s*[+-]?\d+\s*:""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d{1,7})]$""", RegexOption.IGNORE_CASE)
    private val metadataTag = Regex("""^\[(ar|ti|al|by|re|ve|length|au|offset):.*]$""", RegexOption.IGNORE_CASE)
    private const val MAX_WORDS_PER_LINE = 512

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
            val offset = offsetTag.matchEntire(line)
            if (offset != null) {
                offsetMs = offset.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            if (metadataTag.matches(line)) continue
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
        val tags = wordTimestamp.findAll(content).take(MAX_WORDS_PER_LINE + 2).toList()
        // Invalid timestamp syntax cannot be treated as lyric text inside a timed span.
        // Strip only clearly numeric closed markers; preserve ambiguous/incomplete literal text.
        val cleanFallback = { numericWordMarker.replace(content,"").trim() }
        if (tags.size > MAX_WORDS_PER_LINE + 1) return cleanFallback() to emptyList()
        val validStarts = tags.mapTo(HashSet()) { it.range.first }
        if (timeLikePrefix.findAll(content).any { it.range.first !in validStarts }) {
            return cleanFallback() to emptyList()
        }
        if (tags.isEmpty()) return content to emptyList()
        // A trailing timestamp is an explicit end cue, not another word.
        val times = tags.map { tag -> toMillis(tag)?.let { (it - offsetMs).coerceAtLeast(0L) } }
        if (times.any { it == null }) return cleanFallback() to emptyList()
        val validTimes = times.filterNotNull()
        if (validTimes.first() < lineStartMs || validTimes.zipWithNext().any { (a,b) -> b < a }) {
            return cleanFallback() to emptyList()
        }

        val textBuilder = StringBuilder(content.length)
        data class Segment(val startMs: Long, val endMs: Long?, val from: Int, val to: Int)
        val segments = ArrayList<Segment>(tags.size)
        textBuilder.append(content,0,tags.first().range.first)
        for (i in tags.indices) {
            val from = textBuilder.length
            val tag = tags[i]
            val nextTagStart = tags.getOrNull(i+1)?.range?.first ?: content.length
            textBuilder.append(content,tag.range.last+1,nextTagStart)
            segments += Segment(validTimes[i],validTimes.getOrNull(i+1),from,textBuilder.length)
        }
        val rawText = textBuilder.toString()
        val cleanText = rawText.trim()
        if (cleanText.isEmpty()) return cleanText to emptyList()
        val leadingTrim = rawText.length - rawText.trimStart().length
        val words = ArrayList<LyricWord>()
        for (segment in segments) {
            var from = (segment.from-leadingTrim).coerceIn(0,cleanText.length)
            var to = (segment.to-leadingTrim).coerceIn(from,cleanText.length)
            while (from < to && cleanText[from].isWhitespace()) from++
            while (to > from && cleanText[to-1].isWhitespace()) to--
            if (from >= to) continue
            // Without a following explicit cue we know only the start, not a duration.
            // Keep the text, but never invent the final word's end or bridge gaps.
            val end = segment.endMs ?: continue
            if (end <= segment.startMs) return cleanText to emptyList()
            val word = LyricWord.validated(cleanText,segment.startMs,end,from,to)
                ?: return cleanText to emptyList()
            words += word
        }
        return cleanText to if (words.size <= MAX_WORDS_PER_LINE) words else emptyList()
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
