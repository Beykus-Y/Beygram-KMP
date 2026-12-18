package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import ws.schild.jave.process.ffmpeg.DefaultFFMPEGLocator
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.abs

/**
 * JVM/Desktop voice recorder capturing mono 16-bit PCM via `javax.sound.sampled`
 * and encoding to OGG/Opus with the bundled JAVE FFmpeg executable (WAVE fallback).
 */
actual class PlatformAudioNoteRecorder internal constructor(
    @Suppress("unused") scope: CoroutineScope,
    private val onFinished: (RecordedVoiceNote) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val activeFlag = AtomicBoolean(false)

    private var _active by mutableStateOf(false)
    actual val active: Boolean get() = _active
    private var _locked by mutableStateOf(false)
    actual val locked: Boolean get() = _locked
    private var _canceling by mutableStateOf(false)
    actual val canceling: Boolean get() = _canceling
    private var _elapsedMs by mutableLongStateOf(0L)
    actual val elapsedMs: Long get() = _elapsedMs
    private var _liveAmplitudes by mutableStateOf<List<Float>>(emptyList())
    actual val liveAmplitudes: List<Float> get() = _liveAmplitudes

    private val stateLock = Any()
    private var line: TargetDataLine? = null
    private var startJob: Job? = null
    private var captureJob: Job? = null
    private var starting = false
    private var finishing = false
    private var disposed = false
    private var sessionGeneration = 0
    private var sampleRate = 48_000
    private var startedAtMs = 0L
    private var startError: String? = null
    private val pcmBuffer = ByteArrayOutputStream()
    private val amplitudes = mutableListOf<Int>()
    private val amplitudesLock = Any()

    actual fun press() {
        if (activeFlag.get() || starting || finishing) return
        val generation = ++sessionGeneration
        synchronized(pcmBuffer) { pcmBuffer.reset() }
        synchronized(amplitudesLock) { amplitudes.clear() }
        _liveAmplitudes = emptyList()
        _elapsedMs = 0L
        _locked = false
        _canceling = false
        startedAtMs = System.currentTimeMillis()
        startError = null
        starting = true
        activeFlag.set(true)
        _active = true

        startJob = workerScope.launch {
            val opened = withContext(Dispatchers.IO) { runCatching { openMicrophoneLine() }.getOrNull() }
            if (opened == null) {
                startError = "Нет доступного микрофона для записи"
                starting = false
                if (activeFlag.get() && sessionGeneration == generation) {
                    activeFlag.set(false)
                    _active = false
                    _locked = false
                    onError(startError ?: "Нет доступного микрофона для записи")
                }
                return@launch
            }
            val (targetLine, format) = opened
            if (!activeFlag.get() || sessionGeneration != generation) {
                withContext(Dispatchers.IO) { runCatching { targetLine.close() } }
                starting = false
                return@launch
            }
            synchronized(stateLock) {
                sampleRate = format.sampleRate.toInt()
                line = targetLine
            }
            starting = false
            val job = workerScope.launch(Dispatchers.IO) {
                val chunkBytes = (sampleRate / 10) * 2 // 100ms of 16-bit mono PCM
                val buffer = ByteArray(chunkBytes)
                while (activeFlag.get() && sessionGeneration == generation) {
                    val read = try {
                        targetLine.read(buffer, 0, buffer.size)
                    } catch (_: Exception) {
                        -1
                    }
                    if (read < 0) break
                    if (read == 0) {
                        delay(10)
                        continue
                    }
                    synchronized(pcmBuffer) { pcmBuffer.write(buffer, 0, read) }
                    val peak = peakAmplitude16Bit(buffer, read)
                    synchronized(amplitudesLock) { amplitudes.add(peak) }
                    val normalized = (peak / 32767f).coerceIn(0.05f, 1f)
                    withContext(Dispatchers.Main.immediate) {
                        if (sessionGeneration == generation && activeFlag.get()) {
                            _elapsedMs = System.currentTimeMillis() - startedAtMs
                            _liveAmplitudes = (_liveAmplitudes + normalized).takeLast(24)
                        }
                    }
                }
            }
            captureJob = job
        }
    }

    actual fun onDrag(cancelNow: Boolean) {
        _canceling = cancelNow
    }

    actual fun lock() {
        if (activeFlag.get() || starting) {
            _locked = true
            _canceling = false
        }
    }

    actual fun release(cancel: Boolean) {
        if (!activeFlag.get() || _locked) return
        if (cancel) discard() else finish()
    }

    actual fun finishLocked() {
        if (activeFlag.get() && _locked) finish()
    }

    actual fun discardLocked() {
        if (activeFlag.get() && _locked) discard()
    }

    actual fun dispose() {
        disposed = true
        if (activeFlag.get()) {
            discard()
        } else if (!starting && !finishing) {
            workerScope.cancel()
        }
    }

    private fun finish() {
        if (!activeFlag.getAndSet(false)) return
        _active = false
        _locked = false
        _canceling = false
        finishing = true
        val durationMs = System.currentTimeMillis() - startedAtMs
        val pendingStart = startJob
        startJob = null
        workerScope.launch {
            pendingStart?.join()
            val currentLine: TargetDataLine?
            val capture: Job?
            synchronized(stateLock) {
                currentLine = line
                line = null
                capture = captureJob
                captureJob = null
            }
            withContext(Dispatchers.IO) {
                runCatching { currentLine?.stop() }
                runCatching { currentLine?.close() }
            }
            withTimeoutOrNull(1_000) { capture?.join() }
            capture?.cancel()

            if (durationMs < 1_000L) {
                synchronized(pcmBuffer) { pcmBuffer.reset() }
                finishing = false
                if (!disposed) onError(startError ?: "Удерживайте дольше, чтобы записать голосовое сообщение")
                if (disposed) workerScope.cancel()
                return@launch
            }
            val wave = synchronized(amplitudesLock) { amplitudes.toList() }
            val encoded = withContext(Dispatchers.IO) {
                val pcmBytes = synchronized(pcmBuffer) {
                    pcmBuffer.toByteArray().also { pcmBuffer.reset() }
                }
                if (pcmBytes.isEmpty()) {
                    null
                } else {
                    val durationSec = ((durationMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                    encodePcmToVoiceFile(pcmBytes, sampleRate)?.let { it to durationSec }
                }
            }
            finishing = false
            if (encoded == null) {
                if (!disposed) onError(startError ?: "Не удалось сохранить голосовое сообщение")
            } else if (disposed) {
                withContext(Dispatchers.IO) { runCatching { encoded.first.file.parentFile?.deleteRecursively() } }
            } else {
                onFinished(
                    RecordedVoiceNote(
                        path = encoded.first.file.absolutePath,
                        fileName = encoded.first.file.name,
                        mimeType = encoded.first.mimeType,
                        durationSeconds = encoded.second,
                        waveform = packTdLibWaveform(wave),
                    )
                )
            }
            if (disposed) workerScope.cancel()
        }
    }

    private fun discard() {
        if (!activeFlag.getAndSet(false)) return
        _active = false
        _locked = false
        _canceling = false
        finishing = true
        val pendingStart = startJob
        startJob = null
        val currentLine: TargetDataLine?
        val capture: Job?
        synchronized(stateLock) {
            currentLine = line
            line = null
            capture = captureJob
            captureJob = null
        }
        workerScope.launch {
            pendingStart?.join()
            withContext(Dispatchers.IO) {
                runCatching { currentLine?.stop() }
                runCatching { currentLine?.close() }
            }
            capture?.cancel()
            synchronized(pcmBuffer) { pcmBuffer.reset() }
            finishing = false
            if (disposed) workerScope.cancel()
        }
    }

    private fun openMicrophoneLine(): Pair<TargetDataLine, AudioFormat>? {
        for (rate in listOf(48_000f, 16_000f)) {
            val format = AudioFormat(rate, 16, 1, true, false)
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (AudioSystem.isLineSupported(info)) {
                val opened = runCatching {
                    (AudioSystem.getLine(info) as TargetDataLine).apply {
                        open(format)
                        start()
                    }
                }.getOrNull()
                if (opened != null) return opened to format
            }
        }
        return null
    }
}

internal data class EncodedVoiceFile(val file: File, val mimeType: String)

internal fun peakAmplitude16Bit(pcm: ByteArray, length: Int): Int {
    var peak = 0
    var i = 0
    while (i + 1 < length) {
        val sample = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
        val absVal = abs(sample)
        if (absVal > peak) peak = absVal
        i += 2
    }
    return peak
}

private val bundledVoiceFfmpeg: File? by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
    runCatching {
        File(DefaultFFMPEGLocator().executablePath)
    }.getOrNull()?.takeIf { it.isFile && it.length() > 0L }
}

/** Returns the bundled JAVE FFmpeg executable, or null when this host has no bundled binary. */
internal fun resolveVoiceFfmpegExecutable(): File? = bundledVoiceFfmpeg

internal fun encodePcmToVoiceFile(
    pcmBytes: ByteArray,
    sampleRate: Int,
    outputDir: File? = null,
): EncodedVoiceFile? {
    if (pcmBytes.isEmpty()) return null
    val sessionDir = if (outputDir != null) {
        File(outputDir, UUID.randomUUID().toString()).also { dir ->
            if (!dir.mkdirs() && !dir.isDirectory) return null
        }
    } else {
        runCatching { Files.createTempDirectory("beygram-voice-").toFile() }.getOrNull() ?: return null
    }
    val wavFile = File(sessionDir, "voice-note.wav")
    val oggFile = File(sessionDir, "voice-note.ogg")
    var result: EncodedVoiceFile? = null
    try {
        val format = AudioFormat(sampleRate.toFloat(), 16, 1, true, false)
        val frameCount = (pcmBytes.size / format.frameSize).toLong()
        AudioInputStream(ByteArrayInputStream(pcmBytes), format, frameCount).use { ais ->
            AudioSystem.write(ais, AudioFileFormat.Type.WAVE, wavFile)
        }
        val ffmpeg = resolveVoiceFfmpegExecutable()
        val ffmpegOk = ffmpeg != null && runFfmpegConversion(ffmpeg, wavFile, oggFile)
        result = when {
            ffmpegOk && oggFile.isFile && oggFile.length() > 0L -> {
                wavFile.delete()
                EncodedVoiceFile(oggFile, "audio/ogg")
            }
            wavFile.isFile && wavFile.length() > 0L -> {
                oggFile.delete()
                EncodedVoiceFile(wavFile, "audio/wav")
            }
            else -> null
        }
    } catch (_: Exception) {
        result = null
    } finally {
        if (result == null) {
            runCatching { sessionDir.deleteRecursively() }
        }
    }
    return result
}

private fun runFfmpegConversion(executable: File, wavFile: File, oggFile: File): Boolean {
    val process = try {
        ProcessBuilder(
            executable.absolutePath, "-y", "-nostdin", "-loglevel", "error",
            "-i", wavFile.absolutePath,
            "-c:a", "libopus", "-b:a", "64k", "-ac", "1", "-ar", "48000",
            oggFile.absolutePath,
        ).redirectErrorStream(true).start()
    } catch (_: Exception) {
        return false
    }
    val drain = Thread({
        runCatching {
            process.inputStream.use { input ->
                input.copyTo(OutputStream.nullOutputStream())
            }
        }
    }, "beygram-voice-ffmpeg-drain").apply {
        isDaemon = true
        start()
    }
    var finished = false
    try {
        finished = process.waitFor(20, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            process.waitFor(2, TimeUnit.SECONDS)
        }
    } catch (_: InterruptedException) {
        runCatching { process.destroyForcibly() }
        Thread.currentThread().interrupt()
    }
    runCatching { drain.join(2_000) }
    if (drain.isAlive) drain.interrupt()
    return finished && process.exitValue() == 0 && oggFile.isFile && oggFile.length() > 0L
}

@Composable
actual fun rememberPlatformVoiceRecorder(
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnError by rememberUpdatedState(onError)
    val recorder = remember {
        PlatformAudioNoteRecorder(
            scope = scope,
            onFinished = { currentOnFinished(it) },
            onError = { currentOnError(it) },
        )
    }
    DisposableEffect(recorder) {
        onDispose { recorder.dispose() }
    }
    return recorder
}

@Composable
actual fun rememberMicrophonePermissionState(): Pair<Boolean, () -> Unit> = true to {}
