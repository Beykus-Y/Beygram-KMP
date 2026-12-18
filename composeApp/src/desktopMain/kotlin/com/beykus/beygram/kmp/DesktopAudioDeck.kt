package com.beykus.beygram.kmp

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import ws.schild.jave.process.ffmpeg.DefaultFFMPEGLocator
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.net.URI
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.concurrent.thread
import kotlin.concurrent.withLock
import kotlin.math.roundToLong

/** PCM format produced by the desktop decoder: interleaved signed 16-bit little-endian stereo. */
internal const val DESKTOP_AUDIO_SAMPLE_RATE = 48_000
internal const val DESKTOP_AUDIO_CHANNELS = 2
private const val BYTES_PER_SAMPLE = 2
private const val BYTES_PER_FRAME = DESKTOP_AUDIO_CHANNELS * BYTES_PER_SAMPLE
private const val BYTES_PER_SECOND = DESKTOP_AUDIO_SAMPLE_RATE.toLong() * BYTES_PER_FRAME
private const val CHUNK_BYTES = 8192 // 2048 stereo frames, about 43 ms at 48 kHz.
private val DURATION_PATTERN = Regex("""Duration:\s*(\d+):(\d{2}):(\d{2}(?:\.\d+)?)""")

/** Receives decoded PCM on the decoder worker thread. A tap never replaces the audio output. */
internal fun interface PcmTap {
    fun onPcm(samples: ShortArray, sampleRate: Int, channels: Int)
}

/** Audio output abstraction; tests inject a deterministic paced sink, production uses Java Sound. */
internal interface AudioSink {
    fun start()
    fun pause()
    fun write(bytes: ByteArray, offset: Int, length: Int)
    fun positionMs(): Long
    fun close()
}

internal fun interface AudioSinkProvider {
    fun create(): AudioSink
}

private inline fun quiet(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
        // Best-effort cleanup of native processes, streams and audio lines.
    }
}

/** Deterministic real-time sink for tests and for hosts without a Java Sound output mixer.
 * Position advances only while decoded PCM is actually being written, and freezes on pause. */
internal class PacedAudioSink : AudioSink {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var running = false
    private var closed = false
    private var playedNanos = 0L

    override fun start() {
        lock.withLock {
            if (closed) return
            running = true
            changed.signalAll()
        }
    }

    override fun pause() {
        lock.withLock {
            running = false
            changed.signalAll()
        }
    }

    override fun positionMs(): Long = lock.withLock { playedNanos / 1_000_000L }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        var remaining = length.toLong() * 1_000_000_000L / BYTES_PER_SECOND
        while (remaining > 0) {
            lock.withLock {
                while (!running && !closed) changed.await()
                if (closed) return
                val slice = minOf(remaining, 5_000_000L)
                val before = System.nanoTime()
                changed.awaitNanos(slice)
                val elapsed = (System.nanoTime() - before).coerceAtLeast(0L)
                if (running && !closed) {
                    val used = minOf(remaining, elapsed)
                    remaining -= used
                    playedNanos += used
                }
            }
        }
    }

    override fun close() {
        lock.withLock {
            closed = true
            running = false
            changed.signalAll()
        }
    }
}

/** Start/watchdog gate: playback is "starting" until the backend really produces audio. */
internal class PlaybackGate(
    private val timeoutNs: Long = 25_000_000_000L,
    private val now: () -> Long = System::nanoTime,
) {
    private var requested: Long? = null
    fun start() { requested = now() }
    fun reset() { requested = null }
    fun waiting(running: Boolean, ended: Boolean): Boolean {
        if (running || ended) reset()
        val at = requested ?: return false
        check(now() - at < timeoutNs) { "Mixer did not start" }
        return true
    }
}

/**
 * Bundled FFmpeg-backed desktop deck. Decoding runs in a private ffmpeg process extracted from the
 * JAVE native resource jar; no system codec pack, VLC or PATH lookup is involved.
 *
 * Position comes from the real audio sink (device playback frames for Java Sound, paced PCM time
 * for the fallback sink), duration is parsed from the decoder's input header, and pause freezes
 * both without a UI clock. The process stays alive while paused; its stdout pipe provides natural
 * backpressure so no unbounded buffering occurs.
 */
internal class DesktopAudioDeck internal constructor(
    private val tap: PcmTap? = null,
    private val sinkProvider: AudioSinkProvider = AudioSinkProvider { AutoAudioSink() },
    private val prepareTimeoutMs: Long = 20_000L,
) : MusicDeck {
    override val supportsCatalogStreams: Boolean = true
    override val supportsSeek: Boolean = true
    override val supportsVolume: Boolean = true

    private val lock = Any()
    private val deckGeneration = AtomicLong(0L)
    private var current: Session? = null
    private var source: PreparedSource? = null
    private var sourceDurationMs: Long = 0L
    private var outputVolume: Float = 1f
    private val ffmpegFile: File by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { locateBundledFfmpeg() }

    override suspend fun load(media: MusicMedia) {
        val gen = deckGeneration.incrementAndGet()
        detachAndCloseAsync()
        var pendingSource: PreparedSource? = null
        var pendingSession: Session? = null
        try {
            val src = withContext(Dispatchers.IO) { prepareSource(media) }
            if (deckGeneration.get() != gen) {
                src.tempFile?.let { quiet { it.delete() } }
                return
            }
            pendingSource = src
            val executable = withContext(Dispatchers.IO) { ffmpegFile }
            if (deckGeneration.get() != gen) {
                src.tempFile?.let { quiet { it.delete() } }
                return
            }
            val created = withContext(Dispatchers.IO) {
                Session(executable, src, tap, sinkProvider, initialVolume = synchronized(lock) { outputVolume })
            }
            pendingSession = created
            val adopted = synchronized(lock) {
                if (deckGeneration.get() == gen) {
                    source = src
                    current = created
                    true
                } else {
                    false
                }
            }
            if (!adopted) {
                closeSessionAsync(created, src)
                pendingSource = null
                pendingSession = null
                return
            }
            withContext(Dispatchers.IO) {
                runInterruptible { created.awaitPrepared(prepareTimeoutMs) }
            }
            val duration = runCatching { created.snapshot().durationMs }.getOrDefault(0L)
            synchronized(lock) { if (current === created && deckGeneration.get() == gen) sourceDurationMs = duration }
            pendingSource = null
            pendingSession = null
        } catch (t: Throwable) {
            val failedSession = pendingSession
            val failedSource = pendingSource
            synchronized(lock) {
                if (current === failedSession) current = null
                if (source === failedSource) source = null
            }
            closeSessionAsync(failedSession, failedSource)
            throw t
        }
    }

    override fun resume() {
        var previous: Session? = null
        val target: Session
        synchronized(lock) {
            val existing = current ?: return
            if (existing.isEnded()) {
                val src = source ?: return
                val fresh = Session(ffmpegFile, src, tap, sinkProvider, initialVolume = outputVolume)
                previous = existing
                current = fresh
                target = fresh
            } else {
                target = existing
            }
        }
        previous?.close()
        target.resume()
    }

    override suspend fun seekTo(positionMs: Long): Boolean {
        val old: Session
        val src: PreparedSource
        val wasPlaying: Boolean
        val duration: Long
        val volume: Float
        synchronized(lock) {
            old = current ?: return false
            src = source ?: return false
            val previous = runCatching { old.snapshot() }.getOrNull() ?: return false
            wasPlaying = previous.playing || previous.starting
            duration = if (previous.durationMs > 0) previous.durationMs else sourceDurationMs
            volume = outputVolume
        }
        val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        val gen = deckGeneration.get()
        if (wasPlaying) old.pause()
        val fresh = try {
            val executable = withContext(Dispatchers.IO) { ffmpegFile }
            val created = withContext(Dispatchers.IO) {
                Session(
                    executable,
                    src,
                    tap,
                    sinkProvider,
                    startPositionMs = target,
                    knownDurationMs = duration,
                    initialVolume = volume,
                )
            }
            try {
                withContext(Dispatchers.IO) {
                    runInterruptible { created.awaitPrepared(prepareTimeoutMs) }
                }
            } catch (t: Throwable) {
                closeSessionAsync(created, null)
                throw t
            }
            created
        } catch (t: Throwable) {
            synchronized(lock) { if (current === old && deckGeneration.get() == gen && wasPlaying) old.resume() }
            throw t
        }
        val adopted = synchronized(lock) {
            if (source === src && deckGeneration.get() == gen) {
                current = fresh
                true
            } else {
                false
            }
        }
        if (!adopted) {
            closeSessionAsync(fresh, null)
            return false
        }
        closeSessionAsync(old, null)
        if (wasPlaying) fresh.resume()
        return true
    }

    override fun setVolume(volume: Float) {
        val clamped = volume.coerceIn(0f, 1f)
        synchronized(lock) {
            outputVolume = clamped
            current?.setVolume(clamped)
        }
    }

    override fun pause() {
        val session = synchronized(lock) { current } ?: return
        session.pause()
    }

    override fun snapshot(): DeckState {
        val session = synchronized(lock) { current } ?: return DeckState(0, 0, false)
        return session.snapshot()
    }

    override fun clear() {
        deckGeneration.incrementAndGet()
        detachAndCloseAsync()
    }

    private fun detachAndCloseAsync() {
        val session: Session?
        val src: PreparedSource?
        synchronized(lock) {
            session = current
            current = null
            src = source
            source = null
            sourceDurationMs = 0L
        }
        closeSessionAsync(session, src)
    }

    private fun closeSessionAsync(session: Session?, src: PreparedSource?) {
        if (session == null && src?.tempFile == null) return
        // Immediately silence output without blocking the UI/EDT thread, then join process/threads off-EDT.
        session?.requestStopFast()
        thread(start = true, isDaemon = true, name = "beygram-audio-cleanup") {
            quiet { session?.close() }
            src?.tempFile?.let { quiet { it.delete() } }
        }
    }

    private fun prepareSource(media: MusicMedia): PreparedSource = when (media) {
        MusicMedia.Demo -> {
            val file = File.createTempFile("beygram-afterglow-", ".wav")
            try {
                file.writeBytes(afterglowWav())
            } catch (t: Throwable) {
                quiet { file.delete() }
                throw t
            }
            PreparedSource(file.absolutePath, file, isStream = false, trackId = "demo:afterglow", urlHost = "local")
        }
        is MusicMedia.Local -> {
            val file = File(media.ref).absoluteFile
            require(file.isFile) { "Audio file is not available" }
            PreparedSource(file.path, null, isStream = false, trackId = "local:${file.name}", urlHost = "local")
        }
        is MusicMedia.Stream -> {
            val uri = runCatching { URI(media.url) }.getOrNull()
            val scheme = uri?.scheme?.lowercase()
            require(scheme == "http" || scheme == "https") { "Unsupported audio stream" }
            val headers = media.headers.mapKeys { (name, _) ->
                require(name.matches(Regex("[A-Za-z0-9-]+"))) { "Unsupported audio stream header" }
                name
            }.mapValues { (_, value) ->
                require(value.none { it == '\r' || it == '\n' || it.code < 0x20 }) { "Unsupported audio stream header" }
                value
            }
            val safeHost = uri?.host.orEmpty().ifBlank { "unknown" }
            PreparedSource(
                input = media.url,
                tempFile = null,
                isStream = true,
                headers = headers,
                trackId = media.trackId.ifBlank { "stream" },
                urlHost = safeHost,
            )
        }
    }

    private class PreparedSource(
        val input: String,
        val tempFile: File?,
        val isStream: Boolean,
        val headers: Map<String, String> = emptyMap(),
        val trackId: String = "",
        val urlHost: String = "",
    )

    private class Session(
        ffmpeg: File,
        source: PreparedSource,
        private val tap: PcmTap?,
        sinkProvider: AudioSinkProvider,
        private val startPositionMs: Long = 0L,
        private val knownDurationMs: Long = 0L,
        initialVolume: Float = 1f,
    ) {
        private val stateLock = ReentrantLock()
        private val stateChanged = stateLock.newCondition()
        private val gate = PlaybackGate()
        private val preparedLatch = CountDownLatch(1)
        private val sink: AudioSink = sinkProvider.create()
        private val process: Process
        private val reader: PcmStreamReader
        private val stderrThread: Thread
        private val workerThread: Thread

        @Volatile private var closed = false
        @Volatile private var disposed = false
        @Volatile private var volume: Float = initialVolume.coerceIn(0f, 1f)
        private val sourceMeta = source
        private var wantPlay = false
        private var started = false
        private var ended = false
        private var endedNaturally = false
        private var earlyEof = false
        private var endReason: String? = null
        private var prepared = false
        private var probed = false
        private var pending: ByteArray? = null
        private var error: String? = null
        private var durationMs = if (knownDurationMs > 0L) knownDurationMs else 0L
        private var bytesRead = 0L
        private val stderrTail = ArrayDeque<String>(14)

        init {
            val command = buildList {
                add(ffmpeg.absolutePath)
                add("-hide_banner")
                add("-nostdin")
                add("-nostats")
                add("-loglevel")
                add("info")
                if (source.isStream) {
                    // Remote streams must never be able to read local files through a playlist.
                    add("-protocol_whitelist")
                    add("http,https,tcp,tls,crypto")
                    // Resilient HTTP reconnects prevent ~10s CDN hiccups from causing silent early EOF.
                    add("-reconnect")
                    add("1")
                    add("-reconnect_streamed")
                    add("1")
                    add("-reconnect_on_network_error")
                    add("1")
                    add("-reconnect_delay_max")
                    add("2")
                    add("-rw_timeout")
                    add("15000000")
                    val userAgent = source.headers.entries
                        .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value
                    if (userAgent != null) {
                        add("-user_agent")
                        add(userAgent)
                    }
                    val extraHeaders = source.headers.filterNot { it.key.equals("User-Agent", ignoreCase = true) }
                    if (extraHeaders.isNotEmpty()) {
                        add("-headers")
                        add(extraHeaders.entries.joinToString("\r\n") { "${it.key}: ${it.value}" } + "\r\n")
                    }
                }
                if (startPositionMs > 0L) {
                    // Input-side seek keeps remote streams from decoding everything before the target.
                    add("-ss")
                    add(formatSeconds(startPositionMs))
                }
                add("-i")
                add(source.input)
                add("-vn")
                add("-sn")
                add("-dn")
                add("-f")
                add("s16le")
                add("-acodec")
                add("pcm_s16le")
                add("-ac")
                add(DESKTOP_AUDIO_CHANNELS.toString())
                add("-ar")
                add(DESKTOP_AUDIO_SAMPLE_RATE.toString())
                add("pipe:1")
            }
            val startedProcess = ProcessBuilder(command).redirectErrorStream(false).start()
            process = startedProcess
            quiet { startedProcess.outputStream.close() }
            reader = PcmStreamReader(startedProcess.inputStream)
            stderrThread = thread(start = true, isDaemon = true, name = "beygram-audio-log") { readStderr() }
            workerThread = thread(start = true, isDaemon = true, name = "beygram-audio-pcm") { runWorker() }
        }

        fun awaitPrepared(timeoutMs: Long) {
            val signalled = preparedLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
            if (!signalled) throw IllegalStateException("Audio decoder did not start in time")
            stateLock.withLock {
                // The input probe header (duration) is written before PCM; let the stderr thread
                // catch up so the first snapshot after resume reports the real duration.
                var remaining = 1_000_000_000L
                while (!probed && error == null && !closed && remaining > 0) {
                    remaining = stateChanged.awaitNanos(remaining)
                }
                error?.let { throw IllegalStateException(it) }
                check(prepared && !closed) { "Audio decoder did not start" }
            }
        }

        fun isEnded(): Boolean = stateLock.withLock { ended }

        fun resume() {
            var failed = false
            stateLock.withLock {
                if (closed) return
                error?.let { throw IllegalStateException(it) }
                check(!ended) { "Playback ended" }
                try {
                    sink.start()
                } catch (_: Exception) {
                    failed = true
                } catch (_: LinkageError) {
                    failed = true
                }
                if (failed) {
                    error = "Audio output failed"
                    wantPlay = false
                    started = false
                    gate.reset()
                } else {
                    wantPlay = true
                    started = false
                    gate.start()
                }
                stateChanged.signalAll()
            }
            if (failed) preparedLatch.countDown()
        }

        fun pause() {
            stateLock.withLock {
                wantPlay = false
                started = false
                gate.reset()
                quiet { sink.pause() }
                stateChanged.signalAll()
            }
        }

        fun setVolume(value: Float) {
            volume = value.coerceIn(0f, 1f)
        }

        fun snapshot(): DeckState = stateLock.withLock {
            if (closed) return DeckState(0, 0, false)
            error?.let { throw IllegalStateException(it) }
            val duration = durationMs
            val rawPosition = (startPositionMs + sink.positionMs()).coerceAtLeast(0L)
            val position = if (duration > 0) rawPosition.coerceAtMost(duration) else rawPosition
            when {
                earlyEof -> DeckState(
                    positionMs = position,
                    durationMs = duration,
                    playing = false,
                    starting = false,
                    endedNaturally = false,
                    earlyEof = true,
                    endReason = endReason,
                )
                ended -> DeckState(
                    positionMs = if (duration > 0) duration else position,
                    durationMs = duration,
                    playing = false,
                    starting = false,
                    endedNaturally = endedNaturally,
                    earlyEof = false,
                    endReason = endReason,
                )
                !wantPlay -> DeckState(position, duration, false, false)
                else -> {
                    val playing = started
                    val starting = !playing && gate.waiting(playing, ended)
                    DeckState(position, duration, playing, starting)
                }
            }
        }

        fun requestStopFast() {
            stateLock.withLock {
                if (closed) return
                closed = true
                wantPlay = false
                started = false
                gate.reset()
                stateChanged.signalAll()
            }
            preparedLatch.countDown()
            quiet { sink.pause() }
        }

        fun close() {
            stateLock.withLock {
                if (disposed) return
                disposed = true
                closed = true
                wantPlay = false
                started = false
                gate.reset()
                stateChanged.signalAll()
            }
            preparedLatch.countDown()
            quiet { sink.close() }
            quiet { process.destroy() }
            try {
                if (!process.waitFor(400, TimeUnit.MILLISECONDS)) {
                    quiet { process.destroyForcibly() }
                    process.waitFor(400, TimeUnit.MILLISECONDS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            quiet { process.inputStream.close() }
            quiet { process.errorStream.close() }
            quiet { process.outputStream.close() }
            workerThread.interrupt()
            stderrThread.interrupt()
            quiet { workerThread.join(1000) }
            quiet { stderrThread.join(500) }
        }

        private fun readStderr() {
            try {
                BufferedReader(InputStreamReader(process.errorStream, Charsets.UTF_8)).use { input ->
                    while (true) {
                        val line = input.readLine() ?: break
                        stateLock.withLock {
                            if (stderrTail.size >= 12) stderrTail.removeFirst()
                            stderrTail.addLast(line.take(200))
                        }
                        val match = DURATION_PATTERN.find(line)
                        if (match != null) {
                            val hours = match.groupValues[1].toLongOrNull()
                            val minutes = match.groupValues[2].toLongOrNull()
                            val seconds = match.groupValues[3].toDoubleOrNull()
                            val ms = if (hours != null && minutes != null && seconds != null) {
                                hours * 3_600_000L + minutes * 60_000L + (seconds * 1000.0).roundToLong()
                            } else 0L
                            stateLock.withLock {
                                if (!closed) {
                                    probed = true
                                    if (ms > 0 && durationMs <= 0L) durationMs = ms
                                    stateChanged.signalAll()
                                }
                            }
                        } else if (line.contains("Duration:") || line.startsWith("Stream #0") ||
                            line.startsWith("Output #") || line.startsWith("Stream mapping:")
                        ) {
                            stateLock.withLock {
                                if (!closed) {
                                    probed = true
                                    stateChanged.signalAll()
                                }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // The process was closed or its stderr disappeared; the worker reports failures.
            } finally {
                stateLock.withLock {
                    probed = true
                    stateChanged.signalAll()
                }
            }
        }

        private fun runWorker() {
            try {
                val first = reader.readChunk()
                if (first == null) {
                    val code = waitForExit()
                    if (!closed) fail(if (code == 0) "Audio decoder produced no audio" else "Audio decoder failed (exit $code)")
                    return
                }
                stateLock.withLock {
                    if (closed) return
                    pending = first
                    prepared = true
                    stateChanged.signalAll()
                }
                preparedLatch.countDown()
                while (true) {
                    val buffered: ByteArray? = stateLock.withLock {
                        while (!wantPlay && !closed) stateChanged.await()
                        if (closed) return
                        pending.also { pending = null }
                    }
                    val chunk: ByteArray
                    if (buffered != null) {
                        chunk = buffered
                    } else {
                        val next = reader.readChunk()
                        if (next == null) {
                            finish()
                            return
                        }
                        chunk = next
                    }
                    stateLock.withLock {
                        while (!wantPlay && !closed) stateChanged.await()
                        if (closed) return
                        if (error != null) return
                        bytesRead += chunk.size
                        started = true
                    }
                    deliverTap(chunk)
                    val output = applyGain(chunk, volume)
                    sink.write(output, 0, output.size)
                }
            } catch (t: Throwable) {
                if (t is InterruptedException) Thread.currentThread().interrupt()
                if (!closed) fail("Audio decoder failed")
            }
        }

        private fun finish() {
            val code = waitForExit()
            if (closed) return
            quiet { stderrThread.join(500) }
            val actualPosMs = (startPositionMs + sink.positionMs()).coerceAtLeast(0L)
            val snapDuration: Long
            val snapBytes: Long
            val tail: String
            stateLock.withLock {
                snapDuration = durationMs
                snapBytes = bytesRead
                tail = stderrTail.joinToString(" | ")
            }
            if (code == 0) {
                val isEarly = isEarlyStreamEof(actualPosMs, snapDuration)
                val reason = if (isEarly) "early_eof" else "natural_eof"
                logStreamEvent(reason, code, actualPosMs, snapDuration, snapBytes, tail)
                stateLock.withLock {
                    if (closed) return
                    ended = !isEarly
                    endedNaturally = !isEarly
                    earlyEof = isEarly
                    endReason = reason
                    wantPlay = false
                    started = false
                    gate.reset()
                    quiet { sink.pause() }
                    stateChanged.signalAll()
                }
            } else {
                logStreamEvent("exit_error", code, actualPosMs, snapDuration, snapBytes, tail)
                fail("Audio decoder failed (exit $code)")
            }
        }

        private fun logStreamEvent(
            reason: String,
            exitCode: Int?,
            positionMs: Long,
            durationMs: Long,
            bytes: Long,
            tail: String,
        ) {
            System.err.println(
                "[BeyGramAudio] stream_event trackId=${sourceMeta.trackId} host=${sourceMeta.urlHost} " +
                    "bytesRead=$bytes exitCode=${exitCode ?: "n/a"} positionMs=$positionMs " +
                    "durationMs=$durationMs reason=$reason stderrTail=\"${tail.replace('\n', ' ').take(400)}\"",
            )
        }

        private fun waitForExit(): Int {
            return try {
                if (process.waitFor(3, TimeUnit.SECONDS)) {
                    process.exitValue()
                } else {
                    process.destroy()
                    if (process.waitFor(1, TimeUnit.SECONDS)) process.exitValue() else -1
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                -1
            }
        }

        private fun fail(message: String) {
            val actualPosMs = (startPositionMs + sink.positionMs()).coerceAtLeast(0L)
            val snapDuration: Long
            val snapBytes: Long
            val tail: String
            stateLock.withLock {
                if (closed) return
                snapDuration = durationMs
                snapBytes = bytesRead
                tail = stderrTail.joinToString(" | ")
                if (error == null) error = message
                wantPlay = false
                started = false
                gate.reset()
                stateChanged.signalAll()
            }
            logStreamEvent("error:$message", null, actualPosMs, snapDuration, snapBytes, tail)
            preparedLatch.countDown()
            quiet { sink.pause() }
            quiet { process.destroy() }
        }

        private fun deliverTap(data: ByteArray) {
            val consumer = tap ?: return
            try {
                val samples = ShortArray(data.size / BYTES_PER_SAMPLE)
                ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(samples)
                consumer.onPcm(samples, DESKTOP_AUDIO_SAMPLE_RATE, DESKTOP_AUDIO_CHANNELS)
            } catch (_: Exception) {
                // A diagnostic consumer must not break playback.
            }
        }
    }

    private class PcmStreamReader(private val input: InputStream) {
        /** Reads complete 4-byte PCM frames into fixed-size chunks; null means clean EOF. */
        fun readChunk(): ByteArray? {
            val buffer = ByteArray(CHUNK_BYTES)
            var total = 0
            while (total < CHUNK_BYTES) {
                val n = input.read(buffer, total, CHUNK_BYTES - total)
                if (n < 0) break
                if (n == 0) continue
                total += n
            }
            val aligned = total - total % BYTES_PER_FRAME
            if (aligned == 0) return null
            return if (aligned == buffer.size) buffer else buffer.copyOf(aligned)
        }
    }

    /** Java Sound output; position is the device's rendered frame counter, frozen while stopped. */
    private class JavaSoundSink : AudioSink {
        private val lock = ReentrantLock()
        private val changed = lock.newCondition()
        private val format = AudioFormat(
            DESKTOP_AUDIO_SAMPLE_RATE.toFloat(),
            16,
            DESKTOP_AUDIO_CHANNELS,
            true,
            false,
        )
        private var line: SourceDataLine? = null
        private var paused = true
        private var closed = false

        override fun start() {
            lock.withLock {
                if (closed) return
                var current = line
                if (current == null) {
                    current = AudioSystem.getSourceDataLine(format).also { opened ->
                        try {
                            opened.open(format, 48_000) // about 250 ms of buffer bounds latency.
                        } catch (t: Throwable) {
                            quiet { opened.close() }
                            throw t
                        }
                    }
                    line = current
                }
                paused = false
                current.start()
                changed.signalAll()
            }
        }

        override fun pause() {
            lock.withLock {
                paused = true
                quiet { line?.stop() }
                changed.signalAll()
            }
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            var position = offset
            var remaining = length
            while (remaining > 0) {
                lock.withLock {
                    while ((paused || line == null) && !closed) changed.await()
                    if (closed) return
                    val current = line ?: return
                    val available = current.available()
                    if (available <= 0) {
                        changed.await(3, TimeUnit.MILLISECONDS)
                        return@withLock
                    }
                    val count = minOf(remaining, available)
                    current.write(bytes, position, count)
                    position += count
                    remaining -= count
                }
            }
        }

        override fun positionMs(): Long = lock.withLock {
            val current = line ?: return 0L
            current.longFramePosition.coerceAtLeast(0L) * 1000L / DESKTOP_AUDIO_SAMPLE_RATE
        }

        override fun close() {
            lock.withLock {
                if (closed) return
                closed = true
                paused = true
                quiet { line?.stop() }
                quiet { line?.flush() }
                quiet { line?.close() }
                line = null
                changed.signalAll()
            }
        }
    }

    /** Prefers a real output device; falls back to honest real-time pacing when none exists. */
    private class AutoAudioSink : AudioSink {
        private val lock = Any()
        private var delegate: AudioSink? = null
        private var closed = false

        private fun delegateLocked(): AudioSink? {
            if (closed) return null
            delegate?.let { return it }
            val java = JavaSoundSink()
            val chosen: AudioSink = try {
                java.start()
                java
            } catch (_: Exception) {
                quiet { java.close() }
                PacedAudioSink().also { it.start() }
            } catch (_: LinkageError) {
                quiet { java.close() }
                PacedAudioSink().also { it.start() }
            }
            delegate = chosen
            return chosen
        }

        override fun start() {
            synchronized(lock) {
                if (closed) return
                delegateLocked()?.start()
            }
        }

        override fun pause() {
            synchronized(lock) { delegate?.pause() }
        }

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val sink = synchronized(lock) { delegateLocked() } ?: return
            sink.write(bytes, offset, length)
        }

        override fun positionMs(): Long = synchronized(lock) { delegate?.positionMs() ?: 0L }

        override fun close() {
            synchronized(lock) {
                closed = true
                val current = delegate
                delegate = null
                quiet { current?.close() }
            }
        }
    }

    companion object {
        private fun formatSeconds(ms: Long): String {
            val whole = ms / 1000L
            val millis = ms % 1000L
            val seconds = (whole % 60L).toString().padStart(2, '0')
            val minutes = ((whole / 60L) % 60L).toString().padStart(2, '0')
            val hours = (whole / 3600L).toString().padStart(2, '0')
            return "$hours:$minutes:$seconds.${millis.toString().padStart(3, '0')}"
        }

        /** Applies the deck output gain to signed 16-bit little-endian stereo PCM without touching the tap. */
        private fun applyGain(chunk: ByteArray, gain: Float): ByteArray {
            if (gain >= 0.999f) return chunk
            val clamped = gain.coerceIn(0f, 1f)
            val out = ByteArray(chunk.size)
            var i = 0
            while (i + 1 < chunk.size) {
                val sample = ((chunk[i].toInt() and 0xFF) or (chunk[i + 1].toInt() shl 8)).toShort().toInt()
                val scaled = (sample * clamped).toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                out[i] = (scaled and 0xFF).toByte()
                out[i + 1] = ((scaled shr 8) and 0xFF).toByte()
                i += 2
            }
            return out
        }

        /** Returns null when this build carries no native decoder for the host OS/architecture. */
        fun open(
            tap: PcmTap? = null,
            sinkProvider: AudioSinkProvider = AudioSinkProvider { AutoAudioSink() },
        ): DesktopAudioDeck? {
            if (!isBundledDecoderPresent()) return null
            return DesktopAudioDeck(tap, sinkProvider)
        }

        internal fun isBundledDecoderPresent(): Boolean {
            val name = bundledFfmpegResourceName()
            return DesktopAudioDeck::class.java.classLoader?.getResource(name) != null ||
                Thread.currentThread().contextClassLoader?.getResource(name) != null
        }

        private fun bundledFfmpegResourceName(): String {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val arch = System.getProperty("os.arch").orEmpty()
            val suffix = when {
                os.contains("windows") -> ".exe"
                os.contains("mac") -> "-osx"
                else -> ""
            }
            return "ws/schild/jave/nativebin/ffmpeg-$arch$suffix"
        }

        private fun locateBundledFfmpeg(): File {
            val locator = DefaultFFMPEGLocator()
            val executable = File(locator.executablePath)
            check(executable.isFile && executable.length() > 0) { "Bundled audio decoder is unavailable" }
            return executable
        }
    }
}
