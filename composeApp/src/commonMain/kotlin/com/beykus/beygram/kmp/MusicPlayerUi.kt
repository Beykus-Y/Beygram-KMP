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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.SliderDefaults
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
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
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsPanel
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsWorkspaceHost
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface
import com.beykus.beygram.kmp.music.BgMixHandoverBlockReason
import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.SlimMusicPlayerBar
import com.beykus.beygram.kmp.ui.SlimPlayerTags
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlin.math.min

/** Optional deterministic artwork override for previews and screenshot tests. */
val LocalTrackArtworkOverride = staticCompositionLocalOf<ImageBitmap?> { null }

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
    val image = LocalTrackArtworkOverride.current ?: rememberRemoteArtwork(artworkUrl)
    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(Color(0xFF2B2148)),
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
            DesktopGlyphIcon(
                glyph = DesktopGlyph.Music,
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size((symbolSize.value * 1.35f).dp),
                strokeScale = 1.15f,
            )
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
    if (session.title.isBlank()) return
    val duration = session.status.durationMs.coerceAtLeast(0L)
    val fraction = if (duration > 0L) {
        (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f)
    } else 0f
    val playing = session.status.playing || session.status.starting
    val subtitle = if (session.error.isNotBlank()) "Playback unavailable" else session.artist.ifBlank { "BeyGram" }
    SlimMusicPlayerBar(
        title = session.title,
        artist = subtitle,
        playing = playing,
        progress = fraction,
        onToggle = { session.toggle() },
        onPrevious = { session.previous() },
        onNext = { session.next() },
        onExpand = onExpand,
        onClose = { session.stop() },
        previousEnabled = session.hasPrevious && !session.busy,
        nextEnabled = session.hasNext && !session.busy,
        toggleEnabled = !session.busy && session.error.isBlank(),
        closeEnabled = !session.busy,
        tags = SlimPlayerTags(),
    )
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
internal fun FullMusicPlayer(
    session: MusicSession,
    onCollapse: () -> Unit,
    initialShowLyrics: Boolean = false,
    lyricsOverride: LyricsLoadState? = null,
) {
    val p = workspaceColors()
    var showQueue by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(initialShowLyrics) }
    var dragFraction by remember(session.title, session.queueIndex) { mutableStateOf<Float?>(null) }
    val duration = session.status.durationMs.takeIf { it > 0L } ?: session.currentTrack?.durationMs ?: 0L
    val liveFraction = if (duration > 0L) (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val displayedFraction = dragFraction ?: liveFraction
    val shownPosition = if (dragFraction != null) ((dragFraction ?: 0f) * duration).toLong() else session.status.positionMs
    val artworkUrl = session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl

    LaunchedEffect(session.seeking) {
        if (!session.seeking && dragFraction != null) dragFraction = null
    }
    LaunchedEffect(session.title) {
        if (session.title.isBlank()) {
            showLyrics = false
            onCollapse()
        }
    }

    if (showLyrics) {
        PlayerLyricsSheet(
            session = session,
            onBack = { showLyrics = false },
            onCollapse = onCollapse,
            lyricsOverride = lyricsOverride,
        )
        return
    }

    if (showQueue) {
        QueuePanel(session, onBack = { showQueue = false }, onCollapse = onCollapse)
        return
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("fullPlayer"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // Top row stays inside the 560dp canvas.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Back,
                    contentDescription = "Свернуть",
                    onClick = onCollapse,
                    size = 36.dp,
                    glyphSize = 18.dp,
                    tooltip = "Свернуть",
                    modifier = Modifier.testTag("playerCollapse"),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    "Плеер",
                    color = p.text,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.weight(1f))
                BgMediaChip(session)
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = { showQueue = true },
                    enabled = session.queue.isNotEmpty(),
                    modifier = Modifier.testTag("playerQueue"),
                ) {
                    Text("Очередь ${session.queue.size}", color = if (session.queue.isNotEmpty()) p.accentInk else p.muted)
                }
            }

            Spacer(Modifier.height(12.dp))
            Box(
                Modifier
                    .size(320.dp)
                    .shadow(14.dp, RoundedCornerShape(24.dp))
                    .clip(RoundedCornerShape(24.dp))
                    .testTag("playerCover"),
                contentAlignment = Alignment.Center,
            ) {
                TrackCover(artworkUrl, Modifier.fillMaxSize(), corner = 24.dp, symbolSize = 64.sp)
            }
            Spacer(Modifier.height(16.dp))
            Text(
                session.title,
                color = p.text,
                fontSize = 22.sp,
                lineHeight = 27.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().testTag("playerTitle"),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                if (session.error.isNotBlank()) session.error else session.artist.ifBlank { "BeyGram" },
                color = if (session.error.isNotBlank()) MaterialTheme.colors.error else p.muted,
                fontSize = 14.sp,
                lineHeight = 18.sp,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().testTag("playerArtist"),
            )

            session.bgMixTransition?.let { transition ->
                val target = session.queue.firstOrNull { it.key == transition.targetKey }?.title ?: transition.targetKey
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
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
                    Box(Modifier.fillMaxWidth().height(3.dp).clip(CircleShape).background(p.line)) {
                        Box(Modifier.fillMaxWidth(transition.progress.coerceIn(0f, 1f)).height(3.dp).background(p.accentInk))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))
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
                    colors = SliderDefaults.colors(
                        thumbColor = p.accent,
                        activeTrackColor = p.accent,
                        inactiveTrackColor = p.line,
                        disabledThumbColor = p.disabled,
                        disabledActiveTrackColor = p.line,
                        disabledInactiveTrackColor = p.line,
                    ),
                    modifier = Modifier.fillMaxWidth().testTag("playerSeek"),
                )
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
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

            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(24.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Shuffle,
                    contentDescription = "Shuffle",
                    onClick = { session.toggleShuffle() },
                    enabled = session.queue.size > 1,
                    selected = session.shuffleEnabled,
                    size = 44.dp,
                    glyphSize = 20.dp,
                    tooltip = "Перемешать",
                    modifier = Modifier.testTag("playerShuffle"),
                )
                DesktopIconButton(
                    glyph = DesktopGlyph.Previous,
                    contentDescription = "Previous",
                    onClick = { session.previous() },
                    enabled = session.hasPrevious && !session.busy,
                    size = 44.dp,
                    glyphSize = 22.dp,
                    tooltip = "Предыдущий трек",
                    modifier = Modifier.testTag("playerPrev"),
                )
                val playing = session.status.playing || session.status.starting
                val playLabel = if (playing) "Pause" else "Resume"
                DesktopIconButton(
                    glyph = if (playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                    contentDescription = playLabel,
                    onClick = { session.toggle() },
                    enabled = !session.busy && session.error.isBlank(),
                    filled = true,
                    size = 64.dp,
                    glyphSize = 26.dp,
                    tooltip = if (playing) "Пауза" else "Воспроизвести",
                    shape = CircleShape,
                    modifier = Modifier.testTag("playerPlayPause"),
                )
                DesktopIconButton(
                    glyph = DesktopGlyph.Next,
                    contentDescription = "Next",
                    onClick = { session.next() },
                    enabled = session.hasNext && !session.busy,
                    size = 44.dp,
                    glyphSize = 22.dp,
                    tooltip = "Следующий трек",
                    modifier = Modifier.testTag("playerNext"),
                )
                DesktopIconButton(
                    glyph = if (session.repeatMode == PlaybackRepeatMode.One) DesktopGlyph.RepeatOne else DesktopGlyph.Repeat,
                    contentDescription = "Repeat ${session.repeatMode.name}",
                    onClick = { session.toggleRepeat() },
                    enabled = true,
                    selected = session.repeatMode != PlaybackRepeatMode.Off,
                    size = 44.dp,
                    glyphSize = 20.dp,
                    tooltip = "Повтор",
                    modifier = Modifier.testTag("playerRepeat"),
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { session.toggleLike() }
                        .semantics { contentDescription = if (session.liked) "Unlike" else "Like" }
                        .testTag("playerLike")
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DesktopGlyphIcon(
                        glyph = DesktopGlyph.Heart,
                        tint = if (session.liked) Color(0xFFFF5C8A) else p.muted,
                        modifier = Modifier.size(18.dp),
                        strokeScale = 1f,
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        if (session.liked) "В избранном" else "Мне нравится",
                        color = if (session.liked) Color(0xFFFF7AA6) else p.text,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                Spacer(Modifier.width(4.dp))
                TextButton(
                    onClick = { showLyrics = true },
                    modifier = Modifier.testTag("playerLyrics"),
                ) {
                    Text(
                        "Текст",
                        color = p.accentInk,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (session.supportsVolume) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DesktopGlyphIcon(
                            glyph = if (session.volume <= 0.01f) DesktopGlyph.VolumeOff else DesktopGlyph.Volume,
                            tint = p.muted,
                            modifier = Modifier.size(18.dp).semantics { contentDescription = "Volume" },
                            strokeScale = 1f,
                        )
                        Spacer(Modifier.width(6.dp))
                        Slider(
                            value = session.volume,
                            onValueChange = { session.updateVolume(it) },
                            valueRange = 0f..1f,
                            colors = SliderDefaults.colors(
                                thumbColor = p.accent,
                                activeTrackColor = p.accent,
                                inactiveTrackColor = p.line,
                            ),
                            modifier = Modifier.width(124.dp).testTag("playerVolume"),
                        )
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}

@Composable
private fun PlayerLyricsSheet(
    session: MusicSession,
    onBack: () -> Unit,
    onCollapse: () -> Unit,
    lyricsOverride: LyricsLoadState? = null,
) {
    val p = workspaceColors()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(p.background)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .testTag("playerLyricsSheet"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 560.dp)
                .fillMaxSize()
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onBack, modifier = Modifier.testTag("lyricsBack")) {
                    Text("← К плееру", color = p.accentInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        session.title.ifBlank { "Плеер" },
                        color = p.text,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (session.artist.isNotBlank()) {
                        Text(
                            session.artist,
                            color = p.muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                DesktopIconButton(
                    glyph = DesktopGlyph.Close,
                    contentDescription = "Свернуть",
                    onClick = onCollapse,
                    size = 34.dp,
                    glyphSize = 16.dp,
                    tooltip = "Свернуть",
                )
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .workspaceSurface(RoundedCornerShape(18.dp), p.panel, outline = true, elevated = false),
            ) {
                if (lyricsOverride != null) {
                    LyricsPanel(
                        state = lyricsOverride,
                        positionMs = session.status.positionMs,
                        onSeekTo = session::seekTo,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LyricsWorkspaceHost(session, Modifier.fillMaxSize())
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
