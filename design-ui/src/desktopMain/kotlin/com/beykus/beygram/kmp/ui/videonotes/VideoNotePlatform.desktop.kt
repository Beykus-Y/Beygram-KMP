package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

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
    onFirstFrame: () -> Unit,
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    // Deliberately no fake clocks or view events on platforms without a native renderer.
    Box(modifier = modifier)
}
internal actual val supportsNativeVideoNotes: Boolean = false
