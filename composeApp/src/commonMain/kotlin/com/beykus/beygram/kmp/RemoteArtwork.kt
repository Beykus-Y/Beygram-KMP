package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_ARTWORK_BYTES = 4 * 1024 * 1024
private const val MAX_ARTWORK_ENTRIES = 64

/** Tiny bounded LRU shared by the mini-player, full player, catalog covers, and queue rows. */
private object RemoteArtworkCache {
    private val lock = Mutex()
    private val entries = LinkedHashMap<String, ImageBitmap?>(80, 0.75f, true)

    suspend fun get(url: String): Pair<Boolean, ImageBitmap?> = lock.withLock {
        val hit = entries[url]
        if (hit != null) true to hit else {
            entries.remove(url)
            false to null
        }
    }

    suspend fun remember(url: String, image: ImageBitmap?) {
        lock.withLock {
            if (image == null) {
                entries.remove(url)
                return@withLock
            }
            entries[url] = image
            while (entries.size > MAX_ARTWORK_ENTRIES) {
                val oldest = entries.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                } else break
            }
        }
    }
}

internal suspend fun fetchArtworkBytes(url: String): ByteArray? {
    if (!url.startsWith("https://", ignoreCase = true) || url.any { it.isWhitespace() || it.code < 0x20 }) return null
    val engine = newMusicHttpEngine() ?: return null
    val client = HttpClient(engine) { followRedirects = true; expectSuccess = false }
    try {
        val response = client.get(url) {
            header(HttpHeaders.UserAgent, "BeyGram-KMP/1.0")
            header(HttpHeaders.Accept, "image/*")
        }
        if (response.status.value !in 200..299) return null
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && declared > MAX_ARTWORK_BYTES) return null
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
    } catch (_: Exception) {
        return null
    } finally {
        runCatching { client.close() }
        runCatching { engine.close() }
    }
}

/** Loads and decodes a remote cover once per URL. Missing platforms (no HTTP engine) honestly return null. */
@Composable
internal fun rememberRemoteArtwork(url: String?): ImageBitmap? {
    val image by produceState<ImageBitmap?>(initialValue = null, url) {
        if (url.isNullOrBlank()) {
            value = null
            return@produceState
        }
        val (cached, hit) = RemoteArtworkCache.get(url)
        if (cached) {
            value = hit
            return@produceState
        }
        val loaded = runCatching {
            withContext(Dispatchers.Default) {
                val bytes = fetchArtworkBytes(url) ?: return@withContext null
                if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) return@withContext null
                decodeChatMedia(bytes)
            }
        }.getOrNull()
        RemoteArtworkCache.remember(url, loaded)
        value = loaded
    }
    return image
}
