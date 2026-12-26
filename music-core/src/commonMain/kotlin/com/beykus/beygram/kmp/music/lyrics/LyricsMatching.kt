package com.beykus.beygram.kmp.music.lyrics

import kotlin.math.abs

internal data class LyricsQuery(
    val title: String,
    val artist: String,
    val album: String?,
    val durationSeconds: Int?,
)

/** Cleans provider metadata before sending it to a public lyrics catalog. */
internal object LyricsQueryNormalizer {
    private val extension = Regex("(?i)\\.(mp3|m4a|aac|ogg|opus|flac|wav|wma)$")
    private val technical = Regex("(?i)\\s*[\\[(]\\s*(?:\\d{2,4}\\s*kbps|mp3|flac|aac|opus)\\s*[\\])]\\s*$")
    private val versions = Regex(
        "(?i)\\s*[\\[(]\\s*(?:(?:slowed|speed(?:ed)?\\s*up|sped\\s*up|reverb|nightcore)\\s*(?:[+&,/-]\\s*)?)+[\\])]\\s*$",
    )
    private val bareVersion = Regex(
        "(?i)\\s+(?:-\\s*)?(?:(?:slowed|speed(?:ed)?\\s*up|sped\\s*up|reverb|nightcore)(?:\\s*[+&,/]\\s*|\\s*$))+$",
    )
    private val privateTokens = Regex("(?i)(?<![\\p{L}\\p{N}])(?:@[^\\s]+|https?://[^\\s]+|t\\.me/[^\\s]+)")
    private val dash = Regex("[‐‑‒–—−]")
    private val whitespace = Regex("\\s+")
    private val titleSeparator = Regex("\\s+[-–—]\\s+")

    /** Preserve every recording qualifier; only known filename/technical noise is removed. */
    fun titleWithQualifiers(raw: String): String {
        var value = raw.take(512)
            .replace(privateTokens, " ")
            .replace(dash, "-")
            .replace(extension, "")
            .replace(whitespace, " ")
            .trim()
        var previous: String
        do {
            previous = value
            value = value.replace(technical, "").trim()
        } while (value != previous)
        return value
    }

    fun cleanTitle(raw: String): String =
        titleWithQualifiers(raw).replace(versions, "").replace(bareVersion, "").trim()

    fun hasPrivateTokens(raw: String): Boolean = privateTokens.containsMatchIn(raw)

    fun cleanArtist(raw: String): String = raw.take(512)
        .replace(privateTokens, " ")
        .replace(dash, "-")
        .replace(whitespace, " ")
        .trim()

    fun plainText(raw: String): String? = raw.removePrefix("\uFEFF")
        .lineSequence()
        .map { it.trim() }
        .joinToString("\n")
        .replace(Regex("\\n{3,}"), "\n\n")
        .trim()
        .takeIf { it.isNotEmpty() }

    fun primary(track: LyricsTrack): LyricsQuery? {
        val title = cleanTitle(track.title)
        if (title.isBlank()) return null
        val artist = cleanArtist(track.artist)
        val album = track.album?.let(::cleanTitle)?.takeIf { it.isNotBlank() }
        val durationSeconds = track.durationMs
            ?.takeIf { it > 0L }
            ?.let { (it / 1000L).toInt() }
            ?.takeIf { it > 0 }
        return LyricsQuery(title, artist, album, durationSeconds)
    }

    /** Deterministic, bounded query variants. The original query is always first. */
    fun variants(track: LyricsTrack): List<LyricsQuery> {
        val base = primary(track) ?: return emptyList()
        val result = mutableListOf(base)
        val seen = mutableSetOf(key(base.title, base.artist))
        fun add(title: String, artist: String) {
            val t = cleanTitle(title)
            val a = cleanArtist(artist)
            if (t.isBlank() || !seen.add(key(t, a))) return
            result += base.copy(title = t, artist = a)
        }
        val parts = base.title.split(titleSeparator, limit = 2)
        if (parts.size == 2) {
            add(parts[1], parts[0])
            add(parts[0], parts[1])
        }
        val stripped = base.title.replace(versions, "").replace(bareVersion, "").trim()
        add(stripped, base.artist)
        if (base.artist.isNotBlank()) add(base.title, "")
        return result.take(6)
    }

    private fun key(title: String, artist: String): String =
        "${title.lowercase()}\u0000${artist.lowercase()}"
}

/** Lightweight matcher ported from the reference client. Rejects wrong versions and durations. */
internal object LyricsMatcher {
    private val versionTags = listOf(
        "live", "remix", "cover", "instrumental", "karaoke", "acoustic",
        "sped up", "slowed", "remaster", "remastered", "radio edit",
        "extended", "explicit", "clean version", "demo",
    )
    private val bracketed = Regex("[\\[({][^\\])}]*[\\])}]")
    private val artistSeparator = Regex(
        "(?i)\\s*(?:,|&|;|\\+|\\bfeat\\b\\.?|\\bft\\b\\.?|\\bwith\\b|\\bx\\b)\\s*",
    )

    fun normalize(text: String): String {
        val noBrackets = bracketed.replace(text.lowercase(), " ")
        val builder = StringBuilder(noBrackets.length)
        for (ch in noBrackets) {
            builder.append(if (ch.isLetterOrDigit() || ch.isWhitespace()) ch else ' ')
        }
        return builder.toString().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    }

    fun detectVersionTags(text: String): Set<String> {
        val words = " " + text.lowercase().replace(Regex("[^a-z0-9]+"), " ").trim() + " "
        return versionTags.filterTo(LinkedHashSet()) { tag -> " $tag " in words }
    }

    fun hasConflictingVersion(queryTitle: String, candidateTitle: String): Boolean =
        detectVersionTags(queryTitle) != detectVersionTags(candidateTitle)

    /** Same recording is a stricter contract for word cues than the ordinary text match. */
    fun isSameTimedRecording(
        track: LyricsTrack,
        query: LyricsQuery,
        candidateTitle: String,
        candidateArtist: String,
        candidateAlbum: String?,
        candidateDurationMs: Long,
    ): Boolean {
        val duration = track.durationMs?.takeIf { it > 0L } ?: return false
        if (candidateDurationMs <= 0L || abs(duration-candidateDurationMs) > 2_000L) return false
        // Unlike the ordinary text matcher, do not erase bracket contents or use token overlap /
        // primary-artist matching. Unknown editions and featured artists can identify a different recording.
        // Overlong metadata was truncated for the search; it cannot establish exact cue authority.
        if (listOf(track.title,track.artist,track.album.orEmpty(),candidateTitle,candidateArtist,candidateAlbum.orEmpty())
                .any { it.length > 512 || LyricsQueryNormalizer.hasPrivateTokens(it) }) return false
        fun precise(value: String): String = value.lowercase()
            .replace(Regex("""\bfeat\."""),"feat ")
            .map { if (it.isWhitespace() || it in "()[]{}") ' ' else it }.joinToString("")
            .replace(Regex("\\s+")," ").trim()
        val actualTitle = precise(LyricsQueryNormalizer.titleWithQualifiers(track.title))
        val foundTitle = precise(LyricsQueryNormalizer.titleWithQualifiers(candidateTitle))
        val actualArtist = precise(LyricsQueryNormalizer.cleanArtist(track.artist))
        val foundArtist = precise(LyricsQueryNormalizer.cleanArtist(candidateArtist))
        if (actualTitle.isBlank() || actualTitle != foundTitle || actualArtist.isBlank() || actualArtist != foundArtist) return false
        // Search variants may strip a speed/version qualifier; that never establishes precise timing.
        if (precise(LyricsQueryNormalizer.titleWithQualifiers(query.title)) != actualTitle ||
            precise(LyricsQueryNormalizer.cleanArtist(query.artist)) != actualArtist) return false
        val actualAlbum = track.album?.let { precise(LyricsQueryNormalizer.titleWithQualifiers(it)) }.orEmpty()
        val foundAlbum = candidateAlbum?.let { precise(LyricsQueryNormalizer.titleWithQualifiers(it)) }.orEmpty()
        return actualAlbum.isEmpty() || foundAlbum.isEmpty() || actualAlbum == foundAlbum
    }

    fun isDurationCompatible(queryDurationMs: Long, candidateDurationMs: Long): Boolean {
        if (queryDurationMs <= 0L || candidateDurationMs <= 0L) return true
        val tolerance = maxOf(2_000L, (queryDurationMs * 0.02).toLong())
        return abs(queryDurationMs - candidateDurationMs) <= tolerance
    }

    fun isArtistCompatible(queryArtist: String, candidateArtist: String): Boolean {
        val query = normalize(queryArtist)
        val candidate = normalize(candidateArtist)
        if (query.isEmpty() || candidate.isEmpty()) return false
        if (isTokenCompatible(query, candidate)) return true
        val queryPrimary = normalize(primaryArtist(queryArtist))
        val candidatePrimary = normalize(primaryArtist(candidateArtist))
        return queryPrimary.isNotEmpty() && queryPrimary == candidatePrimary
    }

    private fun primaryArtist(raw: String): String =
        raw.split(artistSeparator).firstOrNull { it.isNotBlank() }.orEmpty().trim()

    private fun isTokenCompatible(query: String, candidate: String): Boolean {
        if (query == candidate) return true
        if (query.length < 4 || candidate.length < 4) return false
        val qTokens = query.split(' ').filter { it.isNotEmpty() }.toSet()
        val cTokens = candidate.split(' ').filter { it.isNotEmpty() }.toSet()
        if (qTokens.isEmpty() || cTokens.isEmpty()) return false
        val overlap = qTokens.intersect(cTokens).size.toFloat() / maxOf(qTokens.size, cTokens.size)
        return overlap >= 0.8f
    }

    fun score(
        query: LyricsQuery,
        candidateTitle: String,
        candidateArtist: String,
        candidateDurationMs: Long,
        hasSynced: Boolean,
    ): Float? {
        val qTitle = normalize(query.title)
        val cTitle = normalize(candidateTitle)
        if (qTitle.isEmpty() || cTitle.isEmpty()) return null
        if (hasConflictingVersion(query.title, candidateTitle)) return null
        if (!isTokenCompatible(qTitle, cTitle)) return null
        val qArtist = normalize(query.artist)
        if (qArtist.isNotEmpty()) {
            if (!isArtistCompatible(query.artist, candidateArtist)) return null
        } else if (qTitle != cTitle) {
            return null
        }
        val queryDurationMs = (query.durationSeconds ?: 0).coerceAtLeast(0) * 1_000L
        if (!isDurationCompatible(queryDurationMs, candidateDurationMs)) return null
        var score = if (hasSynced) 0.6f else 0.3f
        if (qTitle == cTitle) score += 0.2f
        if (qArtist.isNotEmpty() && qArtist == normalize(candidateArtist)) score += 0.15f
        if (queryDurationMs > 0L && candidateDurationMs > 0L &&
            abs(queryDurationMs - candidateDurationMs) <= 1_000L
        ) {
            score += 0.05f
        }
        return score.coerceIn(0f, 1f)
    }
}
