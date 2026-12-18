package com.beykus.beygram.kmp.music

import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Constants and pure helpers of the Yandex radio («Моя волна»). */
object YandexWave {
    const val MY_WAVE_SEED: String = "user:onyourwave"
    const val FROM: String = "radio-mobile-user-onyourwave"
    const val QUEUE_HINT: Int = 50

    fun myWaveSeeds(): List<String> = listOf(MY_WAVE_SEED)

    /** Queue id of a wave track: `id:albumId`, or the bare id when the track has no album. */
    fun queueId(track: Track): String =
        track.albumId?.takeIf { it.isNotBlank() }?.let { "${track.id.id}:$it" } ?: track.id.id

    /** Non-throwing variant for arbitrary tracks. */
    fun queueIdOf(track: Track): String = queueId(track)

    /** Most recent [QUEUE_HINT] already-heard queue ids, sent so the service avoids repeats. */
    fun queueHint(given: Collection<String>): List<String> = given.toList().takeLast(QUEUE_HINT)

    /** ISO 8601 UTC timestamp with milliseconds, such as `2024-01-01T00:00:00.123Z`. */
    fun isoTimestamp(ms: Long): String {
        val millis = ((ms % 1000L) + 1000L) % 1000L
        val totalSeconds = (ms - millis) / 1000L
        val days = totalSeconds / 86400L
        val secondOfDay = (totalSeconds - days * 86400L).let { if (it < 0) it + 86400L else it }
        val hour = secondOfDay / 3600L
        val minute = (secondOfDay % 3600L) / 60L
        val second = secondOfDay % 60L
        // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm), no platform date APIs.
        val z = days + 719468L
        val era = (if (z >= 0) z else z - 146096L) / 146097L
        val doe = z - era * 146097L
        val yoe = (doe - doe / 1460L + doe / 36524L - doe / 146096L) / 365L
        val y = yoe + era * 400L
        val doy = doe - (365L * yoe + yoe / 4L - yoe / 100L)
        val mp = (5L * doy + 2L) / 153L
        val day = doy - (153L * mp + 2L) / 5L + 1L
        val month = mp + if (mp < 10L) 3L else -9L
        val year = y + if (month <= 2L) 1L else 0L
        fun two(v: Long) = v.toString().padStart(2, '0')
        fun four(v: Long) = v.toString().padStart(4, '0')
        return "${four(year)}-${two(month)}-${two(day)}T${two(hour)}:${two(minute)}:${two(second)}.${millis.toString().padStart(3, '0')}Z"
    }
}

/** One radio feedback event. [timestampMs] is wall-clock time. */
data class YandexWaveEvent(
    val type: String,
    val timestampMs: Long,
    /** `id:albumId`; null only for [RADIO_STARTED]. */
    val trackId: String? = null,
    val playedSeconds: Double? = null,
) {
    fun toJsonObject(): JsonObject = buildJsonObject {
        put("type", type)
        put("timestamp", YandexWave.isoTimestamp(timestampMs))
        trackId?.takeIf { it.isNotBlank() }?.let { put("trackId", it) }
        playedSeconds?.let { put("totalPlayedSeconds", it) }
    }

    companion object {
        const val RADIO_STARTED = "radioStarted"
        const val TRACK_STARTED = "trackStarted"
        const val TRACK_FINISHED = "trackFinished"
        const val SKIP = "skip"
        const val LIKE = "like"
        const val UNLIKE = "unlike"

        fun radioStarted(timestampMs: Long) = YandexWaveEvent(RADIO_STARTED, timestampMs)
        fun trackStarted(timestampMs: Long, trackId: String) = YandexWaveEvent(TRACK_STARTED, timestampMs, trackId)
        fun trackFinished(timestampMs: Long, trackId: String, playedSeconds: Double) =
            YandexWaveEvent(TRACK_FINISHED, timestampMs, trackId, playedSeconds)
        fun skip(timestampMs: Long, trackId: String, playedSeconds: Double = 0.0) =
            YandexWaveEvent(SKIP, timestampMs, trackId, playedSeconds)
    }
}

data class YandexWaveBatch(
    val sessionId: String?,
    val batchId: String?,
    val tracks: List<Track>,
    val unknownSession: Boolean,
    val terminated: Boolean,
) {
    override fun toString(): String =
        "YandexWaveBatch(session=$sessionId, batch=$batchId, tracks=${tracks.size}, unknownSession=$unknownSession, terminated=$terminated)"
}

/** Radio session start/next/feedback against `/rotor/session/...`. Auth token comes from the host session. */
class YandexRadio(
    private val net: MusicTransport,
    private val token: suspend () -> String?,
) {
    suspend fun startMyWave(queue: List<String> = emptyList()): Lookup<YandexWaveBatch> =
        start(seeds = YandexWave.myWaveSeeds(), queue = queue)

    suspend fun start(
        seeds: List<String> = YandexWave.myWaveSeeds(),
        queue: List<String> = emptyList(),
    ): Lookup<YandexWaveBatch> {
        if (seeds.isEmpty() || seeds.any { it.isBlank() }) return Lookup.Invalid(null)
        val body = buildJsonObject {
            put("seeds", buildJsonArray { seeds.forEach { add(it) } })
            put("includeTracksInResponse", true)
            if (queue.isNotEmpty()) {
                put("queue", buildJsonArray { YandexWave.queueHint(queue).forEach { add(it) } })
            }
        }
        val response = postJson("/rotor/session/new", body)
        return when (response) {
            is Lookup.Found -> parseWaveBatch(response.value, requestedSessionId = null)
            is Lookup.Missing -> response
            is Lookup.Unauthorized -> response
            is Lookup.Retry -> response
            is Lookup.Invalid -> response
        }
    }

    suspend fun next(sessionId: String, queue: List<String> = emptyList()): Lookup<YandexWaveBatch> {
        if (!isSafeSessionId(sessionId)) return Lookup.Invalid(null)
        val body = buildJsonObject {
            put("queue", buildJsonArray { YandexWave.queueHint(queue).forEach { add(it) } })
        }
        val response = postJson("/rotor/session/$sessionId/tracks", body)
        return when (response) {
            is Lookup.Found -> parseWaveBatch(response.value, requestedSessionId = sessionId)
            is Lookup.Missing -> response
            is Lookup.Unauthorized -> response
            is Lookup.Retry -> response
            is Lookup.Invalid -> response
        }
    }

    suspend fun feedback(
        sessionId: String,
        event: YandexWaveEvent,
        batchId: String? = null,
    ): Lookup<Unit> {
        if (!isSafeSessionId(sessionId)) return Lookup.Invalid(null)
        val body = buildJsonObject {
            put("event", event.toJsonObject())
            batchId?.takeIf { it.isNotBlank() }?.let { put("batchId", it) }
            if (event.type == YandexWaveEvent.RADIO_STARTED) put("from", YandexWave.FROM)
        }
        val auth = token() ?: return Lookup.Unauthorized
        val outcome = net.request(
            method = HttpMethod.Post,
            url = "$YANDEX_API_BASE/rotor/session/$sessionId/feedback",
            token = auth,
            headers = YANDEX_API_HEADERS,
            body = body.toString(),
            contentType = ContentType.Application.Json,
        )
        outcome.failureLookup()?.let { return it }
        return Lookup.Found(Unit)
    }

    private suspend fun postJson(path: String, body: JsonObject): Lookup<JsonElement> {
        val auth = token() ?: return Lookup.Unauthorized
        val outcome = net.request(
            method = HttpMethod.Post,
            url = "$YANDEX_API_BASE$path",
            token = auth,
            headers = YANDEX_API_HEADERS,
            body = body.toString(),
            contentType = ContentType.Application.Json,
        )
        outcome.failureLookup()?.let { return it }
        val response = outcome as? MusicHttpOutcome.Response ?: return Lookup.Retry(null)
        return try {
            Lookup.Found(Json.parseToJsonElement(response.body))
        } catch (_: Exception) {
            Lookup.Invalid(response.status)
        }
    }

    private fun parseWaveBatch(response: JsonElement, requestedSessionId: String?): Lookup<YandexWaveBatch> {
        val root = response as? JsonObject ?: return Lookup.Invalid(null)
        val result = root.resultObject()
        val sessionId = result.textOrNull("radioSessionId") ?: requestedSessionId
        if (sessionId.isNullOrBlank()) return Lookup.Invalid(null)
        val sequence = result.arrayOrNull("sequence") ?: JsonArray(emptyList())
        val tracks = sequence.mapNotNull { entry ->
            val entryObj = entry as? JsonObject ?: return@mapNotNull null
            val trackObj = entryObj.objOrNull("track") ?: return@mapNotNull null
            parseWaveTrack(trackObj)
        }
        return Lookup.Found(
            YandexWaveBatch(
                sessionId = sessionId,
                batchId = result.textOrNull("batchId")?.takeIf { isSafeBatchId(it) },
                tracks = tracks,
                unknownSession = result.boolOrNull("unknownSession") == true,
                terminated = result.boolOrNull("terminated") == true,
            ),
        )
    }

    private fun parseWaveTrack(o: JsonObject): Track? {
        val id = o.textOrNull("id")?.takeIf { isSafeTrackId(it) } ?: return null
        val title = o.textOrNull("title") ?: return null
        if (o.boolOrNull("available") == false) return null
        val artists = o.arrayOrNull("artists")
            ?.mapNotNull { (it as? JsonObject)?.textOrNull("name") }
            .orEmpty()
        val album = o.arrayOrNull("albums")?.firstOrNull() as? JsonObject
        val albumId = album?.textOrNull("id")
        return Track(
            id = TrackId(Provider.YANDEX, id),
            title = title,
            artist = artists.joinToString(", "),
            durationMs = o.longOrNull("durationMs"),
            visibility = CatalogVisibility.UNKNOWN,
            albumId = albumId,
            artworkUrl = parseYandexCover(o.textOrNull("coverUri") ?: album?.textOrNull("coverUri")),
        )
    }

    private fun isSafeSessionId(value: String): Boolean =
        value.isNotBlank() && value.length <= 128 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

    private fun isSafeBatchId(value: String): Boolean =
        value.isNotBlank() && value.length <= 128 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '.' }

    private fun isSafeTrackId(value: String): Boolean =
        value.isNotBlank() && value.length <= 128 && value.all { it.isLetterOrDigit() || it == '-' || it == '_' }
}
