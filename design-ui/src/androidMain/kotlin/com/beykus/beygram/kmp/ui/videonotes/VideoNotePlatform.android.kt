package com.beykus.beygram.kmp.ui.videonotes

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Outline
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Build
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

actual fun videoNotePlaybackSupported(): Boolean = true
actual fun videoNotePlaybackLimitSeconds(): Int? = null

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
    onProgress: (positionMs: Long, durationMs: Long) -> Unit,
    onEnded: () -> Unit,
    onError: () -> Unit,
    modifier: Modifier,
) {
    if (privatePath.isNullOrBlank() && (videoBytes == null || videoBytes.isEmpty())) return

    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnEnded by rememberUpdatedState(onEnded)
    val currentOnError by rememberUpdatedState(onError)

    var player by remember(privatePath, videoBytes) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(privatePath, videoBytes) { mutableStateOf(false) }
    var activeSurface by remember { mutableStateOf<Surface?>(null) }
    val appContext = LocalContext.current.applicationContext
    val audioManager = remember(appContext) { appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val focusListener = remember(audioManager) {
        AudioManager.OnAudioFocusChangeListener { change ->
            if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                runCatching { player?.let { if (it.isPlaying) it.pause() } }
                // Release the inline session and its coordinator on focus loss; don't leave a
                // stale Playing bar while the actual MediaPlayer is paused.
                currentOnEnded()
            }
        }
    }
    val focusRequest = remember(audioManager, focusListener) {
        if (Build.VERSION.SDK_INT >= 26) {
            AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build(),
                )
                .setOnAudioFocusChangeListener(focusListener)
                .setWillPauseWhenDucked(false)
                .build()
        } else null
    }
    fun abandonFocus() {
        runCatching {
            if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.abandonAudioFocusRequest(focusRequest)
            else @Suppress("DEPRECATION") audioManager.abandonAudioFocus(focusListener)
        }
    }
    DisposableEffect(audioManager, focusRequest) {
        onDispose { abandonFocus() }
    }

    DisposableEffect(privatePath, videoBytes) {
        val mp = MediaPlayer()
        prepared = false
        try {
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build(),
            )
            if (!privatePath.isNullOrBlank()) {
                mp.setDataSource(privatePath)
            } else if (videoBytes != null) {
                mp.setDataSource(ByteArrayMediaDataSource(videoBytes))
            }
            mp.setOnPreparedListener {
                prepared = true
                // Playback begins only after the prepared effect obtains audio focus.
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
            // Contour A: a playing video note takes transient audio focus so music/voice pause.
            val granted = runCatching {
                if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) audioManager.requestAudioFocus(focusRequest)
                else @Suppress("DEPRECATION") audioManager.requestAudioFocus(
                    focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                )
            }.getOrNull() == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) { currentOnEnded(); return@LaunchedEffect }
            if (runCatching { if (!mp.isPlaying) mp.start() }.isFailure) {
                abandonFocus()
                currentOnError()
                return@LaunchedEffect
            }
            while (playing) {
                val dur = runCatching { mp.duration.toLong() }.getOrDefault(durationSeconds * 1000L).coerceAtLeast(1L)
                val pos = runCatching { mp.currentPosition.toLong() }.getOrDefault(0L).coerceIn(0L, dur)
                currentOnProgress(pos, dur)
                delay(50L)
            }
        } else {
            runCatching { if (mp.isPlaying) mp.pause() }
            abandonFocus()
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
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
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
