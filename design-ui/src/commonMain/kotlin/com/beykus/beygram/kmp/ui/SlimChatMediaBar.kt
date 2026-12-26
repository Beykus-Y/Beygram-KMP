package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ChatMediaBarKind { Voice, VideoNote }

@Immutable
data class UiChatMediaBarState(
    val messageId: Long,
    val senderName: String,
    val kind: ChatMediaBarKind = ChatMediaBarKind.Voice,
    val playing: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val speed: Float = 1f,
)

/**
 * Contour A — Slim 36dp top bar directly under the chat header, dedicated strictly to in-chat
 * voice notes and video notes (never background music). Respects Classic / M3 / Liquid Glass.
 */
@Composable
fun SlimChatMediaBar(
    state: UiChatMediaBarState,
    onTogglePlay: () -> Unit,
    onCycleSpeed: () -> Unit,
    onJumpToMessage: (Long) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    showSpeed: Boolean = true,
) {
    val p = workspacePalette.current
    val geometry = workspaceGeometry()
    val progress = if (state.durationMs > 0L) (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f) else 0f
    val kindLabel = when (state.kind) {
        ChatMediaBarKind.Voice -> "Голосовое сообщение"
        ChatMediaBarKind.VideoNote -> "Видеосообщение"
    }
    val speedLabel = when {
        state.speed >= 1.9f -> "2x"
        state.speed >= 1.4f -> "1.5x"
        else -> "1x"
    }
    val bg = when {
        geometry.glass -> p.playerBar.copy(alpha = 0.72f)
        else -> p.playerBar
    }

    Column(
        modifier
            .fillMaxWidth()
            .background(bg)
            .then(
                if (geometry.glass) Modifier.border(0.75.dp, p.rim)
                else Modifier,
            )
            .testTag("slimChatMediaBar"),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(34.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            DesktopIconButton(
                glyph = if (state.playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                contentDescription = if (state.playing) "Пауза" else "Воспроизвести",
                onClick = onTogglePlay,
                size = 28.dp,
                glyphSize = 14.dp,
                tooltip = if (state.playing) "Пауза" else "Воспроизвести",
                modifier = Modifier.testTag("chatMediaBarPlayPause"),
            )
            Row(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { onJumpToMessage(state.messageId) }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
                    .testTag("chatMediaBarTitle"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = state.senderName.ifBlank { "Чат" },
                    color = p.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    text = kindLabel,
                    color = p.muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (state.durationMs > 0L) {
                Text(
                    text = "${mediaBarClock(state.positionMs)} / ${mediaBarClock(state.durationMs)}",
                    color = p.muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    modifier = Modifier.testTag("chatMediaBarClock"),
                )
            }
            if (showSpeed) {
                Box(
                    Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(p.selection)
                        .clickable(role = Role.Button, onClick = onCycleSpeed)
                        .padding(horizontal = 7.dp, vertical = 3.dp)
                        .testTag("chatMediaBarSpeed"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = speedLabel,
                        color = p.accentInk,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            DesktopIconButton(
                glyph = DesktopGlyph.Close,
                contentDescription = "Закрыть",
                onClick = onClose,
                size = 26.dp,
                glyphSize = 13.dp,
                tooltip = "Закрыть",
                modifier = Modifier.testTag("chatMediaBarClose"),
            )
        }
        Box(Modifier.fillMaxWidth().height(2.dp).background(p.line.copy(alpha = 0.55f))) {
            if (progress > 0f) {
                Box(Modifier.fillMaxWidth(progress).height(2.dp).background(p.accent))
            }
        }
    }
}

private fun mediaBarClock(ms: Long): String {
    val sec = ms.coerceAtLeast(0L) / 1000L
    return "${sec / 60L}:${(sec % 60L).toString().padStart(2, '0')}"
}
