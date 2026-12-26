package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.MusicHttpOutcome
import com.beykus.beygram.kmp.music.MusicTransport
import io.ktor.http.HttpMethod
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull

/**
 * Public LRCLIB fallback (`https://lrclib.net`) for SoundCloud, local files and tracks whose
 * primary provider returned nothing. Every request has a bounded timeout; metadata is normalized
 * and candidates are matched by title, artist, version tags and duration.
 */
class LrcLibLyricsProvider(
    private val transport: MusicTransport,
    private val enabled: () -> Boolean = { true },
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
) : LyricsProvider {
    override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
        if (!enabled()) return LyricsFetchResult.NotFound
        val queries = LyricsQueryNormalizer.variants(track)
        if (queries.isEmpty()) return LyricsFetchResult.NotFound

        val primary = queries.first()
        var sawInvalid = false
        var sawRetryable = false

        when (val exact = get(BASE_URL + "/api/get", exactParams(primary))) {
            is HttpResult.Response -> when {
                exact.status in 200..299 -> {
                    val obj = runCatching { Json.parseToJsonElement(exact.body) as? JsonObject }.getOrNull()
                    if (obj == null) {
                        sawInvalid = true
                    } else {
                        parseRecord(obj, primary, track)?.let { return LyricsFetchResult.Found(it) }
                    }
                }
                exact.status == 404 -> Unit
                exact.status == 408 || exact.status == 429 || exact.status in 500..599 -> sawRetryable = true
                else -> sawInvalid = true
            }
            HttpResult.Network, HttpResult.Timeout -> return LyricsFetchResult.Error(retryable = true)
            HttpResult.Invalid -> sawInvalid = true
        }

        val searchRequests = buildList {
            for (query in queries.take(3)) {
                add(BASE_URL + "/api/search" to searchParams(query))
            }
            add(BASE_URL + "/api/search" to mapOf("q" to "${primary.title} ${primary.artist}".trim()))
        }.distinctBy { (url, params) -> url + "?" + params.entries.joinToString("&") { "${it.key}=${it.value}" } }

        for ((url, params) in searchRequests.take(MAX_SEARCH_REQUESTS)) {
            when (val response = get(url, params)) {
                is HttpResult.Response -> when {
                    response.status in 200..299 -> {
                        val array = runCatching { Json.parseToJsonElement(response.body) as? JsonArray }.getOrNull()
                        if (array == null) {
                            sawInvalid = true
                        } else {
                            var best: Pair<LyricsDocument, Float>? = null
                            for (element in array) {
                                val obj = element as? JsonObject ?: continue
                                val candidate = parseRecordWithScore(obj, primary, track) ?: continue
                                if (best == null || candidate.second > best.second) best = candidate
                            }
                            best?.let { return LyricsFetchResult.Found(it.first) }
                        }
                    }
                    response.status == 404 -> Unit
                    response.status == 408 || response.status == 429 || response.status in 500..599 ->
                        sawRetryable = true
                    else -> sawInvalid = true
                }
                HttpResult.Network, HttpResult.Timeout -> return LyricsFetchResult.Error(retryable = true)
                HttpResult.Invalid -> sawInvalid = true
            }
        }

        return when {
            sawRetryable -> LyricsFetchResult.Error(retryable = true)
            sawInvalid -> LyricsFetchResult.Error(retryable = false)
            else -> LyricsFetchResult.NotFound
        }
    }

    private sealed interface HttpResult {
        data class Response(val status: Int, val body: String) : HttpResult
        data object Network : HttpResult
        data object Timeout : HttpResult
        data object Invalid : HttpResult
    }

    private suspend fun get(url: String, params: Map<String, String>): HttpResult {
        val outcome = withTimeoutOrNull(timeoutMs) {
            transport.request(
                method = HttpMethod.Get,
                url = url,
                token = null,
                params = params,
                headers = LRCLIB_HEADERS,
                maxBytes = MAX_BYTES,
            )
        } ?: return HttpResult.Timeout
        return when (outcome) {
            MusicHttpOutcome.NetworkError, MusicHttpOutcome.RejectedToken -> HttpResult.Network
            is MusicHttpOutcome.Response ->
                if (outcome.truncated) HttpResult.Invalid
                else HttpResult.Response(outcome.status, outcome.body)
        }
    }

    private fun exactParams(query: LyricsQuery): Map<String, String> = buildMap {
        put("track_name", query.title)
        if (query.artist.isNotBlank()) put("artist_name", query.artist)
        query.album?.takeIf { it.isNotBlank() }?.let { put("album_name", it) }
        query.durationSeconds?.takeIf { it > 0 }?.let { put("duration", it.toString()) }
    }

    private fun searchParams(query: LyricsQuery): Map<String, String> = buildMap {
        put("track_name", query.title)
        if (query.artist.isNotBlank()) put("artist_name", query.artist)
        query.album?.takeIf { it.isNotBlank() }?.let { put("album_name", it) }
    }

    private fun parseRecord(obj: JsonObject, query: LyricsQuery, track: LyricsTrack): LyricsDocument? =
        parseRecordWithScore(obj, query, track)?.first

    private fun parseRecordWithScore(obj: JsonObject, query: LyricsQuery, track: LyricsTrack): Pair<LyricsDocument, Float>? {
        val title = obj.string("trackName") ?: obj.string("name") ?: return null
        val artist = obj.string("artistName").orEmpty()
        val album = obj.string("albumName")
        val durationMs = ((obj.double("duration") ?: 0.0) * 1_000.0).toLong().coerceAtLeast(0L)
        val instrumental = obj.bool("instrumental") == true
        val syncedRaw = obj.string("syncedLyrics")
        val plainRaw = obj.string("plainLyrics")
        val score = LyricsMatcher.score(
            query = query,
            candidateTitle = title,
            candidateArtist = artist,
            candidateDurationMs = durationMs,
            hasSynced = syncedRaw != null,
        ) ?: return null

        if (syncedRaw != null) {
            val parsed = LrcParser.parse(syncedRaw)
            if (parsed.mode == LyricsMode.Synced && parsed.lines.isNotEmpty()) {
                // Precise cues require a verified recording, not just an acceptable fuzzy text match.
                val verifiedRecording = !instrumental && LyricsMatcher.isSameTimedRecording(
                    track,query,title,artist,album,durationMs,
                )
                return LyricsDocument(
                    mode = LyricsMode.Synced,
                    lines = if (verifiedRecording) parsed.lines else parsed.lines.map { it.copy(words = emptyList()) },
                    title = title,
                    artist = artist,
                    source = LyricsSource.LrcLib,
                ) to score
            }
        }
        if (plainRaw != null) {
            val plain = LyricsQueryNormalizer.plainText(plainRaw)
            if (plain != null) {
                val lines = plain.lineSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .map { LyricsLine(timestampMs = null, text = it) }
                    .toList()
                return LyricsDocument(
                    mode = LyricsMode.Plain,
                    lines = lines,
                    plainText = plain,
                    title = title,
                    artist = artist,
                    source = LyricsSource.LrcLib,
                    instrumental = instrumental,
                ) to score
            }
        }
        if (instrumental) {
            return LyricsDocument(
                mode = LyricsMode.Instrumental,
                lines = emptyList(),
                title = title,
                artist = artist,
                source = LyricsSource.LrcLib,
                instrumental = true,
            ) to score
        }
        return null
    }

    private fun JsonObject.string(key: String): String? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive ?: return null
        return primitive.contentOrNull?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun JsonObject.double(key: String): Double? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.doubleOrNull
    }

    private fun JsonObject.bool(key: String): Boolean? {
        val element = this[key] ?: return null
        if (element is JsonNull) return null
        return (element as? JsonPrimitive)?.booleanOrNull
    }

    private companion object {
        const val BASE_URL = "https://lrclib.net"
        const val DEFAULT_TIMEOUT_MS = 8_000L
        const val MAX_BYTES = 512 * 1024
        const val MAX_SEARCH_REQUESTS = 4
        val LRCLIB_HEADERS = mapOf(
            "User-Agent" to "BeyGram-KMP (https://github.com/Beykus-Y/Beygram-KMP)",
            "Accept" to "application/json",
        )
    }
}
