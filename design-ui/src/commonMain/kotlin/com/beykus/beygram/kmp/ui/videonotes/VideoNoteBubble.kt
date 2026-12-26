package com.beykus.beygram.kmp.ui.videonotes

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ui.LocalChatMediaLoader
import com.beykus.beygram.kmp.ui.UiMediaState
import com.beykus.beygram.kmp.ui.stickers.LocalRawMediaLoader
import com.beykus.beygram.kmp.ui.stickers.LocalChatPlaybackActiveUi
import com.beykus.beygram.kmp.ui.stickers.RawMediaState
import com.beykus.beygram.kmp.ui.workspacePalette

private val VideoNoteBackdropBrush = Brush.linearGradient(
    colors = listOf(Color(0xFF2B2640), Color(0xFF17151D)),
)

/**
 * Isolated Composable for Video Notes (кружочки) inside the chat feed:
 * - Circular viewport mask (`CircleShape`)
 * - TDLib minithumbnail + thumbnail preview loading
 * - Click-to-download & click-to-play/pause with circular progress ring
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun VideoNoteMessageBubble(
    videoNote: UiVideoNoteData,
    modifier: Modifier = Modifier,
    circleSize: Dp = 200.dp,
    timeLabel: String = "",
    outgoing: Boolean = false,
    labels: UiVideoNoteLabels = UiVideoNoteLabels.Russian,
    onPlayed: () -> Unit = {},
    onLongPress: (() -> Unit)? = null,
) {
    val p = workspacePalette.current
    val chatMediaLoader = LocalChatMediaLoader.current
    val rawMediaLoader = LocalRawMediaLoader.current
    val limitSeconds = videoNotePlaybackLimitSeconds()
    val durationLimited = limitSeconds != null && videoNote.durationSeconds > limitSeconds
    val playbackSupported = videoNotePlaybackSupported() && !durationLimited
    val unavailableLabel = if (durationLimited && limitSeconds != null)
        "${labels.durationLimit}: ${formatDuration(limitSeconds)}" else labels.unavailable
    val coordinator = LocalVideoNotePlaybackCoordinator.current
    val chatPlaybackActive = LocalChatPlaybackActiveUi.current
    val owner = remember(videoNote.file) { Any() }
    val currentOnPlayed by rememberUpdatedState(onPlayed)
    var unavailableNoticed by remember(videoNote.file) { mutableStateOf(false) }

    // Decode instant minithumbnail bytes (unless secret)
    val miniPreview by produceState<ImageBitmap?>(null, videoNote.minithumbnailBytes, videoNote.isSecret) {
        val raw = videoNote.minithumbnailBytes
        value = if (!videoNote.isSecret && raw != null) decodeVideoNoteMinithumbnail(raw) else null
    }

    // Auto-download thumbnail via TDLib media loader (unless secret)
    val thumbState by key(videoNote.thumbnail, videoNote.isSecret, chatMediaLoader) {
        produceState<UiMediaState?>(null) {
            val ref = videoNote.thumbnail
            if (!videoNote.isSecret && ref != null && ref.allowed && chatMediaLoader != null) {
                chatMediaLoader.load(ref).collect { value = it }
            }
        }
    }
    val thumbBitmap = (thumbState as? UiMediaState.Cached)?.image

    var downloadAttempt by remember(videoNote.file) { mutableIntStateOf(0) }
    var pendingPlayAfterDownload by remember(videoNote.file) { mutableStateOf(false) }
    var activeSession by remember(videoNote.file) { mutableStateOf(false) }
    var playing by remember(videoNote.file) { mutableStateOf(false) }
    var progressFraction by remember(videoNote.file) { mutableFloatStateOf(0f) }
    var remainingSeconds by remember(videoNote.file, videoNote.durationSeconds) {
        mutableIntStateOf(videoNote.durationSeconds)
    }
    var playbackFailed by remember(videoNote.file) { mutableStateOf(false) }
    var playedMarked by remember(videoNote.file) { mutableStateOf(false) }

    val rawState by key(videoNote.file, downloadAttempt, rawMediaLoader) {
        produceState<RawMediaState?>(null) {
            val ref = videoNote.file
            if (downloadAttempt > 0 && ref != null && ref.allowed && rawMediaLoader != null) {
                rawMediaLoader.loadRaw(ref).collect { value = it }
            }
        }
    }

    val readyMedia = rawState as? RawMediaState.Ready
    val isDownloading = rawState is RawMediaState.Downloading
    val downloadFailed = rawState is RawMediaState.Failed || rawState is RawMediaState.TooLarge || rawState is RawMediaState.Unavailable

    fun resetPlayback() {
        pendingPlayAfterDownload = false
        playing = false
        activeSession = false
        progressFraction = 0f
        remainingSeconds = videoNote.durationSeconds
    }

    fun togglePlayback() {
        if (!activeSession || !chatPlaybackActive) return
        playing = !playing
        coordinator?.setPlaying(owner, playing)
    }

    fun startPlayback() {
        val ref = videoNote.file ?: return
        if (!chatPlaybackActive || !playbackSupported || !ref.allowed || videoNote.isSecret || readyMedia == null) return
        playbackFailed = false
        if (coordinator != null && !coordinator.start(owner, ref, videoNote.durationSeconds * 1000L, ::togglePlayback, ::resetPlayback)) return
        activeSession = true
        playing = true
    }

    DisposableEffect(owner, coordinator) { onDispose { coordinator?.detach(owner) } }
    LaunchedEffect(chatPlaybackActive, videoNote.file?.allowed, videoNote.isSecret, readyMedia, playbackSupported) {
        if (!chatPlaybackActive || !playbackSupported || videoNote.file?.allowed != true || videoNote.isSecret || readyMedia == null) {
            if (activeSession) { coordinator?.detach(owner); resetPlayback() }
            if (!chatPlaybackActive || !playbackSupported || videoNote.file?.allowed != true || videoNote.isSecret) {
                coordinator?.cancelPending(owner)
                pendingPlayAfterDownload = false
            }
        }
    }
    LaunchedEffect(readyMedia, pendingPlayAfterDownload) {
        if (readyMedia != null && pendingPlayAfterDownload) {
            pendingPlayAfterDownload = false
            startPlayback()
        }
    }
    LaunchedEffect(downloadFailed) {
        if (downloadFailed) { coordinator?.cancelPending(owner); pendingPlayAfterDownload = false }
    }

    val canDownload = videoNote.file?.allowed == true && !videoNote.isSecret && rawMediaLoader != null

    fun handleClick() {
        if (!canDownload || !chatPlaybackActive) return
        if (!playbackSupported) {
            // Unsupported platform or an explicitly bounded native decoder: never fake playback.
            unavailableNoticed = true
            if (!durationLimited && readyMedia == null && !isDownloading) downloadAttempt++
            return
        }
        if (activeSession) {
            if (coordinator != null) coordinator.toggle(owner) else togglePlayback()
            return
        }
        val ref = videoNote.file ?: return
        if (pendingPlayAfterDownload) {
            coordinator?.cancelPending(owner)
            pendingPlayAfterDownload = false
            return
        }
        if (coordinator != null && !coordinator.request(owner, ref) { pendingPlayAfterDownload = false }) return
        if (readyMedia == null) {
            pendingPlayAfterDownload = true
            if (!isDownloading) downloadAttempt++
        } else startPlayback()
    }

    val stateDesc = when {
        !playbackSupported && unavailableNoticed -> unavailableLabel
        playing -> labels.playingState
        activeSession -> labels.pausedState
        isDownloading -> labels.loadingState
        else -> null
    }

    val durationText = formatDuration(if (activeSession) remainingSeconds else videoNote.durationSeconds)
    val a11yDescription = "${labels.videoNoteDescription}, $durationText"

    Column(
        modifier = modifier,
        horizontalAlignment = if (outgoing) Alignment.End else Alignment.Start,
    ) {
        Box(
            modifier = Modifier.size(circleSize),
            contentAlignment = Alignment.Center,
        ) {
            // Circular masked media viewport
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(VideoNoteBackdropBrush)
                    .testTag("videoNoteBubble")
                    .combinedClickable(
                        role = Role.Button,
                        onClickLabel = if (playing) labels.pauseAction else labels.playAction,
                        onClick = ::handleClick,
                        onLongClick = onLongPress,
                    )
                    .semantics {
                        contentDescription = a11yDescription
                        if (stateDesc != null) stateDescription = stateDesc
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Minithumbnail & Thumbnail layers
                val preview = thumbBitmap ?: miniPreview
                if (preview != null) {
                    Image(
                        bitmap = preview,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }

                // Active video surface inside circular clip
                if (activeSession && readyMedia != null) {
                    VideoNotePlatformSurface(
                        privatePath = readyMedia.privatePath,
                        videoBytes = readyMedia.bytes,
                        playing = playing,
                        durationSeconds = videoNote.durationSeconds,
                        onProgress = { posMs, durMs ->
                            progressFraction = if (durMs > 0L) (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f) else 0f
                            remainingSeconds = ((durMs - posMs + 500L) / 1000L).toInt().coerceAtLeast(0)
                            coordinator?.update(owner, playing, posMs, durMs)
                            if (playing && posMs > 0L && !playedMarked) {
                                playedMarked = true
                                currentOnPlayed()
                            }
                        },
                        onEnded = {
                            coordinator?.detach(owner)
                            resetPlayback()
                        },
                        onError = {
                            coordinator?.detach(owner)
                            resetPlayback()
                            playbackFailed = true
                        },
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                }

                // Progress ring (playback or download)
                if (activeSession) {
                    VideoNoteProgressRing(progressFraction, p.accent, Color.White.copy(alpha = 0.3f))
                } else if (isDownloading) {
                    val dl = rawState as RawMediaState.Downloading
                    val dlProgress = if (dl.total != null && dl.total > 0L) {
                        (dl.downloaded.toFloat() / dl.total.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    VideoNoteProgressRing(dlProgress, p.accent, Color.White.copy(alpha = 0.25f))
                }

                // Center status overlay
                when {
                    !playbackSupported && unavailableNoticed -> Text(
                        text = unavailableLabel,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    isDownloading -> CircularProgressIndicator(
                        modifier = Modifier.size(38.dp),
                        color = Color.White,
                        strokeWidth = 3.dp,
                    )
                    (downloadFailed && downloadAttempt > 0) || playbackFailed -> Text(
                        text = if (playbackFailed) labels.playbackFailed else labels.downloadFailed,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .background(Color.Black.copy(alpha = 0.65f), CircleShape)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    !playing -> Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.45f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (activeSession) "▶" else if (canDownload) "▶" else "•",
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                }

                // Bottom-left duration & optional time overlay inside the circle edge
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.62f))
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = durationText,
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                    if (!activeSession) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (playing) "🔊" else "🔇",
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                    if (timeLabel.isNotBlank()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = timeLabel,
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }

            // Unseen dot next to the circle
            if (!videoNote.isViewed && !playedMarked) {
                Box(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 2.dp)
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(p.accent),
                )
            }
        }
    }
}

@Composable
private fun VideoNoteProgressRing(
    fraction: Float,
    accent: Color,
    trackColor: Color,
) {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val stroke = 4.dp.toPx()
        val arcSize = Size(size.width - stroke, size.height - stroke)
        val inset = Offset(stroke / 2f, stroke / 2f)
        drawArc(
            color = trackColor,
            startAngle = -90f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = inset,
            size = arcSize,
            style = Stroke(stroke),
        )
        drawArc(
            color = accent,
            startAngle = -90f,
            sweepAngle = 360f * fraction.coerceIn(0f, 1f),
            useCenter = false,
            topLeft = inset,
            size = arcSize,
            style = Stroke(stroke),
        )
    }
}

private fun formatDuration(seconds: Int): String {
    val safe = seconds.coerceAtLeast(0)
    return "${safe / 60}:${(safe % 60).toString().padStart(2, '0')}"
}
