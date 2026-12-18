package com.beykus.beygram.kmp.music.lyrics

data class ParsedLyrics(
    val mode: LyricsMode,
    val lines: List<LyricsLine>,
    val plainText: String?,
)

/**
 * Parser for LRC and plain lyrics.
 *
 * Supported: `[mm:ss]`, `[mm:ss.x]`, `[mm:ss.xx]`, `[mm:ss.xxx]`, several timestamps on one line,
 * the global `[offset:±ms]` tag (positive value makes lyrics appear earlier, as in the reference client),
 * and Enhanced LRC inline `<mm:ss.xx>` word tags (removed from the displayed text).
 * Metadata tags such as `[ar:]`, `[ti:]`, `[al:]` are skipped. Input without valid timestamps falls back
 * to plain text. Malformed lines are skipped, never thrown.
 */
object LrcParser {
    const val MAX_INPUT_CHARS = 256 * 1024

    private val timestamp = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val offsetTag = Regex("""^\[offset:\s*([+-]?\d{1,7})]\s*$""", RegexOption.IGNORE_CASE)
    private val metadataTag = Regex(
        """^\[(ar|ti|al|by|re|ve|length|au|offset):.*]\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val enhancedWordTag = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")
    private val blankRuns = Regex("""\n{3,}""")

    fun parse(raw: String): ParsedLyrics {
        if (raw.isBlank() || raw.length > MAX_INPUT_CHARS) {
            return ParsedLyrics(LyricsMode.Unavailable, emptyList(), null)
        }
        val source = raw.removePrefix("\uFEFF")
        var offsetMs = 0L
        val timed = mutableListOf<Pair<Long, String>>()

        for (rawLine in source.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val offsetMatch = offsetTag.matchEntire(line)
            if (offsetMatch != null) {
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                continue
            }
            if (metadataTag.matches(line)) continue
            val matches = timestamp.findAll(line).toList()
            if (matches.isEmpty()) continue
            val content = line.substring(matches.last().range.last + 1)
                .replace(enhancedWordTag, "")
                .trim()
            if (content.isEmpty()) continue
            for (match in matches) {
                val startMs = toMillis(match) ?: continue
                timed += startMs to content
            }
        }

        if (timed.isNotEmpty()) {
            val lines = timed
                .map { (startMs, text) ->
                    LyricsLine(
                        timestampMs = (startMs - offsetMs).coerceAtLeast(0L),
                        text = text,
                    )
                }
                .sortedBy { it.timestampMs }
            if (lines.isNotEmpty()) {
                return ParsedLyrics(LyricsMode.Synced, lines, null)
            }
        }

        val plain = source.lineSequence()
            .map { it.trim() }
            .filterNot { line ->
                line.isNotEmpty() && (
                    offsetTag.matches(line) ||
                        metadataTag.matches(line) ||
                        timestamp.containsMatchIn(line)
                    )
            }
            .joinToString("\n")
            .replace(blankRuns, "\n\n")
            .trim()
        if (plain.isEmpty()) {
            return ParsedLyrics(LyricsMode.Unavailable, emptyList(), null)
        }
        val plainLines = plain.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricsLine(timestampMs = null, text = it) }
            .toList()
        return ParsedLyrics(LyricsMode.Plain, plainLines, plain)
    }

    private fun toMillis(match: MatchResult): Long? {
        val minutes = match.groupValues[1].toLongOrNull() ?: return null
        val seconds = match.groupValues[2].toLongOrNull() ?: return null
        if (seconds >= 60L) return null
        val fraction = match.groupValues[3]
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100L
            2 -> fraction.toLong() * 10L
            else -> fraction.take(3).padEnd(3, '0').toLongOrNull() ?: 0L
        }
        return minutes * 60_000L + seconds * 1_000L + fractionMs
    }
}
