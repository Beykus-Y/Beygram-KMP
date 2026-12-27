package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.accounts.GuardSerialAccountWork
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderActions
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderLabels
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderState
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderBar
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderInlineDock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** State, actions and click-to-record entry point for the inline composer recorder. */
data class VoiceRecorderBinding(
    val state: UiVoiceRecorderState,
    val actions: UiVoiceRecorderActions,
    val start: () -> Unit,
)

/**
 * Remembers the microphone recorder for the composer. Clicking the mic starts and locks the
 * recording; the composer then renders [VoiceRecorderInlineDock] in place of its input row.
 */
@Composable
fun rememberVoiceRecorderBinding(
    chatId: Long,
    gateway: VoiceRecorderGateway?,
    enabled: Boolean = true,
    onSent: () -> Unit = {},
): VoiceRecorderBinding? {
    val scope = rememberCoroutineScope()
    val currentChatId by rememberUpdatedState(chatId)
    val currentGateway by rememberUpdatedState(gateway)
    val currentOnSent by rememberUpdatedState(onSent)
    val currentEnabled by rememberUpdatedState(enabled)
    var sending by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var recordingChatId by remember { mutableStateOf<Long?>(null) }
    val (hasPermission, requestPermission) = rememberMicrophonePermissionState()

    val recorder = rememberPlatformVoiceRecorder(
        onFinished = { note ->
            val targetChat = recordingChatId ?: currentChatId
            val targetGateway = currentGateway
            recordingChatId = null
            if (targetGateway != null && targetChat != 0L) {
                sending = true
                errorText = null
                scope.launch {
                    try {
                        targetGateway.sendVoiceNote(targetChat, note)
                            .onSuccess { currentOnSent() }
                            .onFailure { err -> errorText = err.message ?: "Не удалось отправить голосовое сообщение" }
                    } catch (e: CancellationException) {
                        throw e
                    } finally {
                        sending = false
                    }
                }
            }
        },
        onError = { msg ->
            recordingChatId = null
            sending = false
            errorText = msg
        },
    )

    GuardSerialAccountWork(recorder) { recorder.active || sending || recordingChatId != null }

    fun begin() {
        if (!currentEnabled || currentGateway == null || currentChatId == 0L || sending) return
        errorText = null
        if (!hasPermission) {
            requestPermission()
            return
        }
        recordingChatId = currentChatId
        recorder.press()
        if (recorder.active) recorder.lock()
    }

    if (gateway == null || chatId == 0L || !enabled) {
        // Keep the same composable structure; the composer hides the mic when disabled.
        if (!recorder.active && !sending) return null
    }

    val uiState = UiVoiceRecorderState(
        active = recorder.active,
        locked = recorder.locked,
        canceling = recorder.canceling,
        elapsedMs = recorder.elapsedMs,
        liveAmplitudes = recorder.liveAmplitudes,
        sending = sending,
        errorText = errorText,
    )

    val actions = UiVoiceRecorderActions(
        onStart = ::begin,
        onAccessibleStart = ::begin,
        onLock = recorder::lock,
        onCanceling = recorder::onDrag,
        onRelease = recorder::release,
        onFinishLocked = {
            if (recorder.active) {
                sending = true
                recorder.finishLocked()
            }
        },
        onDiscardLocked = {
            recorder.discardLocked()
            recordingChatId = null
        },
        onClearError = { errorText = null },
    )

    return VoiceRecorderBinding(uiState, actions, ::begin)
}

/**
 * Drop-in Compose bridge wiring [rememberMicrophonePermissionState], [rememberPlatformVoiceRecorder],
 * [VoiceRecorderBar], and [VoiceRecorderGateway.sendVoiceNote].
 */
@Composable
fun VoiceRecorderWorkspaceBar(
    chatId: Long,
    gateway: VoiceRecorderGateway,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    labels: UiVoiceRecorderLabels = UiVoiceRecorderLabels.Russian,
    onSent: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var sending by remember(chatId) { mutableStateOf(false) }
    var errorText by remember(chatId) { mutableStateOf<String?>(null) }
    val (hasPermission, requestPermission) = rememberMicrophonePermissionState()

    val recorder = rememberPlatformVoiceRecorder(
        onFinished = { note ->
            sending = true
            errorText = null
            scope.launch {
                try {
                    gateway.sendVoiceNote(chatId, note)
                        .onSuccess { onSent() }
                        .onFailure { err -> errorText = err.message ?: "Не удалось отправить голосовое сообщение" }
                } catch (e: CancellationException) {
                    throw e
                } finally {
                    sending = false
                }
            }
        },
        onError = { msg -> errorText = msg },
    )

    fun startWithPermission() {
        if (!hasPermission) {
            requestPermission()
            return
        }
        errorText = null
        recorder.press()
    }

    val uiState = UiVoiceRecorderState(
        active = recorder.active,
        locked = recorder.locked,
        canceling = recorder.canceling,
        elapsedMs = recorder.elapsedMs,
        liveAmplitudes = recorder.liveAmplitudes,
        sending = sending,
        errorText = errorText,
    )

    val actions = UiVoiceRecorderActions(
        onStart = ::startWithPermission,
        onAccessibleStart = {
            if (!hasPermission) requestPermission()
            else {
                errorText = null
                recorder.press()
                recorder.lock()
            }
        },
        onLock = recorder::lock,
        onCanceling = recorder::onDrag,
        onRelease = recorder::release,
        onFinishLocked = recorder::finishLocked,
        onDiscardLocked = recorder::discardLocked,
        onClearError = { errorText = null },
    )

    VoiceRecorderBar(
        state = uiState,
        actions = actions,
        modifier = modifier,
        enabled = enabled && chatId != 0L,
        labels = labels,
    )
}
