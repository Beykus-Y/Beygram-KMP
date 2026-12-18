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
    runCatching {
        Image.makeFromEncoded(bytes).use { img ->
            if (img.width in 1..512 && img.height in 1..512) img.toComposeImageBitmap() else null
        }
    }.getOrNull()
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
