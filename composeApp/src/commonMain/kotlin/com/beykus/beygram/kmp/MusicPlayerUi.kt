package com.beykus.beygram.kmp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.Slider
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.music.BgMixHandoverBlockReason
import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlin.math.min

internal fun playerClock(ms: Long): String {
    val sec = ms.coerceAtLeast(0L) / 1000L
    return (sec / 60L).toString() + ":" + (sec % 60L).toString().padStart(2, '0')
}

@Composable
internal fun TrackCover(
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    symbolSize: TextUnit = 20.sp,
) {
    val image = rememberRemoteArtwork(artworkUrl)
    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xff2b2148), Color(0xff5d49a8), Color(0xff9378ff)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text("♪", color = Color.White.copy(alpha = 0.9f), fontSize = symbolSize, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MiniControlButton(
    icon: String,
    label: String,
    enabled: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    Box(
        Modifier
            .size(38.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            icon,
            color = if (enabled) p.text else p.muted.copy(alpha = 0.45f),
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
internal fun MiniMusicPlayer(session: MusicSession, onExpand: () -> Unit) {
    val p = workspaceColors()
    if (session.title.isBlank()) return
    val duration = session.status.durationMs.coerceAtLeast(0L)
    val fraction = if (duration > 0L) {
        (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    } else 0f
    val playing = session.status.playing || session.status.starting
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .workspaceChrome(WorkspaceChrome.Player)
            .clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClickLabel = "Open player", onClick = onExpand)
            .testTag("miniPlayer")
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TrackCover(session.artworkUrl, Modifier.size(44.dp), corner = 12.dp, symbolSize = 20.sp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        session.title,
                        color = MaterialTheme.colors.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (session.bgMixActive || session.bgMixPreparing) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "BG",
                            color = p.accentInk,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .background(p.selection, RoundedCornerShape(6.dp))
                                .padding(horizontal = 4.dp, vertical = 1.dp),
                        )
                    }
                }
                Text(
                    if (session.error.isNotBlank()) "Playback unavailable" else session.artist.ifBlank { "BeyGram" },
                    color = if (session.error.isNotBlank()) MaterialTheme.colors.error else p.muted,
                    style = MaterialTheme.typography.caption,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            MiniControlButton("⏮", "Previous", enabled = session.hasPrevious && !session.busy, tag = "miniPrev") {
                session.previous()
            }
            MiniControlButton(
                icon = if (session.busy || session.status.starting) "…" else if (playing) "⏸" else "▶",
                label = if (playing) "Pause" else "Resume",
                enabled = !session.busy && session.error.isBlank(),
                tag = "miniPlayPause",
            ) { session.toggle() }
            MiniControlButton("⏭", "Next", enabled = session.hasNext && !session.busy, tag = "miniNext") {
                session.next()
            }
            MiniControlButton("✕", "Close", enabled = !session.busy, tag = "miniClose") { session.stop() }
        }
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(CircleShape)
                .background(p.line),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction)
                    .height(3.dp)
                    .background(MaterialTheme.colors.primary),
            )
        }
        Spacer(Modifier.height(2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                playerClock(session.status.positionMs),
                color = p.muted,
                fontSize = 10.sp,
            )
            Text(
                playerClock(session.status.positionMs) + " / " + playerClock(duration),
                color = p.muted,
                fontSize = 10.sp,
                modifier = Modifier.testTag("musicClock"),
            )
            Text(playerClock(duration), color = p.muted, fontSize = 10.sp)
        }
    }
}

@Composable
private fun PlayerIconButton(
    icon: String,
    label: String,
    enabled: Boolean,
    active: Boolean = false,
    tag: String,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    Box(
        Modifier
            .size(48.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label }
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            icon,
            color = when {
                !enabled -> p.muted.copy(alpha = 0.4f)
                active -> p.accentInk
                else -> p.text
            },
            fontSize = 20.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (active) {
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 2.dp)
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(p.accentInk),
            )
        }
    }
}

private fun bgReasonLabel(reason: BgMixHandoverBlockReason): String = when (reason) {
    BgMixHandoverBlockReason.Ready -> "готов к передаче"
    BgMixHandoverBlockReason.Disabled -> "выключен"
    BgMixHandoverBlockReason.NativeUnavailable -> "нет нативного движка"
    BgMixHandoverBlockReason.NotMusicOrPrivate -> "не музыка"
    BgMixHandoverBlockReason.FormatNotCandidate -> "формат не подходит"
    BgMixHandoverBlockReason.Retiring -> "передача"
    BgMixHandoverBlockReason.TrackRejected -> "трек отклонён"
    BgMixHandoverBlockReason.AttemptsExhausted -> "попытки исчерпаны"
    BgMixHandoverBlockReason.NotPlaying -> "ожидание"
    BgMixHandoverBlockReason.SpeedNotNormal -> "скорость не 1×"
    BgMixHandoverBlockReason.WindowTooShort -> "мало времени"
    BgMixHandoverBlockReason.FileNotReady -> "файл не готов"
}

@Composable
private fun BgMediaChip(session: MusicSession) {
    val p = workspaceColors()
    val reasonText = bgReasonLabel(session.bgMixBlockReason)
    val active = session.bgMixActive
    val preparing = session.bgMixPreparing
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = when {
            active -> p.accent.copy(alpha = 0.22f)
            preparing -> p.accent.copy(alpha = 0.14f)
            else -> p.soft
        },
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button) { session.enableBgMix(!session.bgMixEnabled) }
            .semantics {
                contentDescription = "BG Media"
                stateDescription = if (session.bgMixEnabled) reasonText else "выключен"
            }
            .testTag("bgMediaChip"),
    ) {
        Text(
            when {
                !session.bgMixEnabled -> "BG выкл"
                active -> "BG Mix"
                preparing -> "BG…"
                else -> "BG"
            },
            color = if (active || preparing) p.accentInk else p.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

@Composable
internal fun FullMusicPlayer(session: MusicSession, onCollapse: () -> Unit) {
    val p = workspaceColors()
    var showQueue by remember { mutableStateOf(false) }
    var dragFraction by remember(session.title, session.queueIndex) { mutableStateOf<Float?>(null) }
    val duration = session.status.durationMs.takeIf { it > 0L } ?: session.currentTrack?.durationMs ?: 0L
    val liveFraction = if (duration > 0L) (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val displayedFraction = dragFraction ?: liveFraction
    val shownPosition = if (dragFraction != null) ((dragFraction ?: 0f) * duration).toLong() else session.status.positionMs

    LaunchedEffect(session.seeking) {
        if (!session.seeking && dragFraction != null) dragFraction = null
    }
    LaunchedEffect(session.title) {
        if (session.title.isBlank()) onCollapse()
    }

    if (showQueue) {
        QueuePanel(session, onBack = { showQueue = false }, onCollapse = onCollapse)
        return
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(MaterialTheme.colors.background, p.soft)))
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("fullPlayer"),
    ) {
        val coverSize = minOf(maxWidth - 56.dp, maxHeight * 0.42f).coerceIn(120.dp, 360.dp)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCollapse, modifier = Modifier.testTag("playerCollapse")) {
                    Text("⌄ Свернуть", color = p.accentInk, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.weight(1f))
                BgMediaChip(session)
                Spacer(Modifier.width(6.dp))
                TextButton(
                    onClick = { showQueue = true },
                    enabled = session.queue.isNotEmpty(),
                    modifier = Modifier.testTag("playerQueue"),
                ) {
                    Text("Очередь ${session.queue.size}", color = if (session.queue.isNotEmpty()) p.accentInk else p.muted)
                }
            }

            Spacer(Modifier.height(6.dp))
            Box(
                Modifier
                    .size(coverSize)
                    .shadow(16.dp, RoundedCornerShape(26.dp)),
                contentAlignment = Alignment.Center,
            ) {
                TrackCover(session.artworkUrl, Modifier.fillMaxSize(), corner = 26.dp, symbolSize = 64.sp)
            }
            Spacer(Modifier.height(14.dp))
            Text(
                session.title,
                style = MaterialTheme.typography.h5,
                color = p.text,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("playerTitle"),
            )
            Text(
                if (session.error.isNotBlank()) session.error else session.artist.ifBlank { "BeyGram" },
                style = MaterialTheme.typography.subtitle1,
                color = if (session.error.isNotBlank()) MaterialTheme.colors.error else p.muted,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("playerArtist"),
            )

            session.bgMixTransition?.let { transition ->
                val target = session.queue.firstOrNull { it.key == transition.targetKey }?.title ?: transition.targetKey
                Spacer(Modifier.height(8.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(p.selection)
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                ) {
                    Text(
                        "BG Mix · переход" + if (target != null) " → $target" else "",
                        color = p.accentInk,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(4.dp))
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(CircleShape)
                            .background(p.line),
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth(transition.progress.coerceIn(0f, 1f))
                                .height(3.dp)
                                .background(p.accentInk),
                        )
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Column(Modifier.fillMaxWidth()) {
                Slider(
                    value = displayedFraction,
                    onValueChange = { dragFraction = it },
                    onValueChangeFinished = {
                        val target = dragFraction
                        dragFraction = null
                        if (target != null) session.seekToFraction(target)
                    },
                    enabled = session.supportsSeek && !session.busy && session.error.isBlank() && duration > 0L,
                    valueRange = 0f..1f,
                    modifier = Modifier.fillMaxWidth().testTag("playerSeek"),
                )
                Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        playerClock(shownPosition),
                        color = p.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("playerPosition"),
                    )
                    Text(
                        playerClock(duration),
                        color = p.muted,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("playerDuration"),
                    )
                }
            }

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
            ) {
                PlayerIconButton(
                    icon = "🔀",
                    label = "Shuffle",
                    enabled = session.queue.size > 1,
                    active = session.shuffleEnabled,
                    tag = "playerShuffle",
                ) { session.toggleShuffle() }
                PlayerIconButton(
                    icon = "⏮",
                    label = "Previous",
                    enabled = session.hasPrevious && !session.busy,
                    tag = "playerPrev",
                ) { session.previous() }
                val playing = session.status.playing || session.status.starting
                val playLabel = if (playing) "Pause" else "Resume"
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colors.primary,
                    elevation = 4.dp,
                    modifier = Modifier
                        .size(68.dp)
                        .clip(CircleShape)
                        .clickable(
                            enabled = !session.busy && session.error.isBlank(),
                            role = Role.Button,
                            onClick = { session.toggle() },
                        )
                        .semantics { contentDescription = playLabel }
                        .testTag("playerPlayPause"),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            if (session.busy || session.status.starting) "…" else if (playing) "⏸" else "▶",
                            color = MaterialTheme.colors.onPrimary,
                            fontSize = 28.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
                PlayerIconButton(
                    icon = "⏭",
                    label = "Next",
                    enabled = session.hasNext && !session.busy,
                    tag = "playerNext",
                ) { session.next() }
                PlayerIconButton(
                    icon = if (session.repeatMode == PlaybackRepeatMode.One) "🔂" else "🔁",
                    label = "Repeat ${session.repeatMode.name}",
                    enabled = true,
                    active = session.repeatMode != PlaybackRepeatMode.Off,
                    tag = "playerRepeat",
                ) { session.toggleRepeat() }
            }

            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = { session.toggleLike() },
                    modifier = Modifier
                        .testTag("playerLike")
                        .semantics { contentDescription = if (session.liked) "Unlike" else "Like" },
                ) {
                    Text(
                        (if (session.liked) "♥ " else "♡ ") + if (session.liked) "В избранном" else "Мне нравится",
                        color = if (session.liked) Color(0xffff5c8a) else p.text,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (session.supportsVolume) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (session.volume <= 0.01f) "🔇" else "🔊",
                            fontSize = 16.sp,
                            modifier = Modifier.semantics { contentDescription = "Volume" },
                        )
                        Slider(
                            value = session.volume,
                            onValueChange = { session.updateVolume(it) },
                            valueRange = 0f..1f,
                            modifier = Modifier.width(132.dp).testTag("playerVolume"),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QueuePanel(session: MusicSession, onBack: () -> Unit, onCollapse: () -> Unit) {
    val p = workspaceColors()
    Column(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colors.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("queuePanel"),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onBack, modifier = Modifier.testTag("queueBack")) {
                Text("← К плееру", color = p.accentInk)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Очередь", color = p.text, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Text("${session.queue.size} треков", color = p.muted, fontSize = 11.sp)
            }
            TextButton(onClick = onCollapse) { Text("Свернуть", color = p.muted) }
        }
        Divider(color = p.line)
        if (session.queue.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Очередь пуста", color = p.muted)
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(session.queue, key = { index, track -> "$index:${track.key}" }) { index, track ->
                    val current = index == session.queueIndex
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (current) p.selection else Color.Transparent)
                            .clickable(role = Role.Button) {
                                session.playAt(index)
                                onBack()
                            }
                            .testTag("queueRow-$index")
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TrackCover(track.artworkUrl, Modifier.size(44.dp), corner = 10.dp, symbolSize = 18.sp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                track.title,
                                color = if (current) p.accentInk else p.text,
                                fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                track.artist.ifBlank { "BeyGram" },
                                color = p.muted,
                                style = MaterialTheme.typography.caption,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val duration = track.durationMs
                        if (current) {
                            Text("Играет", color = p.accentInk, style = MaterialTheme.typography.caption, fontWeight = FontWeight.SemiBold)
                        } else if (duration != null && duration > 0L) {
                            Text(playerClock(duration), color = p.muted, style = MaterialTheme.typography.caption)
                        }
                    }
                }
            }
        }
    }
}
