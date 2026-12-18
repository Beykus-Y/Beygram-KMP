package com.beykus.beygram.kmp.ui.voicerecorder

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.workspaceBar
import com.beykus.beygram.kmp.ui.workspacePalette
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private val COMPOSER_CONTROL_SIZE = 48.dp

/**
 * Isolated voice recording dock + hold/lock/swipe-to-cancel control button ready for any chat composer.
 */
@Composable
fun VoiceRecorderBar(
    state: UiVoiceRecorderState,
    actions: UiVoiceRecorderActions,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    labels: UiVoiceRecorderLabels = UiVoiceRecorderLabels.English,
) {
    val p = workspacePalette.current
    Column(modifier = modifier.fillMaxWidth()) {
        state.errorText?.takeIf { it.isNotBlank() }?.let { err ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(p.soft)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = actions.onClearError) {
                    Text(labels.cancel, color = p.accentInk)
                }
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .workspaceBar()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.active) {
                VoiceRecordingDock(
                    state = state,
                    labels = labels,
                    onDiscard = actions.onDiscardLocked,
                    onSend = actions.onFinishLocked,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            if (!state.locked) {
                VoiceRecordingControlButton(
                    active = state.active,
                    canceling = state.canceling,
                    enabled = enabled && !state.sending,
                    labels = labels,
                    onStart = actions.onStart,
                    onAccessibleStart = actions.onAccessibleStart,
                    onCanceling = actions.onCanceling,
                    onLock = actions.onLock,
                    onRelease = actions.onRelease,
                )
            }
        }
    }
}

@Composable
fun VoiceRecordingDock(
    state: UiVoiceRecorderState,
    labels: UiVoiceRecorderLabels = UiVoiceRecorderLabels.English,
    onDiscard: () -> Unit,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val shape = RoundedCornerShape(22.dp)
    val dangerColor = MaterialTheme.colorScheme.error
    Row(
        modifier = modifier
            .height(COMPOSER_CONTROL_SIZE)
            .clip(shape)
            .background(p.soft)
            .padding(start = 10.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (state.locked) {
            TextButton(onClick = onDiscard) {
                Text(labels.cancel, color = dangerColor, style = MaterialTheme.typography.labelMedium)
            }
        }
        Box(Modifier.size(9.dp).clip(CircleShape).background(dangerColor))
        Text(
            text = formatVoiceDuration((state.elapsedMs / 1000L).toInt()),
            color = p.text,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        LiveWaveformStrip(
            amplitudes = state.liveAmplitudes,
            barColor = if (state.canceling) dangerColor else p.accent,
            modifier = Modifier.weight(1f).height(24.dp),
        )
        if (state.locked) {
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(p.accent)
                    .clickable(role = Role.Button, onClick = onSend)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(labels.send, color = p.onAccent, style = MaterialTheme.typography.labelMedium)
            }
        } else {
            Text(
                text = when {
                    state.canceling -> labels.releaseToCancel
                    else -> "${labels.swipeLeftToCancel}  ${labels.swipeUpToLock}"
                },
                color = if (state.canceling) dangerColor else p.muted,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun LiveWaveformStrip(
    amplitudes: List<Float>,
    barColor: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val count = 24
        val slice = amplitudes.takeLast(count)
        val barWidth = (size.width / (count * 1.6f)).coerceAtLeast(2f)
        val gap = if (count > 1) (size.width - count * barWidth) / (count - 1) else 0f
        val midY = size.height / 2f
        val pad = count - slice.size
        for (i in 0 until count) {
            val level = if (i < pad) 0.1f else slice[i - pad].coerceIn(0.08f, 1f)
            val h = (size.height * level).coerceAtLeast(3f)
            val x = i * (barWidth + gap)
            drawRoundRect(
                color = barColor,
                topLeft = Offset(x, midY - h / 2f),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f),
            )
        }
    }
}

/**
 * Hold-to-record microphone control ported from BeyGram's `RecordingControlButton`:
 * - Long-press/hold starts recording
 * - Drag left (> 92 dp) switches to cancel state
 * - Drag up (> 72 dp) locks recording on release
 * - Accessible click/custom actions support hands-free lock/cancel/send
 */
@Composable
fun VoiceRecordingControlButton(
    active: Boolean,
    canceling: Boolean,
    enabled: Boolean,
    labels: UiVoiceRecorderLabels = UiVoiceRecorderLabels.English,
    onStart: () -> Unit,
    onAccessibleStart: () -> Unit,
    onCanceling: (Boolean) -> Unit,
    onLock: () -> Unit,
    onRelease: (Boolean) -> Unit,
    onDragOffset: (Float, Float) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val dangerColor = MaterialTheme.colorScheme.error
    val dragX = remember { mutableFloatStateOf(0f) }
    val dragY = remember { mutableFloatStateOf(0f) }
    val start by rememberUpdatedState(onStart)
    val accessibleStart by rememberUpdatedState(onAccessibleStart)
    val cancelState by rememberUpdatedState(onCanceling)
    val lock by rememberUpdatedState(onLock)
    val release by rememberUpdatedState(onRelease)
    val dragOffset by rememberUpdatedState(onDragOffset)
    val cancelDistance = with(LocalDensity.current) { 92.dp.toPx() }
    val lockDistance = with(LocalDensity.current) { 72.dp.toPx() }
    val holdTimeoutMs = LocalViewConfiguration.current.longPressTimeoutMillis

    Box(
        modifier = modifier
            .size(COMPOSER_CONTROL_SIZE)
            .testTag("voice_recording_control_button")
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = if (active) labels.lock else labels.startVoiceLabel
                if (!enabled) {
                    disabled()
                } else {
                    onClick(label = if (active) labels.lock else labels.startVoiceLabel) {
                        if (active) lock() else accessibleStart()
                        true
                    }
                    if (active) {
                        customActions = listOf(
                            CustomAccessibilityAction(labels.cancel) { release(true); true },
                            CustomAccessibilityAction(labels.send) { release(false); true },
                        )
                    }
                }
            }
            .pointerInput(enabled, holdTimeoutMs) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var change = down
                    val holdDelay = minOf(holdTimeoutMs, 250L)
                    var elapsedHoldMs = 0L
                    while (change.pressed && elapsedHoldMs < holdDelay) {
                        val remaining = (holdDelay - elapsedHoldMs).coerceAtLeast(1L)
                        val event = withTimeoutOrNull(remaining) { awaitPointerEvent(PointerEventPass.Main) }
                            ?: break
                        val next = event.changes.firstOrNull { it.id == down.id } ?: break
                        elapsedHoldMs = (next.uptimeMillis - down.uptimeMillis).coerceAtLeast(0L)
                        change = next
                    }
                    if (!change.pressed) {
                        accessibleStart()
                        return@awaitEachGesture
                    }
                    start()
                    var locked = false
                    var cancel = false
                    var finished = false
                    fun updateGesture(position: Offset) {
                        val dx = position.x - down.position.x
                        val dy = position.y - down.position.y
                        dragX.floatValue = dx.coerceIn(-cancelDistance * 1.4f, cancelDistance * 0.4f)
                        dragY.floatValue = dy.coerceIn(-lockDistance * 1.8f, lockDistance * 0.5f)
                        cancel = dx < -cancelDistance
                        dragOffset(dragX.floatValue, dragY.floatValue)
                        cancelState(cancel)
                    }
                    try {
                        updateGesture(change.position)
                        var pressed = change.pressed
                        while (pressed) {
                            val event = awaitPointerEvent()
                            change = event.changes.firstOrNull { it.id == down.id } ?: break
                            updateGesture(change.position)
                            pressed = change.pressed
                        }
                        finished = true
                    } finally {
                        locked = finished && !cancel && change.position.let {
                            val dy = it.y - down.position.y
                            val dx = it.x - down.position.x
                            dy < -lockDistance && -dy >= abs(dx)
                        }
                        if (locked) lock()
                        dragX.floatValue = 0f
                        dragY.floatValue = 0f
                        dragOffset(0f, 0f)
                        cancelState(false)
                        if (!locked) release(!finished || cancel)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(COMPOSER_CONTROL_SIZE)
                .graphicsLayer {
                    translationX = dragX.floatValue
                    translationY = dragY.floatValue
                }
                .clip(CircleShape)
                .background(
                    when {
                        canceling -> dangerColor
                        active -> p.accent
                        else -> p.selection
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = labels.micGlyph,
                color = if (active || canceling) p.onAccent else p.accentInk,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

private fun formatVoiceDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
}
