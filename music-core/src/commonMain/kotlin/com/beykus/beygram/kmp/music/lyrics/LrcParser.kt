package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.EnhancedLrcParser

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
 * and Enhanced LRC inline `<mm:ss.xx>` word tags (preserved as explicit timing, not displayed).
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
    private val blankRuns = Regex("""\n{3,}""")

    fun parse(raw: String): ParsedLyrics {
        if (raw.isBlank() || raw.length > MAX_INPUT_CHARS) {
            return ParsedLyrics(LyricsMode.Unavailable, emptyList(), null)
        }
        val source = raw.removePrefix("\uFEFF")
        val rich = EnhancedLrcParser.parse(source).second
        val lines = validatedTimedLines(rich.mapNotNull { line ->
            val start = line.startMs ?: return@mapNotNull null
            LyricsLine(start,line.text,line.words)
        }).filter { it.text.isNotBlank() } // Blank cues still bound previous word timings.
        if (lines.isNotEmpty()) return ParsedLyrics(LyricsMode.Synced,lines,null)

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

}
