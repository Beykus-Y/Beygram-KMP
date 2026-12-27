package com.beykus.beygram.kmp.music

import io.ktor.http.HttpMethod
import io.ktor.http.Url
import io.ktor.http.URLProtocol
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Instant
import kotlin.time.TimeSource
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal const val SOUNDCLOUD_API_BASE = "https://api-v2.soundcloud.com"
private const val SOUNDCLOUD_HOME = "https://soundcloud.com/"
private const val SOUNDCLOUD_CLIENT_ID_TTL_MS = 12L * 60 * 60 * 1000
private const val SOUNDCLOUD_CLIENT_ID_RETRY_MS = 30_000L
private const val SOUNDCLOUD_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36"
private const val SOUNDCLOUD_MAX_IDS = 50
private const val SOUNDCLOUD_RESOLVE_DEADLINE_MS = 18_000L
private const val SOUNDCLOUD_RETRY_DELAY_MS = 350L
private const val SOUNDCLOUD_MAX_RETRY_AFTER_MS = 24 * 60 * 60 * 1_000L

private fun soundCloudMonotonicClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}

/** Process playback-only rate gate, as in Android stable. Anonymous catalog
 * browsing and the other music providers never consult it. */
internal class SoundCloudPlaybackRateLimit(private val now: () -> Long) {
    private val deadline = MutableStateFlow(0L)

    fun remainingMs(): Long {
        val time = now().coerceAtLeast(0L)
        val until = deadline.value
        return if (until > time) until-time else 0L
    }

    fun record(wait: Long) {
        val time = now().coerceAtLeast(0L)
        val until = if (time > Long.MAX_VALUE-wait) Long.MAX_VALUE else time+wait
        deadline.update { maxOf(it,until) }
    }
}

private val appSoundCloudPlaybackRateLimit = SoundCloudPlaybackRateLimit(soundCloudMonotonicClock())


/** RFC 9110 delta-seconds or IMF-fixdate. Never retain/log the raw header. */
internal fun soundCloudRetryAfterMs(header: String?, wallMs: Long): Long? {
    val value = header?.trim()?.takeIf { it.isNotEmpty() && it.length <= 128 } ?: return null
    if (value.all { it in '0'..'9' }) {
        var seconds = 0L
        val max = SOUNDCLOUD_MAX_RETRY_AFTER_MS/1_000L
        for (c in value) seconds = (seconds*10+(c-'0')).coerceAtMost(max)
        return seconds*1_000L
    }
    val parts = Regex("[A-Za-z]{3}, ([0-9]{1,2}) ([A-Za-z]{3}) ([0-9]{4}) ([0-9]{2}:[0-9]{2}:[0-9]{2}) GMT")
        .matchEntire(value)?.groupValues ?: return null
    val month = listOf("Jan","Feb","Mar","Apr","May","Jun","Jul","Aug","Sep","Oct","Nov","Dec").indexOf(parts[2])+1
    if (month == 0) return null
    val target = try {
        Instant.parse("${parts[3]}-${month.toString().padStart(2,'0')}-${parts[1].padStart(2,'0')}T${parts[4]}Z").toEpochMilliseconds()
    } catch (_: IllegalArgumentException) { return null }
    return when {
        target <= wallMs -> 0L
        wallMs < 0 && target > Long.MAX_VALUE+wallMs -> SOUNDCLOUD_MAX_RETRY_AFTER_MS
        else -> (target-wallMs).coerceAtMost(SOUNDCLOUD_MAX_RETRY_AFTER_MS)
    }
}

private val SOUNDCLOUD_API_HEADERS = mapOf(
    "User-Agent" to SOUNDCLOUD_UA,
    "Accept-Language" to "en-US,en;q=0.9",
)
private val SOUNDCLOUD_HOME_HEADERS = mapOf(
    "User-Agent" to SOUNDCLOUD_UA,
    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language" to "en-US,en;q=0.9",
)

/** Public headers required by SoundCloud's signed media CDN. Never contains credentials. */
private val SOUNDCLOUD_STREAM_HEADERS = mapOf(
    "Referer" to "https://soundcloud.com/",
    "User-Agent" to SOUNDCLOUD_UA,
)

private val CLIENT_ID_REGEX = Regex(
    "\"hydratable\"\\s*:\\s*\"apiClient\"\\s*,\\s*\"data\"\\s*:\\s*\\{\\s*\"id\"\\s*:\\s*\"([^\"]+)\"",
)
private val NUMERIC_ID = Regex("[0-9]{1,20}")
private val SYSTEM_PLAYLIST_URN = Regex("soundcloud:system-playlists:[A-Za-z0-9:_-]{1,160}")
private data class PlaylistTrackEntry(val id: String, val track: SoundCloudTrack?)

data class SoundCloudTrack(
    /** Numeric SoundCloud track id. */
    val id: String,
    val urn: String? = null,
    val title: String,
    val artist: String,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val genre: String? = null,
    val policy: String? = null,
    val streamable: Boolean = true,
    val playable: Boolean = false,
    val permalinkUrl: String? = null,
    val waveformUrl: String? = null,
    val userId: Long? = null,
    val description: String? = null,
    val visibility: CatalogVisibility = CatalogVisibility.UNKNOWN,
)

data class SoundCloudPlaylist(
    /** Numeric playlist id, or the system-playlist URN when no numeric id exists. */
    val id: String,
    val title: String,
    val artist: String,
    val trackCount: Int = 0,
    val durationMs: Long? = null,
    val artworkUrl: String? = null,
    val permalinkUrl: String? = null,
    val isAlbum: Boolean = false,
    val tracks: List<SoundCloudTrack> = emptyList(),
)

data class SoundCloudUser(
    val id: Long,
    val username: String,
    val trackCount: Int = 0,
    val permalinkUrl: String? = null,
    val avatarUrl: String? = null,
)

data class SoundCloudPage<T>(
    val items: List<T>,
    val nextHref: String? = null,
)

sealed interface SoundCloudResolved {
    data class Track(val track: SoundCloudTrack) : SoundCloudResolved
    data class Playlist(val playlist: SoundCloudPlaylist) : SoundCloudResolved
    data class User(val user: SoundCloudUser) : SoundCloudResolved
    data class SystemPlaylist(val playlist: SoundCloudPlaylist) : SoundCloudResolved
}

/**
 * Anonymous SoundCloud API v2 client (KMP): scrapes and refreshes the public web `client_id`,
 * searches tracks/playlists, resolves playlists/users/likes/related/charts and resolves
 * HLS or progressive media URLs. No account token or manual token input is required.
 *
 * Secret-free diagnostics: [clientId] and signed media URLs are never printed.
 */
class SoundCloudClient internal constructor(
    private val net: MusicTransport,
    private val now: () -> Long,
    private val playbackRateLimit: SoundCloudPlaybackRateLimit,
) {
    constructor(net: MusicTransport, now: () -> Long = { platformTimeMillis() }) :
        this(net,now,appSoundCloudPlaybackRateLimit)

    internal constructor(net: MusicTransport, now: () -> Long, playbackNow: () -> Long) :
        this(net,now,SoundCloudPlaybackRateLimit(playbackNow))

    private fun playbackCooldown(): Lookup.Retry? {
        val left = playbackRateLimit.remainingMs()
        return if (left > 0) Lookup.Retry(429,(left/1_000L + if (left%1_000L!=0L) 1 else 0).toString())
            else null
    }

    private fun playbackRateLimited(header: String?): Lookup.Retry {
        val wait = (soundCloudRetryAfterMs(header,now()) ?: 2_000L).coerceIn(1_000L,SOUNDCLOUD_MAX_RETRY_AFTER_MS)
        playbackRateLimit.record(wait)
        return playbackCooldown() ?: Lookup.Retry(429)
    }
    private val clientIdMutex = Mutex()
    private var cachedClientId: String? = null
    private var cachedAtMs: Long = 0L
    private var lastFetchAttemptMs: Long = Long.MIN_VALUE

    /** Returns the cached public web client_id, fetching it from soundcloud.com when needed. */
    suspend fun clientId(): String? = ensureClientId(forceRefresh = false)

    private suspend fun ensureClientId(forceRefresh: Boolean, playback: Boolean = false): String? = clientIdMutex.withLock {
        val time = now()
        val cached = cachedClientId
        val freshCache = cached != null && time - cachedAtMs in 0 until SOUNDCLOUD_CLIENT_ID_TTL_MS
        if (!forceRefresh && freshCache) return cached
        val sinceAttempt = if (lastFetchAttemptMs == Long.MIN_VALUE) Long.MAX_VALUE else time - lastFetchAttemptMs
        if (sinceAttempt in 0 until SOUNDCLOUD_CLIENT_ID_RETRY_MS) {
            // Respect the refresh cooldown; reuse the previous id if we have one.
            return if (cached != null) cached else null
        }
        lastFetchAttemptMs = time
        val fetched = fetchClientId(playback)
        if (fetched != null) {
            cachedClientId = fetched
            cachedAtMs = time
            return fetched
        }
        cached
    }

    private suspend fun fetchClientId(playback: Boolean): String? {
        // Some networks reset TLS on the bare SNI; the Host-header workaround from the reverse notes
        // is tried after the direct request.
        val attempts = listOf(
            SOUNDCLOUD_HOME to SOUNDCLOUD_HOME_HEADERS,
            "https://www.soundcloud.com/" to SOUNDCLOUD_HOME_HEADERS + ("Host" to "soundcloud.com"),
            "https://m.soundcloud.com/" to SOUNDCLOUD_HOME_HEADERS + ("Host" to "soundcloud.com"),
        )
        for ((url, headers) in attempts) {
            if (playback && playbackCooldown()!=null) return null
            val outcome = net.request(
                method = HttpMethod.Get,
                url = url,
                token = null,
                headers = headers,
                maxBytes = 2 * 1024 * 1024,
            )
            if (playback && outcome is MusicHttpOutcome.Response && outcome.status == 429) {
                playbackRateLimited(outcome.retryAfter)
                return null
            }
            if (outcome is MusicHttpOutcome.Response && !outcome.truncated && outcome.status in 200..299) {
                parseSoundCloudClientId(outcome.body)?.let { return it }
            }
        }
        return null
    }

    suspend fun searchTracks(query: String, limit: Int = 30, offset: Int = 0): Lookup<List<SoundCloudTrack>> {
        val q = query.trim()
        if (q.isEmpty()) return Lookup.Found(emptyList())
        val params = mapOf(
            "q" to q,
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        )
        return apiRead("/search/tracks", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            parseTrackCollection(collection)
        }
    }

    suspend fun searchPlaylists(query: String, limit: Int = 20, offset: Int = 0): Lookup<List<SoundCloudPlaylist>> {
        val q = query.trim()
        if (q.isEmpty()) return Lookup.Found(emptyList())
        val params = mapOf(
            "q" to q,
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        )
        return apiRead("/search/playlists", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            collection.mapNotNull { entry ->
                val o = entry as? JsonObject ?: return@mapNotNull null
                parsePlaylist(o, includeTracks = false)
            }
        }
    }

    suspend fun searchUsers(query: String, limit: Int = 20, offset: Int = 0): Lookup<List<SoundCloudUser>> {
        val q = query.trim()
        if (q.isEmpty()) return Lookup.Found(emptyList())
        val params = mapOf(
            "q" to q,
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        )
        return apiRead("/search/users", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            collection.mapNotNull { parseUser(it as? JsonObject) }
        }
    }

    /** Full track object (`/tracks/{id}`), including policy/stream metadata. */
    suspend fun track(trackId: String): Lookup<SoundCloudTrack> {
        val id = numericTrackId(trackId) ?: return Lookup.Invalid(null)
        return apiRead("/tracks/$id", emptyMap()).parseJson { json ->
            parseTrack(json as? JsonObject ?: throw IllegalArgumentException("Expected track"))
                ?: throw IllegalArgumentException("Invalid track")
        }
    }

    /** Full playlist or system playlist, with authored positions preserved while hydrating stubs. */
    suspend fun playlist(playlistId: String): Lookup<SoundCloudPlaylist> {
        val system = SYSTEM_PLAYLIST_URN.matches(playlistId)
        val route = if (system) "/system-playlists/$playlistId" else {
            val id = numericPlaylistId(playlistId) ?: return Lookup.Invalid(null)
            "/playlists/$id"
        }
        val root = when (val response = apiRead(route, emptyMap())) {
            is Lookup.Found -> response.value as? JsonObject ?: return Lookup.Invalid(null)
            is Lookup.Missing -> return response
            is Lookup.Unauthorized -> return response
            is Lookup.Retry -> return response
            is Lookup.Invalid -> return response
        }
        return hydratePlaylist(root, system)
    }

    private suspend fun hydratePlaylist(root: JsonObject, system: Boolean): Lookup<SoundCloudPlaylist> {
        val base = parsePlaylist(root, includeTracks = false, system = system) ?: return Lookup.Invalid(null)
        // Each authored position may contain a full track, a numeric id or a nested track stub.
        val entries = root.arrayOrNull("tracks").orEmpty().mapNotNull { entry ->
            val obj = entry as? JsonObject
            val candidate = obj?.objOrNull("track") ?: obj
            val inline = parseTrack(candidate)
            val id = inline?.id ?: candidate?.let(::extractTrackId) ?: extractTrackId(entry)
            id?.takeIf { value -> value.any { it != '0' } }?.let { PlaylistTrackEntry(it, inline) }
        }
        val inline = entries.mapNotNull { it.track }.associateBy { it.id }
        val missing = entries.map { it.id }.distinct().filterNot(inline::containsKey)
        val fetched = when (val result = fetchTracksByIds(missing)) {
            is Lookup.Found -> result.value
            is Lookup.Missing -> return result
            is Lookup.Unauthorized -> return result
            is Lookup.Retry -> return result
            is Lookup.Invalid -> return result
        }
        val ordered = entries.mapNotNull { it.track ?: inline[it.id] ?: fetched[it.id] }
            .filter { it.playable }.distinctBy { it.id }
        return Lookup.Found(base.copy(tracks = ordered))
    }

    /** Resolves a SoundCloud URL through `/resolve?url=`. */
    suspend fun resolveUrl(rawUrl: String): Lookup<SoundCloudResolved> {
        val canonical = normalizeSoundCloudUrl(rawUrl) ?: return Lookup.Invalid(null)
        val response = apiRead("/resolve", mapOf("url" to canonical))
        val json = when (response) {
            is Lookup.Found -> response.value
            is Lookup.Missing -> return response
            is Lookup.Unauthorized -> return response
            is Lookup.Retry -> return response
            is Lookup.Invalid -> return response
        }
        val root = json as? JsonObject ?: return Lookup.Invalid(null)
        return when (root.textOrNull("kind")?.lowercase()) {
            "track" -> parseTrack(root)?.let { Lookup.Found(SoundCloudResolved.Track(it)) } ?: Lookup.Invalid(null)
            "playlist", "system-playlist" -> {
                val system = root.textOrNull("kind")?.lowercase() == "system-playlist"
                when (val hydrated = hydratePlaylist(root, system)) {
                    is Lookup.Found -> Lookup.Found(
                        if (system) SoundCloudResolved.SystemPlaylist(hydrated.value)
                        else SoundCloudResolved.Playlist(hydrated.value),
                    )
                    is Lookup.Missing -> hydrated
                    is Lookup.Unauthorized -> hydrated
                    is Lookup.Retry -> hydrated
                    is Lookup.Invalid -> hydrated
                }
            }
            "user" -> parseUser(root)?.let { Lookup.Found(SoundCloudResolved.User(it)) } ?: Lookup.Invalid(null)
            else -> Lookup.Missing
        }
    }

    /** Resolves a playable HLS or progressive media stream, retrying with a refreshed client_id. */
    suspend fun resolveStream(id: TrackId): Lookup<PlaybackStream> {
        if (id.provider != Provider.SOUNDCLOUD) return Lookup.Invalid(null)
        return resolveStream(id.id)
    }

    suspend fun resolveStream(trackId: String): Lookup<PlaybackStream> {
        val numeric = numericTrackId(trackId) ?: return Lookup.Invalid(null)
        return withTimeoutOrNull(SOUNDCLOUD_RESOLVE_DEADLINE_MS) {
            playbackCooldown()?.let { return@withTimeoutOrNull it }
            val first = resolveStreamOnce(numeric)
            // Stable Android retries a network/server failure once, never a
            // blocked track, missing rendition, auth failure or rate limit.
            if (first is Lookup.Retry && (first.status == null || first.status == 408 ||
                    first.status == 425 || first.status?.let { it in 500..599 } == true)) {
                delay(SOUNDCLOUD_RETRY_DELAY_MS)
                playbackCooldown() ?: resolveStreamOnce(numeric)
            } else first
        } ?: Lookup.Retry(null)
    }

    private suspend fun resolveStreamOnce(numeric: String): Lookup<PlaybackStream> {
        val response = apiRead("/tracks/$numeric", emptyMap(), playback = true)
        val json = when (response) {
            is Lookup.Found -> response.value
            is Lookup.Missing -> return response
            is Lookup.Unauthorized -> return response
            is Lookup.Retry -> return response
            is Lookup.Invalid -> return response
        }
        val root = json as? JsonObject ?: return Lookup.Invalid(null)
        val policy = root.textOrNull("policy")?.uppercase() ?: "ALLOW"
        if (policy == "BLOCK" || policy !in setOf("ALLOW", "SNIP")) return Lookup.Missing
        if (root.boolOrNull("streamable") == false) return Lookup.Missing
        val previewOnly = policy == "SNIP"
        val transcodings = root.objOrNull("media")?.arrayOrNull("transcodings")
            ?: return Lookup.Missing
        val candidates = transcodings.mapNotNull { element ->
            val o = element as? JsonObject ?: return@mapNotNull null
            val url = o.textOrNull("url") ?: return@mapNotNull null
            val transcodingUrl = runCatching { Url(url) }.getOrNull() ?: return@mapNotNull null
            if (transcodingUrl.protocol != URLProtocol.HTTPS || transcodingUrl.host != "api-v2.soundcloud.com" ||
                transcodingUrl.user != null || transcodingUrl.password != null || transcodingUrl.port != 443 ||
                transcodingUrl.fragment.isNotEmpty()
            ) return@mapNotNull null
            val protocol = o.objOrNull("format")?.textOrNull("protocol")?.lowercase()
                ?: when {
                    transcodingUrl.encodedPath.endsWith("/hls") -> "hls"
                    transcodingUrl.encodedPath.endsWith("/progressive") -> "progressive"
                    else -> return@mapNotNull null
                }
            if (protocol != "hls" && protocol != "progressive") return@mapNotNull null
            val preset = o.textOrNull("preset").orEmpty().lowercase()
            if (preset == "abr_sq") return@mapNotNull null
            val snipped = o.boolOrNull("snipped") == true || "/preview" in transcodingUrl.encodedPath
            if (!previewOnly && snipped) return@mapNotNull null
            if (previewOnly && !snipped) return@mapNotNull null
            Transcoding(url, protocol, preset, snipped)
        }
        val chosen = candidates.sortedWith(
            compareBy<Transcoding> { if (it.protocol == "progressive") 0 else 1 }
                .thenBy { presetRank(it.preset) }
                .thenBy { it.url },
        ).firstOrNull() ?: return Lookup.Missing
        if (!previewOnly && chosen.snipped) return Lookup.Missing
        val auth = root.textOrNull("track_authorization")
        val transcodingParams = if (auth != null) mapOf("track_authorization" to auth) else emptyMap()
        val resolved = apiRead(chosen.url, transcodingParams, playback = true)
        val resolvedJson = when (resolved) {
            is Lookup.Found -> resolved.value
            // Metadata proved the track exists; a missing selected rendition
            // is not a track-level absence and is not auto-retried.
            is Lookup.Missing -> return Lookup.Retry(404)
            is Lookup.Unauthorized -> return resolved
            is Lookup.Retry -> return resolved
            is Lookup.Invalid -> return resolved
        }
        val signedUrl = (resolvedJson as? JsonObject)?.textOrNull("url") ?: return Lookup.Invalid(null)
        if (!isAllowedSoundCloudMediaUrl(signedUrl)) return Lookup.Invalid(null)
        return Lookup.Found(
            PlaybackStream(
                url = signedUrl,
                isHls = chosen.protocol == "hls",
                previewOnly = previewOnly,
                headers = SOUNDCLOUD_STREAM_HEADERS,
            ),
        )
    }

    suspend fun related(trackId: String, limit: Int = 20, offset: Int = 0): Lookup<List<SoundCloudTrack>> {
        val id = numericTrackId(trackId) ?: return Lookup.Invalid(null)
        val params = mapOf(
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        )
        return apiRead("/tracks/$id/related", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            parseTrackCollection(collection, unwrapTrack = true)
        }
    }

    suspend fun charts(limit: Int = 20, offset: Int = 0): Lookup<List<SoundCloudTrack>> {
        val params = mapOf(
            "kind" to "trending",
            "genre" to "soundcloud:genres:all-music",
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to (offset.coerceAtLeast(0) / 10 * 10).toString(),
        )
        return apiRead("/charts", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            parseTrackCollection(collection, unwrapTrack = true)
        }
    }

    suspend fun userTracks(userId: Long, limit: Int = 20, nextHref: String? = null): Lookup<SoundCloudPage<SoundCloudTrack>> {
        if (userId <= 0L) return Lookup.Invalid(null)
        val response = if (nextHref != null) {
            readAbsoluteApi(nextHref, emptyMap())
        } else {
            apiRead("/users/$userId/tracks", mapOf("limit" to limit.coerceIn(1, 50).toString()))
        }
        return response.parseJson { json -> parseTrackPage(json) }
    }

    suspend fun userPlaylists(userId: Long, limit: Int = 20, offset: Int = 0): Lookup<List<SoundCloudPlaylist>> {
        if (userId <= 0L) return Lookup.Invalid(null)
        val params = mapOf(
            "limit" to limit.coerceIn(1, 50).toString(),
            "offset" to offset.coerceAtLeast(0).toString(),
        )
        return apiRead("/users/$userId/playlists", params).parseJson { json ->
            val collection = (json as? JsonObject)?.arrayOrNull("collection")
                ?: throw IllegalArgumentException("Missing collection")
            collection.mapNotNull { parsePlaylist(it as? JsonObject, includeTracks = false) }
        }
    }

    /** Public likes of a user (`GET /users/{id}/likes`); hidden likes simply return empty. */
    suspend fun userLikes(userId: Long, limit: Int = 20, nextHref: String? = null): Lookup<SoundCloudPage<SoundCloudTrack>> {
        if (userId <= 0L) return Lookup.Invalid(null)
        val response = if (nextHref != null) {
            readAbsoluteApi(nextHref, emptyMap())
        } else {
            apiRead("/users/$userId/likes", mapOf("limit" to limit.coerceIn(1, 50).toString()))
        }
        return response.parseJson { json -> parseTrackPage(json, fromLikes = true) }
    }

    suspend fun user(userId: Long): Lookup<SoundCloudUser> {
        if (userId <= 0L) return Lookup.Invalid(null)
        return apiRead("/users/$userId", emptyMap()).parseJson { json ->
            parseUser(json as? JsonObject) ?: throw IllegalArgumentException("Invalid user")
        }
    }

    private suspend fun apiRead(
        pathOrUrl: String,
        params: Map<String, String>,
        refreshOnMissing: Boolean = false,
        playback: Boolean = false,
    ): Lookup<JsonElement> {
        val url = if (pathOrUrl.startsWith("https://")) pathOrUrl else "$SOUNDCLOUD_API_BASE$pathOrUrl"
        if (playback) playbackCooldown()?.let { return it }
        val cid = ensureClientId(forceRefresh = false,playback=playback)
            ?: return (if (playback) playbackCooldown() else null) ?: Lookup.Retry(null)
        suspend fun attempt(clientId: String): Lookup<JsonElement> {
            if (playback) playbackCooldown()?.let { return it }
            val result = net.read(url, params + ("client_id" to clientId), token = null, headers = SOUNDCLOUD_API_HEADERS)
            return when {
                playback && result is Lookup.Retry && result.status == 429 -> playbackRateLimited(result.retryAfter)
                playback && result is Lookup.Invalid && result.status == 410 -> Lookup.Missing
                playback && result is Lookup.Invalid && result.status == 425 -> Lookup.Retry(425)
                else -> result
            }
        }
        val first = attempt(cid)
        val refresh = first is Lookup.Unauthorized || (refreshOnMissing && first is Lookup.Missing)
        if (!refresh) return first
        val fresh = ensureClientId(forceRefresh = true,playback=playback)
            ?: return (if (playback) playbackCooldown() else null) ?: first
        if (playback) playbackCooldown()?.let { return it }
        if (fresh == cid) return first
        return attempt(fresh)
    }

    private suspend fun readAbsoluteApi(rawUrl: String, extraParams: Map<String, String>): Lookup<JsonElement> {
        val url = runCatching { Url(rawUrl) }.getOrNull() ?: return Lookup.Invalid(null)
        if (url.protocol != URLProtocol.HTTPS || url.host != "api-v2.soundcloud.com" ||
            url.user != null || url.password != null || url.port != 443 || url.fragment.isNotEmpty()
        ) return Lookup.Invalid(null)
        val params = LinkedHashMap<String, String>()
        url.parameters.forEach { key, values -> values.lastOrNull()?.let { params[key] = it } }
        params.putAll(extraParams)
        val base = "${url.protocol.name}://${url.host}${url.encodedPath}"
        return apiRead(base, params)
    }

    private suspend fun fetchTracksByIds(ids: List<String>): Lookup<Map<String, SoundCloudTrack>> {
        val result = LinkedHashMap<String, SoundCloudTrack>()
        for (chunk in ids.chunked(SOUNDCLOUD_MAX_IDS)) {
            val response = apiRead("/tracks", mapOf("ids" to chunk.joinToString(",")))
            val json = when (response) {
                is Lookup.Found -> response.value
                is Lookup.Missing -> return response
                is Lookup.Unauthorized -> return response
                is Lookup.Retry -> return response
                is Lookup.Invalid -> return response
            }
            val array = when (json) {
                is JsonArray -> json
                is JsonObject -> json.arrayOrNull("collection") ?: return Lookup.Invalid(null)
                else -> return Lookup.Invalid(null)
            }
            val requested = chunk.toSet()
            for (entry in array) {
                val obj = entry as? JsonObject ?: continue
                val track = parseTrack(obj.objOrNull("track") ?: obj) ?: continue
                if (track.id in requested) result[track.id] = track
            }
        }
        return Lookup.Found(result)
    }

    private class Transcoding(val url: String, val protocol: String, val preset: String, val snipped: Boolean)
}

internal fun parseSoundCloudClientId(html: String): String? {
    if (html.isEmpty() || html.length > 2 * 1024 * 1024) return null
    val id = CLIENT_ID_REGEX.find(html)?.groupValues?.getOrNull(1)?.trim() ?: return null
    if (id.length !in 8..128) return null
    if (!id.all { it.isLetterOrDigit() || it == '_' || it == '-' }) return null
    return id
}

/** Normalizes a user-supplied SoundCloud link into the canonical shape accepted by `/resolve`. */
internal fun normalizeSoundCloudUrl(raw: String): String? {
    val value = raw.trim()
    if (value.isEmpty() || value.length > 2048) return null
    if (!value.startsWith("https://", ignoreCase = true) && !value.startsWith("http://", ignoreCase = true)) return null
    if (value.any { it.isWhitespace() || it.code < 0x20 || it == '\\' }) return null
    val url = runCatching { Url(value) }.getOrNull() ?: return null
    val host = url.host.lowercase()
    if (host == "on.soundcloud.com") return null
    val canonicalHost = when (host) {
        "soundcloud.com", "www.soundcloud.com", "m.soundcloud.com" -> "soundcloud.com"
        else -> return null
    }
    if (url.user != null || url.password != null) return null
    if (url.protocol == URLProtocol.HTTPS && url.port != 443) return null
    if (url.protocol == URLProtocol.HTTP && url.port != 80) return null
    val path = url.encodedPath.trim()
    if (path.isEmpty() || path == "/") return null
    return "https://$canonicalHost$path"
}

internal fun isAllowedSoundCloudMediaUrl(raw: String): Boolean {
    if (!raw.startsWith("https://", ignoreCase = true)) return false
    if (raw.length > 4096 || raw.any { it.isWhitespace() || it.code < 0x20 || it == '\\' || it == '#' }) return false
    val url = runCatching { Url(raw) }.getOrNull() ?: return false
    if (url.protocol != URLProtocol.HTTPS || url.user != null || url.password != null || url.port != 443) return false
    val host = url.host.lowercase()
    return host == "sndcdn.com" || host.endsWith(".sndcdn.com") ||
        host == "soundcloud.cloud" || host.endsWith(".soundcloud.cloud")
}

private fun numericTrackId(raw: String): String? {
    val value = raw.trim()
    if (NUMERIC_ID.matches(value)) return value
    if (value.startsWith("soundcloud:tracks:")) {
        val id = value.substringAfterLast(':')
        if (NUMERIC_ID.matches(id)) return id
    }
    return null
}

private fun numericPlaylistId(raw: String): String? {
    val value = raw.trim()
    return when {
        NUMERIC_ID.matches(value) -> value
        value.startsWith("soundcloud:playlists:") && NUMERIC_ID.matches(value.substringAfterLast(':')) ->
            value.substringAfterLast(':')
        else -> null
    }
}

private fun extractTrackId(element: JsonElement): String? = when (element) {
    is JsonObject -> {
        val numeric = element.textOrNull("id") ?: element.textOrNull("urn")?.substringAfterLast(':')
        numeric?.let(::numericTrackId)
    }
    is JsonPrimitive -> element.contentOrNull?.let(::numericTrackId)
    else -> null
}

private fun presetRank(preset: String): Int = when (preset) {
    "aac_160k" -> 0
    "aac_96k" -> 1
    "mp3_1_0" -> 2
    "mp3_0_0" -> 3
    "aac_1_0" -> 4
    "mp3_160k" -> 5
    "mp3_128k" -> 6
    else -> 20
}

private fun isSafeAssetUrl(raw: String): Boolean {
    if (!raw.startsWith("https://", ignoreCase = true) || raw.length > 2048) return false
    if (raw.any { it.isWhitespace() || it.code < 0x20 || it == '\\' }) return false
    val url = runCatching { Url(raw) }.getOrNull() ?: return false
    if (url.protocol != URLProtocol.HTTPS || url.user != null || url.password != null || url.port != 443) return false
    val host = url.host.lowercase()
    return host == "sndcdn.com" || host.endsWith(".sndcdn.com") ||
        host == "soundcloud.com" || host.endsWith(".soundcloud.com")
}

private fun parseTrack(obj: JsonObject?): SoundCloudTrack? {
    if (obj == null) return null
    val urn = obj.textOrNull("urn")
    val id = obj.textOrNull("id")?.let(::numericTrackId)
        ?: urn?.substringAfterLast(':')?.takeIf { NUMERIC_ID.matches(it) }
        ?: return null
    // A blank title is still a reference-only playlist entry, not playable metadata.
    // Hydrate its ID rather than keeping a nameless row; reject blank batch results as well.
    val title = obj.textOrNull("title")?.takeIf { it.isNotBlank() } ?: return null
    val user = obj.objOrNull("user")
    val publisherArtist = obj.objOrNull("publisher_metadata")?.textOrNull("artist")
    val artist = user?.textOrNull("username") ?: publisherArtist.orEmpty()
    val policy = obj.textOrNull("policy")?.uppercase()
    val streamable = obj.boolOrNull("streamable") != false
    val state = obj.textOrNull("state")?.lowercase()
    val playable = (policy == null || policy == "ALLOW") && streamable &&
        (state == null || state == "finished" || state == "active")
    val artwork = obj.textOrNull("artwork_url")?.takeIf(::isSafeAssetUrl)
        ?: user?.textOrNull("avatar_url")?.takeIf(::isSafeAssetUrl)
    return SoundCloudTrack(
        id = id,
        urn = urn,
        title = title,
        artist = artist,
        durationMs = obj.longOrNull("duration") ?: obj.longOrNull("full_duration"),
        artworkUrl = artwork,
        genre = obj.textOrNull("genre"),
        policy = policy,
        streamable = streamable,
        playable = playable,
        permalinkUrl = obj.textOrNull("permalink_url")?.takeIf(::isSafeAssetUrl),
        waveformUrl = obj.textOrNull("waveform_url")?.takeIf(::isSafeAssetUrl),
        userId = user?.longOrNull("id"),
        description = obj.textOrNull("description"),
        visibility = when (obj.textOrNull("sharing")?.lowercase()) {
            "public" -> CatalogVisibility.PUBLIC
            "private" -> CatalogVisibility.PRIVATE
            else -> CatalogVisibility.UNKNOWN
        },
    )
}

private fun parseTrackCollection(collection: JsonArray, unwrapTrack: Boolean = false): List<SoundCloudTrack> {
    val result = ArrayList<SoundCloudTrack>(collection.size)
    for (entry in collection) {
        val obj = entry as? JsonObject ?: continue
        val trackObj = if (unwrapTrack) obj.objOrNull("track") ?: obj else obj
        val track = parseTrack(trackObj) ?: continue
        if (track.playable) result.add(track)
    }
    return result
}

private fun parseTrackPage(json: JsonElement, fromLikes: Boolean = false): SoundCloudPage<SoundCloudTrack> {
    val root = json as? JsonObject ?: throw IllegalArgumentException("Expected page object")
    val collection = root.arrayOrNull("collection") ?: throw IllegalArgumentException("Missing collection")
    val tracks = if (fromLikes) {
        collection.mapNotNull { entry ->
            val o = entry as? JsonObject ?: return@mapNotNull null
            val track = parseTrack(o.objOrNull("track") ?: o)
            track?.takeIf { it.playable }
        }
    } else {
        parseTrackCollection(collection, unwrapTrack = true)
    }
    return SoundCloudPage(tracks, root.textOrNull("next_href"))
}

private fun parsePlaylist(obj: JsonObject?, includeTracks: Boolean, system: Boolean = false): SoundCloudPlaylist? {
    if (obj == null) return null
    val urn = obj.textOrNull("urn")
    val rawId = obj.textOrNull("id")
    val id = when {
        system -> urn ?: rawId ?: return null
        rawId != null && NUMERIC_ID.matches(rawId) -> rawId
        urn != null && urn.startsWith("soundcloud:playlists:") -> urn.substringAfterLast(':')
        urn != null && urn.startsWith("soundcloud:system-playlists:") -> urn
        else -> return null
    }
    val title = obj.textOrNull("title") ?: return null
    val user = obj.objOrNull("user")
    val tracksArray = obj.arrayOrNull("tracks")
    val rawTracks = if (includeTracks && tracksArray != null) {
        tracksArray.mapNotNull { entry ->
            val track = parseTrack(entry as? JsonObject) ?: return@mapNotNull null
            track.takeIf { it.playable }
        }
    } else emptyList()
    val artwork = obj.textOrNull("artwork_url")?.takeIf(::isSafeAssetUrl)
        ?: user?.textOrNull("avatar_url")?.takeIf(::isSafeAssetUrl)
    return SoundCloudPlaylist(
        id = id,
        title = title,
        artist = user?.textOrNull("username").orEmpty(),
        trackCount = obj.intOrNull("track_count") ?: rawTracks.size,
        durationMs = obj.longOrNull("duration"),
        artworkUrl = artwork,
        permalinkUrl = obj.textOrNull("permalink_url")?.takeIf(::isSafeAssetUrl),
        isAlbum = obj.boolOrNull("is_album") == true,
        tracks = rawTracks,
    )
}

private fun parseUser(obj: JsonObject?): SoundCloudUser? {
    if (obj == null) return null
    val id = obj.longOrNull("id") ?: return null
    if (id <= 0L) return null
    val username = obj.textOrNull("username") ?: return null
    return SoundCloudUser(
        id = id,
        username = username,
        trackCount = obj.intOrNull("track_count") ?: 0,
        permalinkUrl = obj.textOrNull("permalink_url")?.takeIf(::isSafeAssetUrl),
        avatarUrl = (obj.textOrNull("avatar_url") ?: obj.textOrNull("artwork_url"))?.takeIf(::isSafeAssetUrl),
    )
}
