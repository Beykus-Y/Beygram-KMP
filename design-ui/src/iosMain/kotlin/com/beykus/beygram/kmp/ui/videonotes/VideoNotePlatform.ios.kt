package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import org.jetbrains.skia.Image

actual fun videoNotePlaybackSupported(): Boolean = false
actual fun videoNotePlaybackLimitSeconds(): Int? = null

actual suspend fun decodeVideoNoteMinithumbnail(bytes: ByteArray): ImageBitmap? {
    if (bytes.isEmpty()) return null
    val image = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return null
    if (image.width !in 1..512 || image.height !in 1..512) {
        image.close()
        return null
    }
    // The returned Compose bitmap owns its Skia representation; do not close a live image.
    return runCatching { image.toComposeImageBitmap() }.getOrElse {
        image.close()
        null
    }
}

@Composable
actual fun VideoNotePlatformSurface(
    privatePath: String?,
    videoBytes: ByteArray?,
    playing: Boolean,
    durationSeconds: Int,
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    // No native video decoder on iOS yet: show the poster/unavailable state, never fake playback.
    Box(modifier = modifier)
}
