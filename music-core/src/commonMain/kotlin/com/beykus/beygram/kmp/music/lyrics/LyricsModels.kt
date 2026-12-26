package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.LyricWord

/** How the lyrics can be shown. */
enum class LyricsMode {
    Synced,
    Plain,
    Instrumental,
    Unavailable,
}

enum class LyricsSource(val displayName: String) {
    YandexMusic("Яндекс Музыка"),
    LrcLib("LRCLIB"),
    Unknown("Источник"),
}

/** One lyric line. [timestampMs] is null for plain text and set for synchronized lines. */
data class LyricsLine(
    val timestampMs: Long?,
    val text: String,
    /** Explicit provider cues only; indices are UTF-16 offsets into [text]. */
    val words: List<LyricWord> = emptyList(),
) {
    /** Fail closed on malformed, overlapping or out-of-range word cues, leaving the line intact. */
    fun validatedWords(nextLineMs: Long? = null): List<LyricWord> {
        val start = timestampMs ?: return emptyList()
        if (start < 0L || words.size > MAX_WORDS_PER_LINE) return emptyList()
        var lastEndMs = start
        var lastEndChar = 0
        for (word in words) {
            if (word.startMs < lastEndMs || word.endMs <= word.startMs ||
                (nextLineMs != null && word.endMs > nextLineMs) ||
                word.startCharIndex < lastEndChar ||
                LyricWord.validated(text,word.startMs,word.endMs,word.startCharIndex,
                    word.endCharIndexExclusive,word.isBackgroundVocal) == null) return emptyList()
            lastEndMs = word.endMs
            lastEndChar = word.endCharIndexExclusive
        }
        return words
    }
}

internal const val MAX_WORDS_PER_LINE = 512
internal const val MAX_WORDS_PER_DOCUMENT = 16_384

internal fun validatedTimedLines(lines: List<LyricsLine>): List<LyricsLine> {
    if (lines.sumOf { it.words.size.toLong() } > MAX_WORDS_PER_DOCUMENT) {
        return lines.map { it.copy(words = emptyList()) }
    }
    return lines.mapIndexed { index,line ->
        val words = line.validatedWords(lines.getOrNull(index+1)?.timestampMs)
        if (words == line.words) line else line.copy(words = words)
    }
}

/** Half-open explicit word intervals: no highlight before a cue, between gaps or after the last end. */
fun activeLyricWordIndex(words: List<LyricWord>, positionMs: Long): Int {
    var low = 0
    var high = words.lastIndex
    var result = -1
    while (low <= high) {
        val mid = (low+high) ushr 1
        if (words[mid].startMs <= positionMs) {
            result = mid
            low = mid+1
        } else high = mid-1
    }
    return result.takeIf { it >= 0 && positionMs < words[it].endMs } ?: -1
}

data class LyricsDocument(
    val mode: LyricsMode,
    val lines: List<LyricsLine> = emptyList(),
    val plainText: String? = null,
    val title: String? = null,
    val artist: String? = null,
    val source: LyricsSource = LyricsSource.Unknown,
    val copyrightHolder: String? = null,
    val instrumental: Boolean = false,
) {
    val isSynced: Boolean
        get() = mode == LyricsMode.Synced && lines.isNotEmpty() && lines.all { it.timestampMs != null }

    private val containsWords = lines.any { it.words.isNotEmpty() }
    val hasWordTimings: Boolean = isSynced && containsWords

    // A changed playback duration can trigger this fallback on repeated clock ticks. Reuse
    // the immutable demoted document instead of allocating every line each time.
    private val lineOnlyDocument: LyricsDocument by lazy {
        if (!containsWords) this else copy(lines = lines.map { it.copy(words = emptyList()) })
    }
    fun withoutWordTimings(): LyricsDocument = lineOnlyDocument

    /** Index of the line active at [positionMs], or -1 before the first line. */
    fun activeLineIndex(positionMs: Long): Int = activeLyricLineIndex(lines, positionMs)

    /** Text for the clipboard: timed lines joined by newlines, or the plain text. */
    fun copyText(): String = when {
        isSynced -> lines.joinToString("\n") { it.text }
        !plainText.isNullOrBlank() -> plainText.trim()
        else -> lines.joinToString("\n") { it.text }
    }
}

/**
 * Binary search for the last line whose timestamp is not after [positionMs].
 * The list must be sorted by timestamp and contain non-null timestamps (as produced by [LrcParser]).
 * No allocations are made.
 */
fun activeLyricLineIndex(lines: List<LyricsLine>, positionMs: Long): Int {
    if (lines.isEmpty()) return -1
    var low = 0
    var high = lines.lastIndex
    var result = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        val timestamp = lines[mid].timestampMs ?: return -1
        if (timestamp <= positionMs) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}

/** A track to look lyrics up for. Provider id is used for Yandex Music; other tracks use metadata. */
data class LyricsTrack(
    val title: String,
    val artist: String = "",
    val album: String? = null,
    val durationMs: Long? = null,
    val provider: Provider? = null,
    val providerId: String? = null,
    /** True only when the caller can prove public, non-private metadata. Defaults to deny. */
    val externalLookupPublic: Boolean = false,
) {
    val cacheKey: String
        get() {
            val id = providerId?.trim()?.substringBefore(':')
            if (provider != null && !id.isNullOrBlank()) return "p:${provider.name}:$id"
            val normalizedTitle = title.trim().lowercase().replace(Regex("\\s+"), " ")
            val normalizedArtist = artist.trim().lowercase().replace(Regex("\\s+"), " ")
            val seconds = durationMs?.takeIf { it > 0L }?.div(1000L) ?: 0L
            return "m:$normalizedTitle|$normalizedArtist|$seconds"
        }
}

sealed interface LyricsFetchResult {
    data class Found(val document: LyricsDocument) : LyricsFetchResult
    data object NotFound : LyricsFetchResult
    data class Error(val retryable: Boolean = true) : LyricsFetchResult
}

sealed interface LyricsLoadState {
    data object Loading : LyricsLoadState
    data class Ready(val document: LyricsDocument) : LyricsLoadState
    data object NotFound : LyricsLoadState
    data class Error(val retryable: Boolean = true) : LyricsLoadState
}

interface LyricsProvider {
    suspend fun fetch(track: LyricsTrack): LyricsFetchResult
}
