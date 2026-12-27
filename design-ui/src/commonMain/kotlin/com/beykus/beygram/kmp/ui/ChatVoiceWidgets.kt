package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

data class UiVoiceState(val loading: Boolean = false, val playing: Boolean = false,
    val positionMs: Long = 0, val durationMs: Long = 0, val error: Boolean = false)
class UiVoiceControls(val active: UiMediaRef?, val state: UiVoiceState, val toggle: (UiMediaRef) -> Unit)
val LocalChatVoiceControls = compositionLocalOf<UiVoiceControls?> { null }

/**
 * Compact Telegram-style voice message bubble: round Play/Pause button, waveform with played
 * progress and a duration/position clock.
 */
@Composable
internal fun VoiceNoteActions(ref: UiMediaRef?, duration: Int?): Boolean {
    val controls = LocalChatVoiceControls.current ?: return false
    if (ref?.allowed != true || ref.message == null) return false
    if (duration != null && duration > 120) {
        Text("Эта сборка воспроизводит голосовые сообщения до 2 минут.",
            color = workspacePalette.current.outgoingMuted, style = MaterialTheme.typography.bodySmall)
        return true
    }
    val p = workspacePalette.current
    val state = controls.state.takeIf { ref == controls.active } ?: UiVoiceState()
    val actionLabel = when {
        state.loading -> "Отменить загрузку голосового"
        state.playing -> "Пауза голосового сообщения"
        state.error -> "Повторить голосовое сообщение"
        state.positionMs > 0L && state.positionMs < state.durationMs -> "Продолжить голосовое сообщение"
        else -> "Воспроизвести голосовое сообщение"
    }
    val totalMs = when {
        state.durationMs > 0L -> state.durationMs
        duration != null && duration > 0 -> duration * 1000L
        else -> 0L
    }
    val progress = if (totalMs > 0L) (state.positionMs.toFloat() / totalMs).coerceIn(0f, 1f) else 0f
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Row(
            modifier = Modifier.widthIn(min = 190.dp, max = 300.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClickLabel = actionLabel) { controls.toggle(ref) }
                    .semantics { contentDescription = actionLabel }
                    .testTag("voiceNotePlayPause"),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(p.accent),contentAlignment = Alignment.Center) {
                    if (state.loading) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = p.onAccent, strokeWidth = 2.dp)
                    } else {
                        DesktopGlyphIcon(
                            glyph = if (state.playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                            tint = p.onAccent,
                            modifier = Modifier.size(18.dp),
                            strokeScale = 1.1f,
                        )
                    }
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                AudioWaveformStrip(
                    progress = progress,
                    activeColor = p.accent,
                    restColor = p.outgoingMuted.copy(alpha = 0.60f),
                    seed = ref.file,
                    modifier = Modifier.fillMaxWidth().height(22.dp),
                )
                if (state.durationMs > 0L) {
                    Text(
                        text = voiceClock(state.positionMs) + " / " + voiceClock(state.durationMs),
                        modifier = Modifier.testTag("chatVoiceClock"),
                        color = p.outgoingMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                } else if (duration != null && duration > 0) {
                    Text(
                        text = voiceClock(duration.toLong() * 1000L),
                        modifier = Modifier.testTag("chatVoiceDuration"),
                        color = p.outgoingMuted,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (state.error) {
            Text(
                "Не удалось воспроизвести это голосовое сообщение.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    return true
}

private fun voiceClock(time: Long): String {
    val seconds = time.coerceAtLeast(0) / 1000
    return (seconds / 60).toString() + ":" + (seconds % 60).toString().padStart(2, '0')
}
