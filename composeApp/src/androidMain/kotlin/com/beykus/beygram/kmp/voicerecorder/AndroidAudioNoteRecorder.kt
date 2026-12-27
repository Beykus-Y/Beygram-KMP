package com.beykus.beygram.kmp.voicerecorder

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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.beykus.beygram.kmp.LocalAndroidAccountSlot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

private sealed interface RecorderStartResult {
    class Started(val recorder: MediaRecorder) : RecorderStartResult
    data object LowStorage : RecorderStartResult
    data object Failed : RecorderStartResult
}

private sealed interface RecorderStopResult {
    data class Saved(val amplitudes: List<Int>, val durationSeconds: Int) : RecorderStopResult
    data class Failed(val message: String) : RecorderStopResult
}

/**
 * Android voice recorder: OGG/Opus on API 29+ and MPEG_4/AAC fallback on API 24-28,
 * storage guard, minimum duration check, MediaMetadataRetriever verification and TDLib waveform packing.
 * All recorder and filesystem I/O runs off the main thread.
 */
actual class PlatformAudioNoteRecorder internal constructor(
    context: Context,
    @Suppress("unused") scope: CoroutineScope,
    private val onFinished: (RecordedVoiceNote) -> Unit,
    private val onError: (String) -> Unit,
    private val uploadRoot: File = File(context.filesDir,"uploads"),
) {
    private val context: Context = context.applicationContext
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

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
    private var startJob: Job? = null
    private var startError: String? = null
    private var starting = false
    private var disposed = false
    private var sessionGeneration = 0
    private val amplitudes = mutableListOf<Int>()
    private val amplitudesLock = Any()

    actual fun press() {
        if (_active || starting || file != null) return
        if (!hasRecordAudioPermission(context)) {
            onError("Нет разрешения на запись с микрофона")
            return
        }
        val useOpus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val fileName = if (useOpus) "voice-note.ogg" else "voice-note.m4a"
        val directory = uploadRoot.resolve(UUID.randomUUID().toString())
        val target = directory.resolve(fileName)
        val generation = ++sessionGeneration
        _active = true
        _locked = false
        _canceling = false
        _elapsedMs = 0L
        _liveAmplitudes = emptyList()
        startedAt = SystemClock.elapsedRealtime()
        file = target
        starting = true
        startError = null
        synchronized(amplitudesLock) { amplitudes.clear() }
        Log.i(TAG, "voice_start_requested codec=${if (useOpus) "opus" else "aac"}")

        timer = workerScope.launch {
            while (_active && sessionGeneration == generation) {
                _elapsedMs = SystemClock.elapsedRealtime() - startedAt
                val amp = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)
                synchronized(amplitudesLock) { amplitudes.add(amp) }
                _liveAmplitudes = (_liveAmplitudes + (amp / 32767f).coerceIn(0.05f, 1f)).takeLast(24)
                delay(100)
            }
        }
        startJob = workerScope.launch {
            val result = withContext(Dispatchers.IO) {
                startRecorder(target = target, directory = directory, useOpus = useOpus)
            }
            when (result) {
                is RecorderStartResult.Started -> {
                    recorder = result.recorder
                    starting = false
                }
                RecorderStartResult.LowStorage -> failStart(generation, target, "Недостаточно свободного места для записи голосового сообщения")
                RecorderStartResult.Failed -> failStart(generation, target, "Не удалось начать запись голосового сообщения")
            }
        }
    }

    private fun startRecorder(target: File, directory: File, useOpus: Boolean): RecorderStartResult {
        if (StatFs(context.filesDir.absolutePath).availableBytes < 32L * 1024L * 1024L) {
            return RecorderStartResult.LowStorage
        }
        if (!directory.mkdirs() && !directory.isDirectory) {
            return RecorderStartResult.Failed
        }
        @Suppress("DEPRECATION")
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        return try {
            created.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                if (useOpus) {
                    setOutputFormat(MediaRecorder.OutputFormat.OGG)
                    setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                    setAudioChannels(1)
                    setAudioSamplingRate(48_000)
                    setAudioEncodingBitRate(96_000)
                } else {
                    setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                    setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                    setAudioChannels(1)
                    setAudioSamplingRate(44_100)
                    setAudioEncodingBitRate(96_000)
                }
                setOutputFile(target.absolutePath)
                prepare()
                start()
            }
            RecorderStartResult.Started(created)
        } catch (failure: Exception) {
            Log.e(TAG, "voice_recording_start_failed", failure)
            runCatching { created.release() }
            runCatching { directory.deleteRecursively() }
            RecorderStartResult.Failed
        }
    }

    private suspend fun failStart(generation: Int, target: File, message: String) {
        withContext(Dispatchers.Main.immediate) {
            startError = message
            starting = false
            if (sessionGeneration != generation || !_active) return@withContext
            _active = false
            _locked = false
            timer?.cancel()
            timer = null
            file = null
            withContext(Dispatchers.IO) { runCatching { target.parentFile?.deleteRecursively() } }
            onError(message)
            if (disposed) workerScope.cancel()
        }
    }

    actual fun onDrag(cancelNow: Boolean) {
        _canceling = cancelNow
    }

    actual fun lock() {
        if (_active || starting) {
            _locked = true
            _canceling = false
            Log.i(TAG, "voice_recording_locked")
        }
    }

    actual fun release(cancel: Boolean) {
        if (!_active || _locked) return
        Log.i(TAG, "voice_recording_released cancel=$cancel elapsedMs=$elapsedMs")
        if (cancel) discard() else finish()
    }

    actual fun finishLocked() {
        if (_active && _locked) finish()
    }

    actual fun discardLocked() {
        if (_active && _locked) discard()
    }

    actual fun dispose() {
        disposed = true
        if (_active) {
            discard()
        } else if (!starting && file == null) {
            workerScope.cancel()
        }
    }

    private fun finish() {
        val target = file ?: return
        _active = false
        _locked = false
        _canceling = false
        timer?.cancel()
        timer = null
        val durationMs = SystemClock.elapsedRealtime() - startedAt
        val pendingStart = startJob
        startJob = null
        val mimeType = if (target.name.endsWith(".m4a")) "audio/mp4" else "audio/ogg"
        Log.i(TAG, "voice_recording_stopping durationMs=$durationMs")
        workerScope.launch {
            pendingStart?.join()
            val result = withContext(Dispatchers.IO) {
                stopAndFinalize(target, durationMs, mimeType)
            }
            file = null
            starting = false
            when (result) {
                is RecorderStopResult.Saved -> {
                    if (disposed) {
                        target.parentFile?.deleteRecursively()
                    } else {
                        onFinished(
                            RecordedVoiceNote(
                                path = target.absolutePath,
                                fileName = target.name,
                                mimeType = mimeType,
                                durationSeconds = result.durationSeconds,
                                waveform = packTdLibWaveform(result.amplitudes),
                            )
                        )
                        Log.i(TAG, "voice_recording_saved durationSeconds=${result.durationSeconds} bytes=${target.length()}")
                    }
                }
                is RecorderStopResult.Failed -> if (!disposed) onError(result.message)
            }
            if (disposed) workerScope.cancel()
        }
    }

    private fun stopAndFinalize(target: File, durationMs: Long, mimeType: String): RecorderStopResult {
        val current = recorder
        recorder = null
        if (durationMs < 1_000L) {
            runCatching { current?.release() }
            runCatching { target.parentFile?.deleteRecursively() }
            Log.i(TAG, "voice_recording_too_short durationMs=$durationMs")
            return RecorderStopResult.Failed(startError ?: "Удерживайте дольше, чтобы записать голосовое сообщение")
        }
        if (current == null) {
            runCatching { target.parentFile?.deleteRecursively() }
            return RecorderStopResult.Failed(startError ?: "Не удалось сохранить голосовое сообщение")
        }
        try {
            current.stop()
        } catch (failure: Exception) {
            Log.w(TAG, "voice_recording_stop_failed durationMs=$durationMs", failure)
            runCatching { current.release() }
            runCatching { target.parentFile?.deleteRecursively() }
            return RecorderStopResult.Failed("Не удалось сохранить голосовое сообщение")
        }
        runCatching { current.release() }
        if (!target.isFile || target.length() == 0L) {
            runCatching { target.parentFile?.deleteRecursively() }
            return RecorderStopResult.Failed("Удерживайте дольше, чтобы записать голосовое сообщение")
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
        val snapshot = synchronized(amplitudesLock) { amplitudes.toList() }
        Log.i(TAG, "voice_recording_encoded mime=$mimeType durationSeconds=$actualDuration")
        return RecorderStopResult.Saved(snapshot, actualDuration.coerceAtLeast(1))
    }

    private fun discard() {
        Log.i(TAG, "voice_recording_discarded")
        _active = false
        _locked = false
        _canceling = false
        timer?.cancel()
        timer = null
        val target = file
        val pendingStart = startJob
        startJob = null
        workerScope.launch {
            pendingStart?.join()
            withContext(Dispatchers.IO) {
                val current = recorder
                recorder = null
                if (current != null) {
                    if (SystemClock.elapsedRealtime() - startedAt >= 1_000L) {
                        runCatching { current.stop() }
                    }
                    runCatching { current.release() }
                }
                runCatching { target?.parentFile?.deleteRecursively() }
            }
            file = null
            starting = false
            if (disposed) workerScope.cancel()
        }
    }

    private companion object {
        const val TAG = "BeyGramRecorder"
    }
}

internal fun hasRecordAudioPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@Composable
actual fun rememberPlatformVoiceRecorder(
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    val scope = rememberCoroutineScope()
    val slot = LocalAndroidAccountSlot.current
    val uploadRoot = if (slot.id == "legacy" || slot.home == null) File(appContext.filesDir,"uploads") else File(slot.home,"uploads")
    val currentOnFinished by rememberUpdatedState(onFinished)
    val currentOnError by rememberUpdatedState(onError)
    val recorder = remember(appContext,uploadRoot) {
        PlatformAudioNoteRecorder(
            context = appContext,
            scope = scope,
            onFinished = { currentOnFinished(it) },
            onError = { currentOnError(it) },
            uploadRoot = uploadRoot,
        )
    }
    DisposableEffect(recorder) {
        onDispose { recorder.dispose() }
    }
    return recorder
}

@Composable
actual fun rememberMicrophonePermissionState(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val appContext = remember(context) { context.applicationContext }
    var granted by remember(appContext) { mutableStateOf(hasRecordAudioPermission(appContext)) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appContext) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = hasRecordAudioPermission(appContext)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val launcher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
        onResult = { ok -> granted = ok || hasRecordAudioPermission(appContext) },
    )
    return granted to { launcher.launch(Manifest.permission.RECORD_AUDIO) }
}
