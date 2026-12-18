package com.beykus.beygram.kmp.music

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

sealed interface Lookup<out T> {
    data class Found<T>(val value: T) : Lookup<T>
    data object Missing : Lookup<Nothing>
    data object Unauthorized : Lookup<Nothing>
    data class Retry(val status: Int?, val retryAfter: String? = null) : Lookup<Nothing>
    data class Invalid(val status: Int?) : Lookup<Nothing>
}

private inline fun <T> Lookup<JsonElement>.convert(parse: (JsonElement) -> T): Lookup<T> = when (this) {
    is Lookup.Found -> try { Lookup.Found(parse(value)) } catch (_: IllegalArgumentException) { Lookup.Invalid(null) }
    is Lookup.Missing -> this
    is Lookup.Unauthorized -> this
    is Lookup.Retry -> this
    is Lookup.Invalid -> this
}

private fun JsonObject.str(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonElement.obj() = this as? JsonObject ?: throw IllegalArgumentException("Expected object")
private fun JsonElement.array() = this as? JsonArray ?: throw IllegalArgumentException("Expected array")

/** Transfer ownership of a dedicated engine. We construct a fresh client: external auth,
 * logging, default headers and redirect plugins cannot be inherited from a host client.
 * Close after the last operation; it closes both this client and the supplied engine.
 */
class MusicTransport(private val engine: HttpClientEngine) {
    private val http = HttpClient(engine) { followRedirects = false; expectSuccess = false }
    fun close() { http.close(); engine.close() }
    internal suspend fun read(url: String, params: Map<String, String>, token: String? = null): Lookup<JsonElement> {
        if (token != null && (token.isBlank() || token.any { it == '\n' || it == '\r' })) return Lookup.Unauthorized
        return try {
            http.prepareGet(url) {
                accept(ContentType.Application.Json)
                params.forEach { (k, v) -> parameter(k, v) }
                if (token != null) header(HttpHeaders.Authorization, "OAuth $token")
            }.execute { r ->
                val status = r.status.value
                when {
                    status == 404 -> Lookup.Missing
                    status == 401 || status == 403 -> Lookup.Unauthorized
                    status == 408 || status == 429 || status in 500..599 -> Lookup.Retry(status, r.headers[HttpHeaders.RetryAfter])
                    status !in 200..299 -> Lookup.Invalid(status)
                    else -> {
                        val max = 512 * 1024
                        if ((r.contentLength() ?: 0) > max) return@execute Lookup.Invalid(status)
                        var data = ByteArray(((r.contentLength() ?: 8192L) + 1L).coerceIn(256L, (max + 1).toLong()).toInt())
                        val ch = r.bodyAsChannel()
                        var count = 0
                        while (count <= max) {
                            if (count == data.size) data = data.copyOf(minOf(data.size * 2, max + 1))
                            val read = ch.readAvailable(data, count, minOf(8192, data.size - count))
                            if (read < 0) break
                            count += read
                        }
                        if (count > max) Lookup.Invalid(status)
                        else try { Lookup.Found(Json.parseToJsonElement(data.decodeToString(0, count, throwOnInvalidSequence = true))) }
                        catch (_: SerializationException) { Lookup.Invalid(status) }
                        catch (_: IllegalArgumentException) { Lookup.Invalid(status) }
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: io.ktor.utils.io.errors.IOException) { Lookup.Retry(null) }
    }
}

fun interface MusicCatalog { suspend fun search(query: String): Lookup<List<Track>> }

/** Token belongs to the host account. No client-secret extraction, scraping or discovery. */
class YandexMusic(private val net: MusicTransport, private val token: suspend () -> String?) : MusicCatalog {
    override suspend fun search(query: String): Lookup<List<Track>> {
        val q = query.trim()
        if (q.isEmpty()) return Lookup.Found(emptyList())
        val auth = token() ?: return Lookup.Unauthorized
        return net.read("https://api.music.yandex.net/search", mapOf("text" to q, "type" to "track", "page" to "0"), auth).convert { json ->
            val result = json.obj()["result"] as? JsonObject ?: throw IllegalArgumentException("Missing result")
            val tracks = result["tracks"] as? JsonObject
            (tracks?.get("results")?.array() ?: JsonArray(emptyList())).mapNotNull { row ->
                val o = row as? JsonObject ?: return@mapNotNull null
                val id = o.str("id")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val title = o.str("title") ?: return@mapNotNull null
                val artists = (o["artists"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.str("name") }
                Track(TrackId(Provider.YANDEX, id), title, artists.joinToString(", "), o.str("durationMs")?.toLongOrNull())
            }
        }
    }
}

/** The CDN URL is ephemeral, not a cache key or a loggable data class property. */
class PlaybackStream(val url: String, val isHls: Boolean, val previewOnly: Boolean) {
    override fun toString() = "PlaybackStream(isHls=$isHls, previewOnly=$previewOnly)"
}
class SoundCloud(private val net: MusicTransport, private val token: suspend () -> String?) : MusicCatalog {
    suspend fun resolve(id: TrackId): Lookup<PlaybackStream> {
        if (id.provider != Provider.SOUNDCLOUD || !Regex("(?:soundcloud:tracks:)?[0-9]+").matches(id.id)) return Lookup.Invalid(null)
        val auth = token() ?: return Lookup.Unauthorized
        val urn = "soundcloud:tracks:" + id.id.substringAfterLast(':')
        val response = net.read("https://api.soundcloud.com/tracks/$urn/streams", emptyMap(), auth)
        val parsed = response.convert { json ->
            val o = json.obj()
            listOf("hls_aac_160_url", "hls_aac_96_url", "preview_mp3_128_url").firstNotNullOfOrNull { field ->
                val uri = o.str(field) ?: return@firstNotNullOfOrNull null
                val u = Url(uri)
                val allowed = listOf("soundcloud.cloud", "sndcdn.com").any { u.host == it || u.host.endsWith(".$it") }
                if (u.protocol != URLProtocol.HTTPS || !allowed || u.user != null || u.password != null || u.port != 443)
                    null else PlaybackStream(uri, field.startsWith("hls_"), field.startsWith("preview_"))
            }
        }
        return when (parsed) {
            is Lookup.Found -> parsed.value?.let { Lookup.Found(it) } ?: Lookup.Missing
            is Lookup.Retry -> parsed
            is Lookup.Invalid -> parsed
            is Lookup.Missing -> parsed
            is Lookup.Unauthorized -> parsed
        }
    }
    override suspend fun search(query: String): Lookup<List<Track>> {
        val q = query.trim()
        if (q.isEmpty()) return Lookup.Found(emptyList())
        val auth = token() ?: return Lookup.Unauthorized
        return net.read("https://api.soundcloud.com/tracks", mapOf("q" to q, "linked_partitioning" to "true", "limit" to "30"), auth).convert { json ->
            val rows = if (json is JsonArray) json else (json.obj()["collection"] ?: throw IllegalArgumentException("Missing collection")).array()
            rows.mapNotNull { row ->
                val o = row as? JsonObject ?: return@mapNotNull null
                val id = (o.str("urn") ?: o.str("id"))?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Track(TrackId(Provider.SOUNDCLOUD, id), o.str("title") ?: return@mapNotNull null,
                    (o["user"] as? JsonObject)?.str("username").orEmpty(), o.str("duration")?.toLongOrNull(),
                    when(o.str("sharing")) { "public" -> CatalogVisibility.PUBLIC; "private" -> CatalogVisibility.PRIVATE; else -> CatalogVisibility.UNKNOWN })
            }
        }
    }
}

private data class LyricsQuery(val track: String, val artist: String, val album: String?, val durationSeconds: Int?)
data class Lyrics(val plain: String?, val synced: String?, val instrumental: Boolean)
data class LyricsIdentity(val title: String, val artist: String, val album: String?, val durationMs: Long,
    val systemPrivate: Boolean, val protectedChat: Boolean?, val isMusic: Boolean, val restrictedCatalog: Boolean)

/** Same external metadata rules as Android TrackIdentity: unknown/private/protected or no opt-in
 * means no request. Restricted catalog is not an additional veto. ASR is not evaluated here. */
class LrcLib(private val net: MusicTransport, private val externalLookupOptIn: () -> Boolean) {
    suspend fun lookup(identity: LyricsIdentity): Lookup<Lyrics> {
        if (!identity.isMusic || identity.systemPrivate || identity.protectedChat != false || !externalLookupOptIn()) return Lookup.Unauthorized
        val q = LyricsQuery(identity.title.trim(), identity.artist.trim(), identity.album?.trim(),
            (identity.durationMs / 1000L).takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt())
        if (q.track.isBlank()) return Lookup.Invalid(null)
        val params = mutableMapOf("track_name" to q.track, "artist_name" to q.artist)
        q.album?.takeIf { it.isNotBlank() }?.let { params["album_name"] = it }
        q.durationSeconds?.takeIf { it > 0 }?.let { params["duration"] = it.toString() }
        return net.read("https://lrclib.net/api/get", params).convert {
            val o = it.obj()
            Lyrics(o.str("plainLyrics"), o.str("syncedLyrics"), o.str("instrumental") == "true")
        }
    }
}

/** Search results may belong to the authenticated user. Only explicit catalog visibility allows
 * an opt-in LRCLIB lookup; playable/available, OAuth success, and a user pressing Play are not proof. */
fun Track.publicLyricsIdentity(): LyricsIdentity? = if(visibility!=CatalogVisibility.PUBLIC) null else
    LyricsIdentity(title,artist,null,durationMs?:0L,systemPrivate=false,protectedChat=false,isMusic=true,restrictedCatalog=true)
