package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    val totalMs = (durationSeconds.coerceAtLeast(1) * 1000L)
    var positionMs by remember(privatePath, videoBytes, totalMs) { mutableLongStateOf(0L) }
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnEnded by rememberUpdatedState(onEnded)

    LaunchedEffect(playing, privatePath, videoBytes, totalMs) {
        if (!playing) return@LaunchedEffect
        while (positionMs < totalMs) {
            delay(33L)
            positionMs = (positionMs + 33L).coerceAtMost(totalMs)
            currentOnProgress(positionMs, totalMs)
        }
        positionMs = 0L
        currentOnEnded()
    }

    Box(modifier = modifier)
}
