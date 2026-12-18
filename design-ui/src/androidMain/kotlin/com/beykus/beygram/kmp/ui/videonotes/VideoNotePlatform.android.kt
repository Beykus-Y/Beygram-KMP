package com.beykus.beygram.kmp.ui.videonotes

import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private val OvalOutlineProvider = object : ViewOutlineProvider() {
    override fun getOutline(view: View, outline: Outline) {
        outline.setOval(0, 0, view.width, view.height)
    }
}

actual suspend fun decodeVideoNoteMinithumbnail(bytes: ByteArray): ImageBitmap? = withContext(Dispatchers.Default) {
    if (bytes.isEmpty()) return@withContext null
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..512 || bounds.outHeight !in 1..512) return@withContext null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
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
    if (privatePath.isNullOrBlank() && (videoBytes == null || videoBytes.isEmpty())) return

    val currentOnFirstFrame by rememberUpdatedState(onFirstFrame)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnEnded by rememberUpdatedState(onEnded)
    val currentOnError by rememberUpdatedState(onError)
    val currentPlaying by rememberUpdatedState(playing)

    var player by remember(privatePath, videoBytes) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(privatePath, videoBytes) { mutableStateOf(false) }
    var activeSurface by remember { mutableStateOf<Surface?>(null) }

    var nativeRendered by remember(privatePath, videoBytes) { mutableStateOf(false) }
    var sentFrame by remember(privatePath, videoBytes) { mutableStateOf(false) }
    DisposableEffect(privatePath, videoBytes) {
        val mp = MediaPlayer()
        prepared = false
        try {
            if (!privatePath.isNullOrBlank()) {
                mp.setDataSource(privatePath)
            } else if (videoBytes != null) {
                mp.setDataSource(ByteArrayMediaDataSource(videoBytes))
            }
            mp.setOnPreparedListener {
                prepared = true
                if (currentPlaying) runCatching { it.start() }
            }
            mp.setOnInfoListener { source, what, _ ->
                if (source === player && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) nativeRendered = true
                false
            }
            mp.setOnCompletionListener {
                currentOnEnded()
            }
            mp.setOnErrorListener { _, _, _ ->
                currentOnError()
                true
            }
            activeSurface?.let { mp.setSurface(it) }
            mp.prepareAsync()
            player = mp
        } catch (_: Exception) {
            runCatching { mp.release() }
            currentOnError()
        }
        onDispose {
            mp.setOnInfoListener(null)
            mp.setOnPreparedListener(null)
            mp.setOnCompletionListener(null)
            mp.setOnErrorListener(null)
            player = null
            prepared = false
            runCatching { mp.reset() }
            runCatching { mp.release() }
        }
    }

    LaunchedEffect(player, prepared, playing) {
        val mp = player ?: return@LaunchedEffect
        if (!prepared) return@LaunchedEffect
        if (playing) {
            runCatching { if (!mp.isPlaying) mp.start() }
            while (playing) {
                val dur = runCatching { mp.duration.toLong() }.getOrDefault(durationSeconds * 1000L).coerceAtLeast(1L)
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceIn(0L, dur)
                currentOnProgress(pos, dur)
                delay(50L)
            }
        } else {
            runCatching { if (mp.isPlaying) mp.pause() }
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { context ->
            TextureView(context).apply {
                isOpaque = false
                outlineProvider = OvalOutlineProvider
                clipToOutline = true
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                        val s = Surface(st)
                        activeSurface?.release()
                        activeSurface = s
                        runCatching { player?.setSurface(s) }
                    }
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = Unit
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        runCatching { player?.setSurface(null) }
                        activeSurface?.release()
                        activeSurface = null
                        return true
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
                        if (nativeRendered && !sentFrame && currentPlaying && activeSurface != null &&
                            isAvailable && isShown && windowVisibility == View.VISIBLE &&
                            runCatching { player?.isPlaying == true }.getOrDefault(false)) {
                            sentFrame = true
                            currentOnFirstFrame()
                        }
                    }
                }
            }
        },
        update = { view ->
            view.outlineProvider = OvalOutlineProvider
            view.clipToOutline = true
        },
        onRelease = {
            runCatching { player?.setSurface(null) }
            activeSurface?.release()
            activeSurface = null
        },
    )
}

private class ByteArrayMediaDataSource(private val data: ByteArray) : MediaDataSource() {
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (position >= data.size) return -1
        val available = (data.size - position).toInt().coerceAtMost(size)
        data.copyInto(buffer, destinationOffset = offset, startIndex = position.toInt(), endIndex = position.toInt() + available)
        return available
    }

    override fun getSize(): Long = data.size.toLong()
    override fun close() = Unit
}

internal actual val supportsNativeVideoNotes: Boolean = true
