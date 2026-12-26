package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

actual fun videoNotePlaybackSupported(): Boolean = false

actual suspend fun decodeVideoNoteMinithumbnail(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    val image = runCatching { Image.makeFromEncoded(bytes) }.getOrNull() ?: return@withContext null
    if (image.width !in 1..512 || image.height !in 1..512) {
        image.close()
        return@withContext null
    }
    runCatching { image.toComposeImageBitmap() }.getOrElse {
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
    // No native video decoder on desktop: never fake a playback clock or report progress/end.
    // The bubble shows the thumbnail plus an explicit "unavailable" state instead.
    Box(modifier = modifier)
}
