package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

data class UiVoiceState(val loading: Boolean = false, val playing: Boolean = false,
    val positionMs: Long = 0, val durationMs: Long = 0, val error: Boolean = false)
class UiVoiceControls(val active: UiMediaRef?, val state: UiVoiceState, val toggle: (UiMediaRef) -> Unit)
val LocalChatVoiceControls = staticCompositionLocalOf<UiVoiceControls?> { null }

@Composable
internal fun VoiceNoteActions(ref: UiMediaRef?, duration: Int?): Boolean {
    val controls = LocalChatVoiceControls.current ?: return false
    if (ref?.allowed != true || ref.message == null) return false
    if (duration != null && duration > 120) {
        Text("This build plays voice notes up to 2 minutes.", style = MaterialTheme.typography.bodySmall)
        return true
    }
    val state = controls.state.takeIf { ref == controls.active } ?: UiVoiceState()
    Column {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { controls.toggle(ref) }) {
                Text(when {
                    state.loading -> "Cancel voice loading"
                    state.playing -> "Pause voice note"
                    state.error -> "Retry voice note"
                    state.positionMs > 0L && state.positionMs < state.durationMs -> "Resume voice note"
                    else -> "Play voice note"
                })
            }
            if (state.durationMs > 0) Text(
                voiceClock(state.positionMs) + " / " + voiceClock(state.durationMs),
                Modifier.testTag("chatVoiceClock"), style = MaterialTheme.typography.bodySmall)
        }
        if (state.error) Text("Could not play this voice note.", style = MaterialTheme.typography.bodySmall)
    }
    return true
}
private fun voiceClock(time: Long): String {
    val seconds = time.coerceAtLeast(0) / 1000
    return (seconds / 60).toString() + ":" + (seconds % 60).toString().padStart(2, '0')
}
