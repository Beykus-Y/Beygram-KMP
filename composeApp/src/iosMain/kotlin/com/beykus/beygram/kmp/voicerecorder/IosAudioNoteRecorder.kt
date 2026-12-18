package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

actual class PlatformAudioNoteRecorder {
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

    actual fun press() {}
    actual fun onDrag(cancelNow: Boolean) {}
    actual fun lock() {}
    actual fun release(cancel: Boolean) {}
    actual fun finishLocked() {}
    actual fun discardLocked() {}
    actual fun dispose() {}
}

@Composable
actual fun rememberPlatformVoiceRecorder(
    accountRoot: String,
    onFinished: (RecordedVoiceNote) -> Unit,
    onError: (String) -> Unit,
): PlatformAudioNoteRecorder = remember { PlatformAudioNoteRecorder() }

@Composable
actual fun rememberMicrophonePermissionState(): Pair<Boolean, () -> Unit> = false to {}

internal actual fun ownedOpusDraft(root: String, path: String) = false
internal actual fun discardOwnedDraft(root: String, path: String) = Unit

internal actual val supportsVoiceCapture: Boolean get() = false
