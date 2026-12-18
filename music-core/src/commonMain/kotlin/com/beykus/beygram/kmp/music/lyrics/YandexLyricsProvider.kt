package com.beykus.beygram.kmp.music.lyrics

import com.beykus.beygram.kmp.music.MusicHttpOutcome
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.YANDEX_API_BASE
import com.beykus.beygram.kmp.music.YANDEX_API_HEADERS
import com.beykus.beygram.kmp.music.YandexSigning
import com.beykus.beygram.kmp.music.objOrNull
import com.beykus.beygram.kmp.music.platformTimeMillis
import com.beykus.beygram.kmp.music.textOrNull
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * Yandex Music lyrics provider ported from the reference client.
 *
 * The request is signed with `Base64(HMAC-SHA256(SIGN_KEY, trackId + timeStamp))`.
 * LRC is requested first; when it is missing or has no timed lines, a TEXT request follows.
 * The lyrics file is downloaded without the account token. A blank signing key sends no request.
 */
class YandexLyricsProvider(
    private val transport: MusicTransport,
    private val token: suspend () -> String?,
    private val signKey: () -> String,
    private val clock: () -> Long = { platformTimeMillis() },
) : LyricsProvider {
    override suspend fun fetch(track: LyricsTrack): LyricsFetchResult {
        if (track.provider != Provider.YANDEX) return LyricsFetchResult.NotFound
        val rawId = track.providerId?.trim().orEmpty()
        val trackId = rawId.substringBefore(':').trim()
        if (trackId.isEmpty() || !trackId.all { it.isLetterOrDigit() || it == '-' || it == '_' }) {
            return LyricsFetchResult.NotFound
        }
        val key = signKey()
        if (key.isBlank()) return LyricsFetchResult.NotFound
        val auth = token()?.takeIf { it.isNotBlank() } ?: return LyricsFetchResult.NotFound

        val synced = fetchFormat(trackId, auth, key, FORMAT_LRC, track)
        if (!synced.fallback) return synced.result
        val text = fetchFormat(trackId, auth, key, FORMAT_TEXT, track)
        return if (text.result is LyricsFetchResult.NotFound) synced.result else text.result
    }

    private data class Attempt(val result: LyricsFetchResult, val fallback: Boolean)

    private suspend fun fetchFormat(
        trackId: String,
        auth: String,
        key: String,
        format: String,
        track: LyricsTrack,
    ): Attempt {
        val timeStamp = (clock() / 1_000L).toString()
        val sign = YandexSigning.hmacSha256Base64(key, trackId + timeStamp)
        val outcome = transport.request(
            method = HttpMethod.Get,
            url = "$YANDEX_API_BASE/tracks/$trackId/lyrics",
            token = auth,
            params = mapOf("format" to format, "timeStamp" to timeStamp, "sign" to sign),
            headers = YANDEX_API_HEADERS,
            maxBytes = MAX_BYTES,
        )
        val response = when (outcome) {
            MusicHttpOutcome.NetworkError, MusicHttpOutcome.RejectedToken ->
                return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            is MusicHttpOutcome.Response -> outcome
        }
        if (response.truncated) return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
        when (response.status) {
            404 -> return Attempt(LyricsFetchResult.NotFound, fallback = format == FORMAT_LRC)
            401, 403 -> return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
            408, 429 -> return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            in 500..599 -> return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            !in 200..299 -> return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
        }
        val root = runCatching { Json.parseToJsonElement(response.body) as? JsonObject }.getOrNull()
        val info = root?.objOrNull("result")
        val link = info?.textOrNull("downloadUrl")
        if (link == null) {
            return Attempt(LyricsFetchResult.NotFound, fallback = format == FORMAT_LRC)
        }
        if (!link.startsWith("https://", ignoreCase = true) ||
            link.any { it.isWhitespace() || it.code < 0x20 }
        ) {
            return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
        }
        val holder = info.objOrNull("major")?.textOrNull("name")
        val fileOutcome = transport.request(
            method = HttpMethod.Get,
            url = link,
            token = null,
            headers = YANDEX_API_HEADERS,
            maxBytes = MAX_BYTES,
        )
        val file = when (fileOutcome) {
            MusicHttpOutcome.NetworkError, MusicHttpOutcome.RejectedToken ->
                return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            is MusicHttpOutcome.Response -> fileOutcome
        }
        if (file.truncated) return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
        when (file.status) {
            404 -> return Attempt(LyricsFetchResult.NotFound, fallback = format == FORMAT_LRC)
            401, 403 -> return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
            408, 429 -> return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            in 500..599 -> return Attempt(LyricsFetchResult.Error(retryable = true), fallback = false)
            !in 200..299 -> return Attempt(LyricsFetchResult.Error(retryable = false), fallback = false)
        }

        if (format == FORMAT_LRC) {
            val parsed = LrcParser.parse(file.body)
            if (parsed.mode == LyricsMode.Synced && parsed.lines.isNotEmpty()) {
                return Attempt(
                    LyricsFetchResult.Found(
                        LyricsDocument(
                            mode = LyricsMode.Synced,
                            lines = parsed.lines,
                            title = track.title,
                            artist = track.artist,
                            source = LyricsSource.YandexMusic,
                            copyrightHolder = holder,
                        ),
                    ),
                    fallback = false,
                )
            }
            return Attempt(LyricsFetchResult.NotFound, fallback = true)
        }

        val plain = LyricsQueryNormalizer.plainText(file.body)
            ?: return Attempt(LyricsFetchResult.NotFound, fallback = false)
        val lines = plain.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricsLine(timestampMs = null, text = it) }
            .toList()
        return Attempt(
            LyricsFetchResult.Found(
                LyricsDocument(
                    mode = LyricsMode.Plain,
                    lines = lines,
                    plainText = plain,
                    title = track.title,
                    artist = track.artist,
                    source = LyricsSource.YandexMusic,
                    copyrightHolder = holder,
                ),
            ),
            fallback = false,
        )
    }

    private companion object {
        const val FORMAT_LRC = "LRC"
        const val FORMAT_TEXT = "TEXT"
        const val MAX_BYTES = 512 * 1024
    }
}
