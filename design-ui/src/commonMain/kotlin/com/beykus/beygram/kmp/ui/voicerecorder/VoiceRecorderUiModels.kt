package com.beykus.beygram.kmp.ui.voicerecorder

import androidx.compose.runtime.Immutable

@Immutable
data class UiVoiceRecorderState(
    val active: Boolean = false,
    val locked: Boolean = false,
    val canceling: Boolean = false,
    val elapsedMs: Long = 0L,
    val liveAmplitudes: List<Float> = emptyList(),
    val sending: Boolean = false,
    val errorText: String? = null,
)

data class UiVoiceRecorderActions(
    val onStart: () -> Unit,
    val onLock: () -> Unit,
    val onCanceling: (Boolean) -> Unit,
    val onRelease: (cancel: Boolean) -> Unit,
    val onFinishLocked: () -> Unit,
    val onDiscardLocked: () -> Unit,
    val onAccessibleStart: () -> Unit = onLock,
    val onClearError: () -> Unit = {},
)

@Immutable
data class UiVoiceRecorderLabels(
    val startVoiceLabel: String,
    val recordingStatus: String,
    val releaseToCancel: String,
    val lockedStatus: String,
    val swipeUpToLock: String,
    val swipeLeftToCancel: String,
    val send: String,
    val cancel: String,
    val lock: String,
    val micGlyph: String,
) {
    companion object {
        val English = UiVoiceRecorderLabels(
            startVoiceLabel = "Hold to record voice message",
            recordingStatus = "Recording…",
            releaseToCancel = "Release to cancel",
            lockedStatus = "Recording locked",
            swipeUpToLock = "↑ Lock",
            swipeLeftToCancel = "← Cancel",
            send = "Send",
            cancel = "Cancel",
            lock = "Lock",
            micGlyph = "🎙",
        )
        val Russian = UiVoiceRecorderLabels(
            startVoiceLabel = "Удерживайте для записи голосового",
            recordingStatus = "Запись…",
            releaseToCancel = "Отпустите для отмены",
            lockedStatus = "Запись закреплена",
            swipeUpToLock = "↑ Замок",
            swipeLeftToCancel = "← Отмена",
            send = "Отправить",
            cancel = "Отмена",
            lock = "Закрепить",
            micGlyph = "🎙",
        )
    }
}
