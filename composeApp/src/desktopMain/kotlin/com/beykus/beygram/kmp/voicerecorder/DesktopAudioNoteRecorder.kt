package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import javax.sound.sampled.AudioFileFormat
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioInputStream
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.TargetDataLine
import kotlin.math.abs

/**
 * JVM/Desktop voice recorder capturing mono 16-bit PCM via `javax.sound.sampled`
 * and encoding to OGG/Opus (`libopus` via `ffmpeg` when available, with WAVE fallback).
 */
actual class PlatformAudioNoteRecorder internal constructor(
    private val scope: CoroutineScope,
    private val accountRoot: String,
    private val onFinished: (RecordedVoiceNote) -> Unit,
    private val onError: (String) -> Unit,
) {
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

    private var line: TargetDataLine? = null
    private var captureJob: Job? = null
    private var sampleRate = 48_000
    private var startedAtMs = 0L
    private var pcmBuffer = ByteArrayOutputStream()
    @Volatile private var generation = 0L
    private var encoding = false
    private val amplitudes = mutableListOf<Int>()

    actual fun press() {
        if (active || encoding) return
        val opened = openMicrophoneLine()
        if (opened == null) {
            onError("No microphone input device available")
            return
        }
        val (targetLine, format) = opened
        sampleRate = format.sampleRate.toInt()
        line = targetLine
        val myBytes = ByteArrayOutputStream()
        pcmBuffer = myBytes
        val token = ++generation
        amplitudes.clear()
        _liveAmplitudes = emptyList()
        startedAtMs = System.currentTimeMillis()
        _elapsedMs = 0L
        _locked = false
        _canceling = false
        _active = true

        try { targetLine.start() } catch (_: Exception) {
            discard()
            onError("Microphone could not start")
            return
        }
        captureJob = scope.launch(Dispatchers.IO) {
            val rateCap = sampleRate * 2 * MAX_VOICE_SECONDS
            val chunkBytes = (sampleRate / 10) * 2 // 100ms of 16-bit mono PCM
            val buffer = ByteArray(chunkBytes)
            while (_active && generation == token) {
                val read = try { targetLine.read(buffer, 0, buffer.size) } catch (_: Exception) {
                    withContext(Dispatchers.Main.immediate) {
                        if (active && generation == token) { discard(); onError("Microphone disconnected") }
                    }
                    break
                }
                if (read > 0) {
                    if (myBytes.size() + read > rateCap) {
                        withContext(Dispatchers.Main.immediate) { if (active && generation == token) finish() }
                        break
                    }
                    synchronized(myBytes) { myBytes.write(buffer, 0, read) }
                    val peak = peakAmplitude16Bit(buffer, read)
                    val normalized = (peak / 32767f).coerceIn(0.05f, 1f)
                    withContext(Dispatchers.Main.immediate) {
                        if (!active || generation != token) return@withContext
                        amplitudes.add(peak)
                        _elapsedMs = System.currentTimeMillis() - startedAtMs
                        _liveAmplitudes = (_liveAmplitudes + normalized).takeLast(24)
                    }
                }
            }
        }
    }

    actual fun onDrag(cancelNow: Boolean) {
        _canceling = cancelNow
    }

    actual fun lock() {
        if (active) {
            _locked = true
            _canceling = false
        }
    }

    actual fun release(cancel: Boolean) {
        if (!active || locked) return
        if (cancel) discard() else finish()
    }

    actual fun finishLocked() {
        if (active && locked) finish()
    }

    actual fun discardLocked() {
        if (active && locked) discard()
    }

    actual fun dispose() {
        generation++
        encoding = false
        if (active) discard()
    }

    private fun finish() {
        _active = false
        _locked = false
        _canceling = false
        val durationMs = System.currentTimeMillis() - startedAtMs
        val currentLine = line
        line = null
        val job = captureJob
        captureJob = null
        runCatching { currentLine?.stop() }
        runCatching { currentLine?.close() }
        if (durationMs < 1_000L) {
            job?.cancel()
            synchronized(pcmBuffer) { pcmBuffer.reset() }
            onError("Hold longer to record a voice message")
            return
        }
        val recordedWaveform = packTdLibWaveform(amplitudes.toList())
        val rate = sampleRate
        val bytes = pcmBuffer
        val token = generation
        encoding = true
        scope.launch(Dispatchers.IO) {
            job?.join()
            val pcmBytes = synchronized(bytes) {
                bytes.toByteArray().also { bytes.reset() }
            }
            if (pcmBytes.isEmpty()) {
                withContext(Dispatchers.Main.immediate) { encoding = false; if (generation == token) onError("Voice recording was empty") }
                return@launch
            }
            val durationSec = ((pcmBytes.size / 2L + rate - 1) / rate).toInt().coerceIn(1, MAX_VOICE_SECONDS)
            val encoded = encodePcmToVoiceFile(pcmBytes, rate, File(accountRoot, "voice-drafts"))
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main.immediate) {
                if (generation != token) { encoded?.let { discardOwnedDraft(accountRoot, it.file.absolutePath) }; return@withContext }
                encoding = false
                if (encoded == null) {
                    onError("Could not save voice recording")
                } else {
                    onFinished(
                        RecordedVoiceNote(
                            path = encoded.file.absolutePath,
                            fileName = encoded.file.name,
                            mimeType = encoded.mimeType,
                            durationSeconds = durationSec,
                            waveform = recordedWaveform,
                        )
                    )
                }
            }
        }
    }

    private fun discard() {
        _active = false
        _locked = false
        _canceling = false
        val currentLine = line
        line = null
        captureJob?.cancel()
        captureJob = null
        runCatching { currentLine?.stop() }
        runCatching { currentLine?.close() }
        synchronized(pcmBuffer) { pcmBuffer.reset() }
    }

    private fun openMicrophoneLine(): Pair<TargetDataLine, AudioFormat>? {
        for (rate in listOf(48_000f, 16_000f)) {
            val format = AudioFormat(rate, 16, 1, true, false)
            val info = DataLine.Info(TargetDataLine::class.java, format)
            if (AudioSystem.isLineSupported(info)) {
                val opened = runCatching {
                    (AudioSystem.getLine(info) as TargetDataLine).apply { open(format) }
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

@Composable
actual fun rememberPlatformVoiceRecorder(
    accountRoot: String,
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder {
    val scope = rememberCoroutineScope()
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnError by rememberUpdatedState(onError)
    val recorder = remember(accountRoot) {
        PlatformAudioNoteRecorder(
            scope = scope,
            accountRoot = accountRoot,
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

internal actual val supportsVoiceCapture: Boolean get() = true
