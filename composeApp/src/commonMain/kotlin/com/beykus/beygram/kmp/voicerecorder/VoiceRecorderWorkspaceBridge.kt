package com.beykus.beygram.kmp.voicerecorder

import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderActions
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderLabels
import com.beykus.beygram.kmp.ui.voicerecorder.UiVoiceRecorderState
import com.beykus.beygram.kmp.ui.voicerecorder.VoiceRecorderBar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    labels: UiVoiceRecorderLabels = UiVoiceRecorderLabels.English,
    onSent: () -> Unit = {},
) {
    val root = voiceRouteRoot(gateway.voiceAccountRoot ?: return, chatId)
    if (!enabled || chatId == 0L) return
    key(gateway, root, chatId) {
        RecorderForRoute(chatId, gateway, root, modifier, labels, onSent)
    }
}

@Composable
private fun RecorderForRoute(
    chatId: Long,
    gateway: VoiceRecorderGateway,
    root: String,
    modifier: Modifier,
    labels: UiVoiceRecorderLabels,
    onSent: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var live by remember { mutableStateOf(true) }
    var draft by remember { mutableStateOf<RecordedVoiceNote?>(null) }
    var sending by remember(chatId) { mutableStateOf(false) }
    var errorText by remember(chatId) { mutableStateOf<String?>(null) }
    val (hasPermission, requestPermission) = rememberMicrophonePermissionState()

    val recorder = rememberPlatformVoiceRecorder(
        accountRoot = root,
        onFinished = { note ->
            if (live && ownedOpusDraft(root, note.path)) draft = note
            else discardOwnedDraft(root, note.path)
        },
        onError = { msg -> errorText = msg },
    )

    fun discard() {
        recorder.dispose()
        draft?.let { discardOwnedDraft(root, it.path) }
        draft = null
    }
    DisposableEffect(Unit) {
        onDispose { live = false; discard() }
    }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) { if (!focused) discard() }
    val selected = draft
    if (selected != null) {
        Row(modifier) {
            Text("${selected.durationSeconds} s")
            Button(enabled = !sending, onClick = { discard() }) { Text(labels.cancel) }
            Button(enabled = focused && !sending, onClick = {
                if (sending || !live || draft !== selected) return@Button
                sending = true
                // Transfer ownership only on the explicit Send gesture. TDLib can still
                // need this file after SendMessage returns its temporary message.
                draft = null
                scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                    try {
                        gateway.sendVoiceNote(chatId, selected).fold(
                            onSuccess = { onSent() },
                            onFailure = {
                                if (it is VoiceSubmissionUnknown) {
                                    if (live) errorText = "Submission status unknown. Check the chat before trying again."
                                } else if (live) { draft = selected; errorText = "Could not send voice note" }
                                else discardOwnedDraft(root, selected.path)
                            },
                        )
                    } finally { sending = false }
                }
            }) { Text(labels.send) }
        }
        errorText?.let { Text(it) }
        return
    }
    fun startWithPermission() {
        if (!focused || sending) return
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
            if (!focused || sending) Unit else if (!hasPermission) requestPermission()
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
        enabled = focused && !sending,
        labels = labels,
    )
}
