@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.posix.memcpy
import org.jetbrains.skia.Image

// A standalone framework client which did not install the Apple host retains the old fallback.
internal actual val canReadChatMediaFiles: Boolean get() = appleAudioHost != null
internal actual suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray? =
    withContext(Dispatchers.Default) {
        val data = checkNotNull(appleAudioHost?.checkedFile(accountRoot, path, limit, read))
        if (!read) return@withContext null
        require(data.length in 1uL..limit.toULong())
        ByteArray(data.length.toInt()).also { bytes ->
            bytes.usePinned { memcpy(it.addressOf(0), data.bytes, data.length) }
        }
    }

internal actual suspend fun decodeChatMedia(image: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    if (image.isEmpty() || image.size > 8 * 1024 * 1024) return@withContext null
    val native = runCatching { Image.makeFromEncoded(image) }.getOrNull() ?: return@withContext null
    if (!validChatImageSize(native.width, native.height)) { native.close(); return@withContext null }
    // ImageBitmap retains the Skia image for composition.
    runCatching { native.toComposeImageBitmap() }.getOrElse {
        native.close()
        null
    }
}

// Telegram music restore is deliberately unavailable in the lower-priority Apple host.
internal actual val supportsTelegramMusicFiles = false
internal actual suspend fun checkedTelegramMusicPath(root: String,path: String,limit: Int): String? = null
