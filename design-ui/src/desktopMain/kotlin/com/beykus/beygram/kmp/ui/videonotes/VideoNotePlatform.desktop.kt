package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.Image as ComposeImage
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.Clip
import ws.schild.jave.process.ffmpeg.DefaultFFMPEGLocator
import org.jetbrains.skia.Image

actual fun videoNotePlaybackSupported(): Boolean = desktopVideoDecoderAvailable

private val desktopVideoDecoderAvailable by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    val os = System.getProperty("os.name").orEmpty().lowercase()
    val arch = System.getProperty("os.arch").orEmpty()
    val suffix = when {
        os.contains("windows") -> ".exe"
        os.contains("mac") -> "-osx"
        else -> ""
    }
    val resource = "ws/schild/jave/nativebin/ffmpeg-$arch$suffix"
    DesktopVideoNoteDecoder::class.java.classLoader?.getResource(resource) != null ||
        Thread.currentThread().contextClassLoader?.getResource(resource) != null
}

actual fun videoNotePlaybackLimitSeconds(): Int? = DesktopVideoNoteDecoder.MAX_SECONDS

private val desktopVideoDecoderPath by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    check(videoNotePlaybackSupported())
    Path.of(DefaultFFMPEGLocator().executablePath).also { check(java.nio.file.Files.isRegularFile(it)) }
}

internal fun bundledVideoNoteFfmpeg(): Path = desktopVideoDecoderPath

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
    val currentPlaying by rememberUpdatedState(playing)
    val currentOnProgress by rememberUpdatedState(onProgress)
    val currentOnEnded by rememberUpdatedState(onEnded)
    val currentOnError by rememberUpdatedState(onError)
    val session = remember(privatePath, videoBytes) { DesktopVideoPlayback() }
    var frame by remember(session) { mutableStateOf<ImageBitmap?>(null) }
    var prepared by remember(session) { mutableStateOf(false) }

    DisposableEffect(session) { onDispose { session.cancel() } }
    LaunchedEffect(session, prepared, playing) {
        if (prepared) {
            try {
                session.setPlaying(currentPlaying)
            } catch (_: Exception) {
                session.cancel()
                currentOnError()
            }
        }
    }
    LaunchedEffect(session) {
        try {
            // The TDLib raw loader already validates this private path against the current account
            // root/size. Never persist another copy of videoBytes or accept URLs.
            val path = Path.of(requireNotNull(privatePath))
            require(durationSeconds in 0..DesktopVideoNoteDecoder.MAX_SECONDS)
            withContext(Dispatchers.IO) { runInterruptible { session.prepare(path, durationSeconds) } }
            val first = withContext(Dispatchers.IO) { runInterruptible { session.nextFrame() } }
                ?: error("No decoded frame")
            frame = decodeDesktopVideoFrame(first)
            prepared = true
            val declaredMs = durationSeconds * 1_000L
            var frameTime = 0L
            suspend fun awaitFrameTime() {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val requested = currentPlaying
                    // The separate playing effect pauses audio even while IO is blocked. Reassert
                    // the latest request here as well, so pacing never waits on a stale intent.
                    session.setPlaying(requested)
                    if (requested && session.positionMs() >= frameTime) return
                    delay(10)
                }
            }
            while (true) {
                // At most one future frame is buffered. The native pipe blocks while paused.
                val next = withContext(Dispatchers.IO) { runInterruptible { session.nextFrame() } }
                frameTime += DesktopVideoNoteDecoder.FRAME_MS
                awaitFrameTime()
                if (next == null) {
                    check(declaredMs == 0L || declaredMs <= frameTime + 1_500L)
                    session.setPlaying(false)
                    currentOnProgress(frameTime, frameTime)
                    currentOnEnded()
                    break
                }
                if (session.frameDecision(frameTime) == VideoFrameDecision.Drop) continue
                val decoded = decodeDesktopVideoFrame(next)
                // Frame conversion may suspend while the user pauses or the audio clock advances.
                // Do not publish a stale frame/position or mark playback while paused.
                awaitFrameTime()
                when (session.frameDecision(frameTime)) {
                    VideoFrameDecision.Drop -> Unit
                    VideoFrameDecision.Render, VideoFrameDecision.RenderAndReanchor -> {
                        frame = decoded
                        session.onFramePresented(frameTime)
                        currentOnProgress(frameTime, maxOf(declaredMs, frameTime))
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // No fallback audio clock when an actual audio stream or decoder fails.
            currentCoroutineContext().ensureActive()
            session.cancel()
            currentOnError()
        } finally {
            session.cancel()
            withContext(NonCancellable + Dispatchers.IO) { session.close() }
        }
    }
    Box(modifier) {
        frame?.let { bitmap ->
            ComposeImage(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

private suspend fun decodeDesktopVideoFrame(bytes: ByteArray): ImageBitmap = withContext(Dispatchers.Default) {
    val image = Image.makeFromEncoded(bytes)
    try { image.toComposeImageBitmap() } catch (failure: Exception) { image.close(); throw failure }
}

internal enum class VideoFrameDecision { Render, RenderAndReanchor, Drop }

/** Drop stale frames only with an external audio master. A silent video has no master to chase. */
internal fun desktopVideoFrameDecision(audioMaster: Boolean, frameMs: Long, clockMs: Long): VideoFrameDecision {
    val lateMs = clockMs - frameMs
    return when {
        audioMaster && lateMs >= 120L -> VideoFrameDecision.Drop
        !audioMaster && lateMs >= DesktopVideoNoteDecoder.FRAME_MS -> VideoFrameDecision.RenderAndReanchor
        else -> VideoFrameDecision.Render
    }
}

/** Real Java Sound playback clock. Only an actually silent source (or end-of-audio tail) uses time. */
private class DesktopVideoPlayback {
    private val lock = Any()
    private var decoder: DesktopVideoNoteDecoder? = null
    private var clip: Clip? = null
    private var closed = false
    private var running = false
    private var audioEnded = false
    private var tailBaseMs = 0L
    private var startedNs = 0L
    private var lastAudioPosition = 0L
    private var lastAudioAdvanceNs = 0L

    fun prepare(path: Path, durationSeconds: Int) {
        val native = DesktopVideoNoteDecoder(bundledVideoNoteFfmpeg(), path)
        synchronized(lock) {
            if (closed) { native.close(); error("Video note closed") }
            decoder = native
        }
        val pcm = native.decodeAudio(durationSeconds) ?: return
        val candidate = AudioSystem.getClip()
        var adopted = false
        try {
            candidate.open(
                AudioFormat(DesktopVideoNoteDecoder.SAMPLE_RATE.toFloat(), 16, DesktopVideoNoteDecoder.CHANNELS, true, false),
                pcm, 0, pcm.size,
            )
            synchronized(lock) {
                check(!closed)
                clip = candidate
                adopted = true
            }
        } finally { if (!adopted) candidate.close() }
    }

    fun nextFrame(): ByteArray? {
        val native = synchronized(lock) { check(!closed); checkNotNull(decoder) }
        return native.nextFrame()
    }

    fun setPlaying(value: Boolean) = synchronized(lock) {
        if (closed || running == value) return@synchronized
        val now = System.nanoTime()
        val ms = positionLocked(now)
        val audio = clip?.takeUnless { audioEnded }
        if (value) {
            startedNs = now
            tailBaseMs = ms
            lastAudioPosition = ms
            lastAudioAdvanceNs = now
            audio?.start()
        } else {
            audio?.stop()
            tailBaseMs = ms
        }
        running = value
    }

    fun positionMs(): Long = synchronized(lock) { check(!closed); positionLocked(System.nanoTime()) }

    fun frameDecision(frameMs: Long): VideoFrameDecision = synchronized(lock) {
        check(!closed)
        val position = positionLocked(System.nanoTime())
        desktopVideoFrameDecision(clip != null && !audioEnded, frameMs, position)
    }

    /** Slow decoding without an audio master must slow the note, not drop all of its real frames. */
    fun onFramePresented(frameMs: Long): Unit = synchronized(lock) {
        check(!closed)
        val now = System.nanoTime()
        val position = positionLocked(now)
        if (running && desktopVideoFrameDecision(clip != null && !audioEnded, frameMs, position) ==
            VideoFrameDecision.RenderAndReanchor) {
            tailBaseMs = frameMs
            startedNs = now
        }
    }

    private fun positionLocked(now: Long): Long {
        val audio = clip
        if (audio != null && !audioEnded) {
            val position = audio.microsecondPosition / 1_000L
            if (audio.longFramePosition >= audio.frameLength.toLong()) {
                audioEnded = true
                tailBaseMs = position
                startedNs = now
            } else if (position != lastAudioPosition) {
                lastAudioPosition = position
                lastAudioAdvanceNs = now
            } else if (running && now - lastAudioAdvanceNs > 4_000_000_000L) {
                error("Video note audio output stalled")
            }
            return position
        }
        return tailBaseMs + if (running) (now - startedNs) / 1_000_000L else 0L
    }

    // Composition disposal immediately silences audio and kills the decoder; process joins and
    // Java Sound close happen on IO in the playback coroutine's finally block.
    fun cancel() = synchronized(lock) {
        closed = true
        running = false
        decoder?.cancel()
        runCatching { clip?.stop() }
        Unit
    }

    fun close() {
        cancel()
        val resources = synchronized(lock) {
            (decoder to clip).also { decoder = null; clip = null }
        }
        runCatching { resources.first?.close() }
        runCatching { resources.second?.close() }
    }
}
