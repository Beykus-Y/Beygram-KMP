package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.Provider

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
)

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
