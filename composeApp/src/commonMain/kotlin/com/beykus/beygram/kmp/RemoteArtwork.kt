package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.takeFrom
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
internal const val MAX_ARTWORK_CACHE_BYTES = 48L * 1024 * 1024
internal const val MAX_ARTWORK_REDIRECTS = 4

/** True only for a clean absolute HTTPS URL with no control/whitespace characters. */
internal fun isValidArtworkUrl(url: String): Boolean =
    url.startsWith("https://", ignoreCase = true) &&
        url.length > 8 &&
        url.none { it.isWhitespace() || it.code < 0x20 }

/**
 * Resolves a redirect Location against the current URL. Returns null when the target would
 * downgrade HTTPS to HTTP (or is otherwise malformed), preventing cleartext/SSRF redirects.
 */
internal fun resolveArtworkRedirect(baseUrl: String, location: String): String? {
    val trimmed = location.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed.startsWith("http://", ignoreCase = true)) return null
    val candidate = try {
        if (trimmed.startsWith("https://", ignoreCase = true)) {
            trimmed
        } else {
            val builder = URLBuilder(baseUrl)
            builder.takeFrom(trimmed)
            builder.buildString()
        }
    } catch (_: Exception) {
        return null
    }
    return candidate.takeIf(::isValidArtworkUrl)
}

/** Generic byte-bounded LRU used by the artwork cache (deterministic and unit-testable). */
internal class ByteBoundedLru<V : Any>(
    private val maxBytes: Long,
    private val weigh: (V) -> Long,
) {
    // Insertion-ordered common Kotlin map; remove/reinsert on access to
    // implement the access-order LinkedHashMap behavior on every target.
    private val entries = linkedMapOf<String, V>()
    var sizeBytes: Long = 0L
        private set
    val size: Int get() = entries.size

    fun get(key: String): V? {
        val value = entries.remove(key) ?: return null
        entries[key] = value
        return value
    }

    fun put(key: String, value: V) {
        entries.remove(key)?.let { sizeBytes -= weigh(it).coerceAtLeast(0L) }
        val weight = weigh(value).coerceAtLeast(0L)
        if (weight > maxBytes) return
        entries[key] = value
        sizeBytes += weight
        while (sizeBytes > maxBytes && entries.isNotEmpty()) {
            val eldest = entries.entries.iterator()
            if (!eldest.hasNext()) break
            val removed = eldest.next()
            eldest.remove()
            sizeBytes -= weigh(removed.value).coerceAtLeast(0L)
        }
    }

    fun clear() {
        entries.clear()
        sizeBytes = 0L
    }
}

/**
 * Bounded artwork cache shared by the mini-player, full player, catalog covers and queue rows.
 * - One shared HTTP client with timeouts (no engine per cover).
 * - Manual HTTPS-only redirect handling (no HTTPS→HTTP downgrade).
 * - In-flight de-duplication so four widgets asking for the same cover fetch it once.
 * - Byte-bounded LRU (48 MB) instead of 64 raw 2048² bitmaps (~1 GB).
 * - Short negative cache for failed URLs.
 */
internal class ArtworkLoadCache<V : Any>(
    maxBytes: Long,
    weigh: (V) -> Long,
) {
    private sealed interface Completion<out V> {
        data class Finished<V>(val value: V?) : Completion<V>
        data object Retry : Completion<Nothing>
    }

    private val lock = Mutex()
    private val lru = ByteBoundedLru(maxBytes, weigh)
    private val inFlight = HashMap<String, CompletableDeferred<Completion<V>>>()
    private val negative = HashMap<String, TimeMark>()
    private val negativeTtl: Duration = 60.seconds

    suspend fun load(url: String, loader: suspend () -> V?): V? {
        while (true) {
            var owner = false
            val deferred: CompletableDeferred<Completion<V>>
            lock.withLock {
                lru.get(url)?.let { return it }
                val failedAt = negative[url]
                if (failedAt != null) {
                    if (failedAt.elapsedNow() < negativeTtl) return null
                    negative.remove(url)
                }
                val existing = inFlight[url]
                if (existing != null) {
                    deferred = existing
                } else {
                    deferred = CompletableDeferred()
                    inFlight[url] = deferred
                    owner = true
                }
            }
            if (!owner) {
                when (val completed = deferred.await()) {
                    is Completion.Finished -> return completed.value
                    Completion.Retry -> continue
                }
            }
            try {
                val result = try { loader() }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
                lock.withLock {
                    inFlight.remove(url)
                    if (result != null) {
                        lru.put(url, result)
                        negative.remove(url)
                    } else {
                        negative[url] = TimeSource.Monotonic.markNow()
                    }
                    deferred.complete(Completion.Finished(result))
                }
                return result
            } catch (e: CancellationException) {
                // A mini-player or catalog row leaving composition is not
                // a failed cover. Always retire its lease despite cancellation;
                // another still-visible surface can take ownership and retry.
                withContext(NonCancellable) {
                    lock.withLock {
                        if (inFlight[url] === deferred) {
                            inFlight.remove(url)
                            deferred.complete(Completion.Retry)
                        }
                    }
                }
                throw e
            }
        }
    }
}

private val remoteArtworkCache = ArtworkLoadCache<ImageBitmap>(MAX_ARTWORK_CACHE_BYTES) { image ->
    image.width.toLong() * image.height.toLong() * 4L
}

private var sharedArtworkClient: HttpClient? = null

private fun artworkClient(): HttpClient? {
    sharedArtworkClient?.let { return it }
    val engine = newMusicHttpEngine() ?: return null
    return HttpClient(engine) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            requestTimeoutMillis = 20_000
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
        }
    }.also { sharedArtworkClient = it }
}

internal suspend fun fetchArtworkBytes(url: String): ByteArray? {
    if (!isValidArtworkUrl(url)) return null
    val client = artworkClient() ?: return null
    var current = url
    var hops = 0
    while (true) {
        val response = try {
            client.get(current) {
                header(HttpHeaders.UserAgent, "BeyGram-KMP/1.0")
                header(HttpHeaders.Accept, "image/*")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        val status = response.status.value
        if (status in 300..399) {
            val location = response.headers[HttpHeaders.Location]
            if (location == null || hops >= MAX_ARTWORK_REDIRECTS) return null
            val next = resolveArtworkRedirect(current, location) ?: return null
            current = next
            hops++
            continue
        }
        if (status !in 200..299) return null
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > MAX_ARTWORK_BYTES) return null
        try {
            val channel = response.bodyAsChannel()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            var data = ByteArray(32 * 1024)
            while (true) {
                if (total == data.size) {
                    if (total >= MAX_ARTWORK_BYTES) return null
                    data = data.copyOf(minOf(data.size * 2, MAX_ARTWORK_BYTES))
                }
                val read = channel.readAvailable(buffer, 0, minOf(buffer.size, data.size - total))
                if (read < 0) break
                if (read == 0) continue
                buffer.copyInto(data, total, 0, read)
                total += read
            }
            return if (total > 0) data.copyOf(total) else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
    }
}

/** A new URL gets a new Compose state immediately. Never draw the previous
 * track/owner's decoded bitmap as the answer to a newly selected request. */
@Composable
internal fun rememberArtworkForRequest(
    url: String?,
    loader: suspend (String) -> ImageBitmap?,
): ImageBitmap? = key(url) {
    val image by produceState<ImageBitmap?>(initialValue = null) {
        if (!url.isNullOrBlank()) value = loader(url)
    }
    image
}

/** Loads and decodes a remote cover once per URL. Missing platforms (no HTTP engine) honestly return null. */
@Composable
internal fun rememberRemoteArtwork(url: String?): ImageBitmap? = rememberArtworkForRequest(url) { request ->
    remoteArtworkCache.load(request) {
        withContext(Dispatchers.Default) {
            val bytes = fetchArtworkBytes(request) ?: return@withContext null
            if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return@withContext null
            decodeChatMedia(bytes)
        }
    }
}
