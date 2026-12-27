package com.beykus.beygram.kmp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsPanel
import com.beykus.beygram.kmp.music.lyrics.ui.LyricsWorkspaceHost
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LiquidGlassBackdrop
import com.beykus.beygram.kmp.ui.SlimMusicPlayerBar
import com.beykus.beygram.kmp.ui.SlimPlayerTags
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.workspaceSurface

/** Optional deterministic artwork override for previews and screenshot tests. */
val LocalTrackArtworkOverride = staticCompositionLocalOf<ImageBitmap?> { null }

internal enum class PlayerPanelTab { Player, Lyrics, Queue }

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
    embeddedArtwork: ImageBitmap? = null,
) {
    val image = LocalTrackArtworkOverride.current ?: embeddedArtwork ?: rememberRemoteArtwork(artworkUrl)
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

/**
 * Isolated blurred cover backdrop layer. Intentionally reads ONLY the artwork and theme tokens
 * (never `positionMs` or playback ticks) so Skiko [BlurEffect] is never recalculated per tick.
 */
@Composable
internal fun BlurredPlayerBackdrop(
    artworkUrl: String?,
    modifier: Modifier = Modifier,
    alwaysBlurCover: Boolean = false,
    embeddedArtwork: ImageBitmap? = null,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val dark = p.background.luminance() < 0.5f
    val image = LocalTrackArtworkOverride.current ?: embeddedArtwork ?: rememberRemoteArtwork(artworkUrl)
    // One BlurEffect instance per composition instead of recreating it inside graphicsLayer on every draw.
    val coverBlur = remember { BlurEffect(52f, 52f, TileMode.Clamp) }

    Box(modifier.fillMaxSize().background(p.background)) {
        if (geometry.glass || alwaysBlurCover) {
            if (image != null) {
                Image(
                    bitmap = image,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = 1.18f
                            scaleY = 1.18f
                            renderEffect = coverBlur
                        },
                )
                val tint = if (dark) {
                    Color(0xFF0A0C14).copy(alpha = if (geometry.glass) 0.58f else 0.72f)
                } else {
                    Color(0xFFF4F6FA).copy(alpha = if (geometry.glass) 0.64f else 0.76f)
                }
                Box(Modifier.fillMaxSize().background(tint))
            } else {
                // Exactly one ambient blur when there is no cover (no stacked extra blur layers).
                LiquidGlassBackdrop(Modifier.fillMaxSize())
            }
        }
    }
}

/**
 * Contour B — Compact background-music dock pinned to the bottom of the chat list column (~316dp).
 * Visible across chats, contacts, search, and when profile is open; respects Classic / M3 / Liquid Glass.
 */
@Composable
internal fun ChatListMusicDock(
    session: MusicSession,
    panelOpen: Boolean,
    onTogglePanel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (session.title.isBlank()) return
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val duration = session.status.durationMs.takeIf { it > 0L } ?: session.currentTrack?.durationMs ?: 0L
    val fraction = if (duration > 0L) (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val playing = session.status.playing || session.status.starting
    val artworkUrl = session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl
    val subtitle = if (session.error.isNotBlank()) "Ошибка воспроизведения" else session.artist.ifBlank { "BeyGram" }

    val dockBg = if (geometry.glass) p.playerBar.copy(alpha = 0.78f) else p.playerBar

    Column(
        modifier
            .fillMaxWidth()
            .background(dockBg)
            .then(
                if (geometry.glass) Modifier.border(0.75.dp, p.rim)
                else Modifier,
            )
            .testTag("miniPlayer"),
    ) {
        // 2dp progress bar along the top edge of the dock.
        Box(Modifier.fillMaxWidth().height(2.dp).background(p.line.copy(alpha = 0.55f))) {
            if (fraction > 0f) {
                Box(Modifier.fillMaxWidth(fraction).height(2.dp).background(p.accent))
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onTogglePanel)
                .padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TrackCover(artworkUrl, Modifier.size(40.dp), corner = 8.dp, symbolSize = 14.sp, embeddedArtwork = session.embeddedArtwork)
            Column(Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    color = p.text,
                    fontSize = 13.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    color = if (session.error.isNotBlank()) MaterialTheme.colors.error else p.muted,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (duration > 0L) {
                    Text(
                        text = "${playerClock(session.status.positionMs)} / ${playerClock(duration)}",
                        color = p.muted,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        modifier = Modifier.testTag("musicClock"),
                    )
                }
            }
            DesktopIconButton(
                glyph = if (playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                contentDescription = if (playing) "Пауза" else "Воспроизвести",
                onClick = { session.toggle() },
                enabled = !session.busy,
                size = 30.dp,
                glyphSize = 15.dp,
                tint = if (playing) p.accent else null,
                tooltip = if (playing) "Пауза" else "Воспроизвести",
                modifier = Modifier.testTag("miniPlayPause"),
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Next,
                contentDescription = "Следующий трек",
                onClick = { session.next() },
                enabled = session.hasNext,
                size = 28.dp,
                glyphSize = 13.dp,
                tooltip = "Следующий трек",
                modifier = Modifier.testTag("miniNext"),
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Expand,
                contentDescription = if (panelOpen) "Свернуть плеер" else "Открыть плеер",
                onClick = onTogglePanel,
                selected = panelOpen,
                size = 28.dp,
                glyphSize = 13.dp,
                tooltip = if (panelOpen) "Свернуть панель" else "Панель плеера",
                modifier = Modifier.testTag("miniExpand"),
            )
            DesktopIconButton(
                glyph = DesktopGlyph.Close,
                contentDescription = "Закрыть",
                onClick = { session.stop() },
                size = 28.dp,
                glyphSize = 13.dp,
                tooltip = "Закрыть",
                modifier = Modifier.testTag("miniClose"),
            )
        }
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
    val subtitle = if (session.error.isNotBlank()) "Воспроизведение недоступно" else session.artist.ifBlank { "BeyGram" }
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

/** Fixed-width BG Media chip so toggling BG ↔ BG выкл never shifts header layout. */
@Composable
private fun BgMediaChip(session: MusicSession) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val reasonText = bgReasonLabel(session.bgMixBlockReason)
    val active = session.bgMixActive
    val preparing = session.bgMixPreparing
    val bgColor = when {
        active -> p.accent.copy(alpha = 0.24f)
        preparing -> p.accent.copy(alpha = 0.16f)
        geometry.glass -> p.soft.copy(alpha = 0.65f)
        else -> p.soft
    }
    Box(
        modifier = Modifier
            .width(76.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bgColor)
            .then(
                if (geometry.glass) Modifier.border(0.75.dp, p.rim, RoundedCornerShape(14.dp))
                else Modifier,
            )
            .clickable(enabled = session.bgMixAvailable, role = Role.Button) { session.enableBgMix(!session.bgMixEnabled) }
            .semantics {
                contentDescription = "BG Media"
                stateDescription = if (session.bgMixEnabled) reasonText else "выключен"
            }
            .padding(horizontal = 10.dp, vertical = 5.dp)
            .testTag("bgMediaChip"),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = when {
                !session.bgMixEnabled -> "BG выкл"
                active -> "BG Mix"
                preparing -> "BG…"
                else -> "BG"
            },
            color = if (active || preparing) p.accentInk else p.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * Right-hand 380dp desktop music player dock sitting alongside the chat timeline (mutually
 * exclusive with the Profile inspector). Includes tabs «Плеер» / «Текст» / «Очередь» and a
 * button to expand into 2-column Focus Mode.
 */
@Composable
internal fun DesktopPlayerSidePanel(
    session: MusicSession,
    onExpandFocus: () -> Unit,
    onClose: () -> Unit,
    initialTab: PlayerPanelTab = PlayerPanelTab.Player,
    lyricsOverride: LyricsLoadState? = null,
    modifier: Modifier = Modifier,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    var tab by remember { mutableStateOf(initialTab) }
    val artworkUrl = session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl
    val panelShape = RoundedCornerShape(geometry.panelRadius)

    Box(
        modifier
            .fillMaxSize()
            .then(
                if (geometry.panelGap > 0.dp) Modifier.workspaceSurface(panelShape, p.panel, elevated = true)
                else Modifier.background(p.panel),
            )
            .testTag("desktopPlayerSidePanel"),
    ) {
        if (geometry.glass) {
            BlurredPlayerBackdrop(artworkUrl = artworkUrl, modifier = Modifier.clip(panelShape), embeddedArtwork = session.embeddedArtwork)
        }
        Column(Modifier.fillMaxSize()) {
            // Top bar: tabs + Expand Focus Mode + Close
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PlayerTabPill("Плеер", tab == PlayerPanelTab.Player, "playerTabPlayer") { tab = PlayerPanelTab.Player }
                PlayerTabPill("Текст", tab == PlayerPanelTab.Lyrics, "playerTabLyrics") { tab = PlayerPanelTab.Lyrics }
                PlayerTabPill("Очередь", tab == PlayerPanelTab.Queue, "playerTabQueue") { tab = PlayerPanelTab.Queue }
                Spacer(Modifier.weight(1f))
                DesktopIconButton(
                    glyph = DesktopGlyph.Expand,
                    contentDescription = "На весь экран",
                    onClick = onExpandFocus,
                    size = 30.dp,
                    glyphSize = 15.dp,
                    tooltip = "На весь экран",
                    modifier = Modifier.testTag("playerExpandFocus"),
                )
                DesktopIconButton(
                    glyph = DesktopGlyph.Close,
                    contentDescription = "Свернуть",
                    onClick = onClose,
                    size = 30.dp,
                    glyphSize = 15.dp,
                    tooltip = "Закрыть панель",
                    modifier = Modifier.testTag("playerSideClose"),
                )
            }
            if (geometry.dividers) Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))

            when (tab) {
                PlayerPanelTab.Player -> {
                    Column(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        PlayerControlsBody(
                            session = session,
                            coverSize = 220.dp,
                            compact = true,
                            onOpenLyrics = { tab = PlayerPanelTab.Lyrics },
                        )
                    }
                }
                PlayerPanelTab.Lyrics -> {
                    val glassFill = if (geometry.glass) p.panel.copy(alpha = 0.76f) else p.panel
                    Box(
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(10.dp)
                            .workspaceSurface(RoundedCornerShape(16.dp), glassFill, outline = geometry.classic, elevated = false),
                    ) {
                        if (lyricsOverride != null) {
                            LyricsPanel(
                                state = lyricsOverride,
                                positionMs = 0L,
                                positionMsProvider = { session.status.positionMs },
                                onSeekTo = session::seekTo,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            LyricsWorkspaceHost(session, Modifier.fillMaxSize())
                        }
                    }
                }
                PlayerPanelTab.Queue -> {
                    QueueListContent(
                        session = session,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun PlayerTabPill(
    label: String,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    val shape = RoundedCornerShape(10.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(
                when {
                    selected -> p.selection
                    geometry.glass -> p.soft.copy(alpha = 0.45f)
                    else -> Color.Transparent
                },
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) p.accentInk else p.muted,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

/**
 * Desktop Focus Mode overlay: full-screen cached blurred cover backdrop with a centered 2-column
 * glass card (`widthIn(max = 1040.dp)`) — large cover & transport on the left, synced LRC lyrics
 * or queue on the right. Gracefully falls back to single-column `560.dp` on narrow windows.
 */
@Composable
internal fun FullMusicPlayer(
    session: MusicSession,
    initialShowLyrics: Boolean = false,
    lyricsOverride: LyricsLoadState? = null,
    onCollapse: () -> Unit,
) {
    val p = workspaceColors()
    val geometry = workspaceGeometry()
    var rightTab by remember { mutableStateOf(if (initialShowLyrics) PlayerPanelTab.Lyrics else PlayerPanelTab.Lyrics) }
    var narrowLyricsOpen by remember { mutableStateOf(initialShowLyrics) }
    var narrowQueueOpen by remember { mutableStateOf(false) }
    val artworkUrl = session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(session.title) {
        if (session.title.isBlank()) {
            narrowLyricsOpen = false
            narrowQueueOpen = false
            onCollapse()
        }
    }
    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .focusRequester(focusRequester)
            .focusable()
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                    onCollapse()
                    true
                } else false
            }
            .testTag("fullPlayer"),
    ) {
        val wideDesktop = maxWidth >= 880.dp
        val viewportHeight = maxHeight

        // Cached blurred cover backdrop (never solid black, never recomputed on positionMs ticks).
        BlurredPlayerBackdrop(
            artworkUrl = artworkUrl,
            alwaysBlurCover = true,
            modifier = Modifier.fillMaxSize(),
            embeddedArtwork = session.embeddedArtwork,
        )

        if (wideDesktop) {
            // Desktop 2-column Focus Mode (widthIn max 1040.dp).
            val cardShape = RoundedCornerShape(if (geometry.classic) 12.dp else 24.dp)
            val cardFill = when {
                geometry.glass -> p.panel.copy(alpha = 0.74f)
                geometry.tonal -> p.panel.copy(alpha = 0.94f)
                else -> p.panel.copy(alpha = 0.96f)
            }
            Box(
                Modifier
                    .fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(horizontal = 28.dp, vertical = 22.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    modifier = Modifier
                        .widthIn(max = 1040.dp)
                        .heightIn(max = 740.dp)
                        .fillMaxSize()
                        .workspaceSurface(cardShape, cardFill, outline = geometry.classic, elevated = true)
                        .padding(horizontal = 24.dp, vertical = 18.dp),
                ) {
                    // Header row
                    Row(
                        Modifier.fillMaxWidth().padding(bottom = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DesktopIconButton(
                            glyph = DesktopGlyph.Back,
                            contentDescription = "Свернуть",
                            onClick = onCollapse,
                            size = 36.dp,
                            glyphSize = 18.dp,
                            tooltip = "Закрыть фокус-режим (Esc)",
                            modifier = Modifier.testTag("playerCollapse"),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Плеер",
                            color = p.text,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Spacer(Modifier.weight(1f))
                        BgMediaChip(session)
                        Spacer(Modifier.width(10.dp))
                        PlayerTabPill("Текст", rightTab == PlayerPanelTab.Lyrics, "playerLyrics") {
                            rightTab = PlayerPanelTab.Lyrics
                        }
                        Spacer(Modifier.width(4.dp))
                        PlayerTabPill("Очередь ${session.queue.size}", rightTab == PlayerPanelTab.Queue, "playerQueue") {
                            rightTab = PlayerPanelTab.Queue
                        }
                    }

                    // 2-column body: Left = cover + transport, Right = Lyrics / Queue
                    Row(
                        Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(28.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(0.92f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            PlayerControlsBody(
                                session = session,
                                coverSize = if (viewportHeight >= 760.dp) 320.dp else 256.dp,
                                compact = false,
                                onOpenLyrics = { rightTab = PlayerPanelTab.Lyrics },
                                showLyricsButton = false,
                            )
                        }

                        val rightSurfaceFill = if (geometry.glass) p.surface.copy(alpha = 0.68f) else p.surface
                        Box(
                            modifier = Modifier
                                .weight(1.08f)
                                .fillMaxHeight()
                                .workspaceSurface(RoundedCornerShape(18.dp), rightSurfaceFill, outline = true, elevated = false)
                                .testTag("playerLyricsSheet"),
                        ) {
                            when (rightTab) {
                                PlayerPanelTab.Queue -> QueueListContent(
                                    session = session,
                                    modifier = Modifier.fillMaxSize().testTag("queuePanel"),
                                )
                                else -> {
                                    if (lyricsOverride != null) {
                                        LyricsPanel(
                                            state = lyricsOverride,
                                            positionMs = 0L,
                                            positionMsProvider = { session.status.positionMs },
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
                }
            }
        } else {
            // Narrow fallback (<= 880dp): centered 560dp single-column sheet.
            if (narrowLyricsOpen) {
                PlayerLyricsSheet(
                    session = session,
                    onBack = { narrowLyricsOpen = false },
                    onCollapse = onCollapse,
                    lyricsOverride = lyricsOverride,
                )
            } else if (narrowQueueOpen) {
                QueuePanel(session, onBack = { narrowQueueOpen = false }, onCollapse = onCollapse)
            } else {
                val cardShape = RoundedCornerShape(if (geometry.classic) 10.dp else 22.dp)
                val cardFill = if (geometry.glass) p.panel.copy(alpha = 0.78f) else p.panel
                Box(
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 560.dp)
                            .fillMaxWidth()
                            .workspaceSurface(cardShape, cardFill, outline = geometry.classic, elevated = true)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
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
                            Text("Плеер", color = p.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.weight(1f))
                            BgMediaChip(session)
                            Spacer(Modifier.width(4.dp))
                            TextButton(
                                onClick = { narrowQueueOpen = true },
                                enabled = session.queue.isNotEmpty(),
                                modifier = Modifier.testTag("playerQueue"),
                            ) {
                                Text("Очередь ${session.queue.size}", color = if (session.queue.isNotEmpty()) p.accentInk else p.muted)
                            }
                        }
                        Spacer(Modifier.height(10.dp))
                        PlayerControlsBody(
                            session = session,
                            coverSize = 260.dp,
                            compact = false,
                            onOpenLyrics = { narrowLyricsOpen = true },
                            showLyricsButton = true,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerControlsBody(
    session: MusicSession,
    coverSize: Dp,
    compact: Boolean,
    onOpenLyrics: () -> Unit,
    showLyricsButton: Boolean = true,
) {
    val p = workspaceColors()
    var dragFraction by remember(session.title, session.queueIndex) { mutableStateOf<Float?>(null) }
    val duration = session.status.durationMs.takeIf { it > 0L } ?: session.currentTrack?.durationMs ?: 0L
    val liveFraction = if (duration > 0L) (session.status.positionMs.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val displayedFraction = dragFraction ?: liveFraction
    val shownPosition = if (dragFraction != null) ((dragFraction ?: 0f) * duration).toLong() else session.status.positionMs
    val artworkUrl = session.artworkUrl?.takeIf { it.isNotBlank() } ?: session.currentTrack?.artworkUrl

    LaunchedEffect(session.seeking) {
        if (!session.seeking && dragFraction != null) dragFraction = null
    }

    Box(
        Modifier
            .size(coverSize)
            .shadow(14.dp, RoundedCornerShape(22.dp))
            .clip(RoundedCornerShape(22.dp))
            .testTag("playerCover"),
        contentAlignment = Alignment.Center,
    ) {
        TrackCover(artworkUrl, Modifier.fillMaxSize(), corner = 22.dp, symbolSize = if (compact) 48.sp else 64.sp,
            embeddedArtwork = session.embeddedArtwork)
    }
    Spacer(Modifier.height(if (compact) 12.dp else 16.dp))
    Text(
        session.title,
        color = p.text,
        fontSize = if (compact) 18.sp else 22.sp,
        lineHeight = if (compact) 22.sp else 27.sp,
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
        fontSize = if (compact) 13.sp else 14.sp,
        lineHeight = 18.sp,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().testTag("playerArtist"),
    )

    session.bgMixTransition?.let { transition ->
        val target = session.queue.firstOrNull { it.key == transition.targetKey }?.title ?: transition.targetKey
        Spacer(Modifier.height(8.dp))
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
            colors = SliderDefaults.colors(
                thumbColor = p.accent,
                activeTrackColor = p.accent,
                inactiveTrackColor = p.switchTrack,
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

    Spacer(Modifier.height(6.dp))
    Row(
        horizontalArrangement = Arrangement.spacedBy(if (compact) 12.dp else 20.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        DesktopIconButton(
            glyph = DesktopGlyph.Shuffle,
            contentDescription = "Перемешать",
            onClick = { session.toggleShuffle() },
            enabled = session.queue.size > 1,
            selected = session.shuffleEnabled,
            size = if (compact) 38.dp else 44.dp,
            glyphSize = if (compact) 18.dp else 20.dp,
            tooltip = "Перемешать",
            modifier = Modifier.testTag("playerShuffle"),
        )
        DesktopIconButton(
            glyph = DesktopGlyph.Previous,
            contentDescription = "Предыдущий трек",
            onClick = { session.previous() },
            enabled = session.hasPrevious,
            size = if (compact) 40.dp else 44.dp,
            glyphSize = if (compact) 20.dp else 22.dp,
            tooltip = "Предыдущий трек",
            modifier = Modifier.testTag("playerPrev"),
        )
        val playing = session.status.playing || session.status.starting
        val playLabel = if (playing) "Пауза" else "Воспроизвести"
        DesktopIconButton(
            glyph = if (playing) DesktopGlyph.Pause else DesktopGlyph.Play,
            contentDescription = playLabel,
            onClick = { session.toggle() },
            enabled = !session.busy,
            filled = true,
            size = if (compact) 54.dp else 64.dp,
            glyphSize = if (compact) 22.dp else 26.dp,
            tooltip = if (playing) "Пауза" else "Воспроизвести",
            shape = CircleShape,
            modifier = Modifier.testTag("playerPlayPause"),
        )
        DesktopIconButton(
            glyph = DesktopGlyph.Next,
            contentDescription = "Следующий трек",
            onClick = { session.next() },
            enabled = session.hasNext,
            size = if (compact) 40.dp else 44.dp,
            glyphSize = if (compact) 20.dp else 22.dp,
            tooltip = "Следующий трек",
            modifier = Modifier.testTag("playerNext"),
        )
        DesktopIconButton(
            glyph = if (session.repeatMode == PlaybackRepeatMode.One) DesktopGlyph.RepeatOne else DesktopGlyph.Repeat,
            contentDescription = "Повтор: ${session.repeatMode.name}",
            onClick = { session.toggleRepeat() },
            enabled = true,
            selected = session.repeatMode != PlaybackRepeatMode.Off,
            size = if (compact) 38.dp else 44.dp,
            glyphSize = if (compact) 18.dp else 20.dp,
            tooltip = "Повтор",
            modifier = Modifier.testTag("playerRepeat"),
        )
    }

    Spacer(Modifier.height(8.dp))
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button) { session.toggleLike() }
                .semantics { contentDescription = if (session.liked) "Убрать из избранного" else "В избранное" }
                .testTag("playerLike")
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DesktopGlyphIcon(
                glyph = DesktopGlyph.Heart,
                tint = if (session.liked) p.favorite else p.muted,
                modifier = Modifier.size(18.dp),
                strokeScale = 1f,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (session.liked) "В избранном" else "Мне нравится",
                color = if (session.liked) p.favorite else p.text,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
            )
        }
        if (showLyricsButton) {
            Spacer(Modifier.width(4.dp))
            TextButton(
                onClick = onOpenLyrics,
                modifier = Modifier.testTag("playerLyrics"),
            ) {
                Text("Текст", color = p.accentInk, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.weight(1f))
        if (compact) {
            BgMediaChip(session)
        } else if (session.supportsVolume) {
            VolumeControl(session, sliderWidth = 120.dp)
        }
    }
    if (compact && session.supportsVolume) {
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            VolumeControl(session, sliderWidth = 220.dp)
        }
    }
}

@Composable
private fun VolumeControl(session: MusicSession, sliderWidth: Dp) {
    val p = workspaceColors()
    Row(verticalAlignment = Alignment.CenterVertically) {
        DesktopGlyphIcon(
            glyph = if (session.volume <= 0.01f) DesktopGlyph.VolumeOff else DesktopGlyph.Volume,
            tint = p.muted,
            modifier = Modifier.size(18.dp).semantics { contentDescription = "Громкость" },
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
                inactiveTrackColor = p.switchTrack,
            ),
            modifier = Modifier.width(sliderWidth).testTag("playerVolume"),
        )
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
    val geometry = workspaceGeometry()
    Box(
        modifier = Modifier
            .fillMaxSize()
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
            val fill = if (geometry.glass) p.panel.copy(alpha = 0.78f) else p.panel
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .workspaceSurface(RoundedCornerShape(18.dp), fill, outline = true, elevated = false),
            ) {
                if (lyricsOverride != null) {
                    LyricsPanel(
                        state = lyricsOverride,
                        positionMs = 0L,
                        positionMsProvider = { session.status.positionMs },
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
private fun QueueListContent(
    session: MusicSession,
    modifier: Modifier = Modifier,
    onTrackPicked: (() -> Unit)? = null,
) {
    val p = workspaceColors()
    val ordered = session.order.mapNotNull { idx -> session.queue.getOrNull(idx)?.let { idx to it } }
    if (ordered.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text("Очередь пуста", color = p.muted, fontSize = 13.sp)
        }
        return
    }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        itemsIndexed(ordered, key = { pos, (idx, item) -> "${item.key}:$idx:$pos" }) { pos, (idx, track) ->
            val current = pos == session.orderPos
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (current) p.selection else Color.Transparent)
                    .clickable(enabled = !current) {
                        session.playAt(idx)
                        onTrackPicked?.invoke()
                    }
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .testTag("queueRow-$pos"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TrackCover(track.artworkUrl, Modifier.size(40.dp), corner = 8.dp, symbolSize = 14.sp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        track.title,
                        color = if (current) p.accentInk else p.text,
                        fontWeight = if (current) FontWeight.Bold else FontWeight.Medium,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        track.artist.ifBlank { "BeyGram" },
                        color = p.muted,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (current) {
                    Text("Сейчас", color = p.accentInk, fontSize = 11.sp, fontWeight = FontWeight.Bold)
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
            .background(p.background.copy(alpha = 0.92f))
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
            TextButton(onClick = onCollapse) {
                Text("Свернуть", color = p.accentInk)
            }
        }
        Divider(color = p.line)
        QueueListContent(session, Modifier.weight(1f).fillMaxWidth(), onTrackPicked = onBack)
    }
}
