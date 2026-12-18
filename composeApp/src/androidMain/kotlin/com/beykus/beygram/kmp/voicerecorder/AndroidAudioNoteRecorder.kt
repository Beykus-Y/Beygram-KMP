package com.beykus.beygram.kmp.voicerecorder

import androidx.lifecycle.findViewTreeLifecycleOwner
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.os.Build
import android.os.StatFs
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Ported 1-to-1 from BeyGram's `AudioNoteRecorder`:
 * OGG/Opus mono recording (48 kHz, 96 kbps), StatFs 32 MiB guard, 1s minimum length check,
 * MediaMetadataRetriever duration verification, and 5-bit TDLib waveform packing.
 */
actual class PlatformAudioNoteRecorder internal constructor(
    private val context: Context,
    private val accountRoot: String,
    private val scope: CoroutineScope,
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

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private var timer: Job? = null
    private val amplitudes = mutableListOf<Int>()

    actual fun press() {
        if (active || file != null) return
        if (Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onError("Microphone permission and Android 10 or later are required")
            return
        }
        if (StatFs(context.filesDir.absolutePath).availableBytes < 32L * 1024L * 1024L) {
            onError("Not enough storage space to record voice message")
            return
        }
        val directory = File(accountRoot, "voice-drafts").resolve(UUID.randomUUID().toString()).apply { mkdirs() }
        val target = directory.resolve("voice-note.ogg")
        Log.i(TAG, "voice_start_requested")
        try {
            @Suppress("DEPRECATION")
            val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
            recorder = created
            created.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.OGG)
                setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                setAudioChannels(1)
                setAudioSamplingRate(48_000)
                setAudioEncodingBitRate(96_000)
                setOutputFile(target.absolutePath)
                prepare()
                start()
            }
            file = target
            amplitudes.clear()
            _liveAmplitudes = emptyList()
            startedAt = SystemClock.elapsedRealtime()
            _elapsedMs = 0L
            _locked = false
            _canceling = false
            _active = true
            Log.i(TAG, "voice_recording_started")
            timer = scope.launch {
                while (_active) {
                    _elapsedMs = SystemClock.elapsedRealtime() - startedAt
                    if (_elapsedMs >= MAX_VOICE_SECONDS * 1000L) { finish(); break }
                    val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                    amplitudes.add(amp)
                    _liveAmplitudes = (_liveAmplitudes + (amp / 32767f).coerceIn(0.05f, 1f)).takeLast(24)
                    delay(100)
                }
            }
        } catch (failure: Exception) {
            Log.e(TAG, "voice_recording_start_failed", failure)
            runCatching { recorder?.release() }
            recorder = null
            target.delete()
            directory.delete()
            onError("Could not start voice recording")
        }
    }

    actual fun onDrag(cancelNow: Boolean) {
        _canceling = cancelNow
    }

    actual fun lock() {
        if (active) {
            _locked = true
            _canceling = false
            Log.i(TAG, "voice_recording_locked")
        }
    }

    actual fun release(cancel: Boolean) {
        if (!active || locked) return
        Log.i(TAG, "voice_recording_released cancel=$cancel elapsedMs=$elapsedMs")
        if (cancel) discard() else finish()
    }

    actual fun finishLocked() {
        if (active && locked) finish()
    }

    actual fun discardLocked() {
        if (active && locked) discard()
    }

    actual fun dispose() {
        if (active) discard()
    }

    private fun finish() {
        val target = file ?: return
        _active = false
        _locked = false
        _canceling = false
        timer?.cancel()
        timer = null
        val durationMs = SystemClock.elapsedRealtime() - startedAt
        Log.i(TAG, "voice_recording_stopping durationMs=$durationMs")
        val current = recorder
        recorder = null
        if (durationMs < 1_000L) {
            runCatching { current?.release() }
            target.parentFile?.deleteRecursively()
            file = null
            Log.i(TAG, "voice_recording_too_short durationMs=$durationMs")
            onError("Hold longer to record a voice message")
            return
        }
        try {
            current?.stop()
        } catch (failure: Exception) {
            Log.w(TAG, "voice_recording_stop_failed durationMs=$durationMs", failure)
            current?.release()
            target.parentFile?.deleteRecursively()
            file = null
            onError("Could not save voice recording")
            return
        }
        current?.release()
        file = null
        if (durationMs < 1_000L || !target.isFile || target.length() == 0L) {
            target.parentFile?.deleteRecursively()
            onError("Hold longer to record a voice message")
            return
        }
        val actualDuration = runCatching {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(target.absolutePath)
                    extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                } finally {
                    release()
                }
            }
        }.getOrNull()?.let { ((it + 999L) / 1000L).toInt() } ?: ((durationMs + 999L) / 1000L).toInt()

        onFinished(
            RecordedVoiceNote(
                path = target.absolutePath,
                fileName = "voice-note.ogg",
                mimeType = "audio/ogg",
                durationSeconds = actualDuration.coerceAtLeast(1),
                waveform = packTdLibWaveform(amplitudes),
            )
        )
        Log.i(TAG, "voice_recording_saved durationSeconds=$actualDuration bytes=${target.length()}")
    }

    private fun discard() {
        Log.i(TAG, "voice_recording_discarded")
        _active = false
        _locked = false
        _canceling = false
        timer?.cancel()
        timer = null
        val current = recorder
        recorder = null
        if (SystemClock.elapsedRealtime() - startedAt >= 1_000L) {
            runCatching { current?.stop() }
        }
        current?.release()
        file?.parentFile?.deleteRecursively()
        file = null
    }

    private companion object {
        const val TAG = "BeyGramRecorder"
    }
}

@Composable
actual fun rememberPlatformVoiceRecorder(
    accountRoot: String,
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnError by rememberUpdatedState(onError)
    val recorder = remember(context, accountRoot) {
        PlatformAudioNoteRecorder(
            context = context,
            accountRoot = accountRoot,
            scope = scope,
            onFinished = { currentOnFinished(it) },
            onError = { currentOnError(it) },
        )
    }
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(recorder, view) {
        val owner = view.findViewTreeLifecycleOwner()
        val lifecycle = owner?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP ||
                event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) recorder.dispose()
        }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); recorder.dispose() }
    }
    return recorder
}

@Composable
actual fun rememberMicrophonePermissionState(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    var granted by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { ok -> granted = ok },
    )
    return granted to { launcher.launch(Manifest.permission.RECORD_AUDIO) }
}

internal actual val supportsVoiceCapture: Boolean get() = Build.VERSION.SDK_INT >= 29
