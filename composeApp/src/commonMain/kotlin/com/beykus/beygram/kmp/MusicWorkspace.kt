package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import com.beykus.beygram.kmp.music.*
import com.beykus.beygram.kmp.ui.DesktopChromeSlots
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LocalAppearanceNightToggle
import com.beykus.beygram.kmp.ui.LocalDesktopChrome
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.*

/** One playable entry in the player queue. Provider rows may resolve their stream lazily when they become current. */
internal data class QueueTrack(
    val key: String = "",
    val title: String,
    val artist: String,
    val media: MusicMedia? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val bgMixEligible: Boolean = media is MusicMedia.Local,
    val resolve: (suspend () -> MusicMedia?)? = null,
) {
    suspend fun resolveMedia(): MusicMedia? = media ?: resolve?.invoke()
}

internal class MusicSession(
    private val deck: MusicDeck?,
    private val scope: CoroutineScope,
    private val beforePlayback: () -> Unit = {},
    private val onLikeChanged: ((QueueTrack, Boolean) -> Unit)? = null,
    private val bgMixEngine: BgMixEngine? = null,
) {
    var title by mutableStateOf("")
    var artist by mutableStateOf("")
    var artworkUrl by mutableStateOf<String?>(null)
    var status by mutableStateOf(DeckState(0,0,false))
    var busy by mutableStateOf(false)
    var advancing by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    var queue by mutableStateOf(emptyList<QueueTrack>())
        private set
    var queueIndex by mutableStateOf(-1)
        private set
    var order by mutableStateOf(emptyList<Int>())
        private set
    var orderPos by mutableStateOf(-1)
        private set
    var shuffleEnabled by mutableStateOf(false)
        private set
    var repeatMode by mutableStateOf(PlaybackRepeatMode.Off)
        private set
    var volume by mutableStateOf(1f)
        private set
    var seeking by mutableStateOf(false)
        private set
    var liked by mutableStateOf(false)
        private set
    var bgMixEnabled by mutableStateOf(true)
        private set
    var bgMixPreparing by mutableStateOf(false)
        private set
    var bgMixActive by mutableStateOf(false)
        private set
    var bgMixBlockReason by mutableStateOf(BgMixHandoverBlockReason.Disabled)
        private set
    var bgMixTransition by mutableStateOf<BgMixTransitionUi?>(null)
        private set

    private val likedKeys = mutableSetOf<String>()
    private var bgMixAttemptedKey: String? = null
    private var preparation: Job? = null
    private var generation = 0L

    val available get() = deck != null
    val streamSupported get() = deck?.supportsCatalogStreams == true
    val supportsSeek get() = deck?.supportsSeek == true
    val supportsVolume get() = deck?.supportsVolume == true
    val currentTrack: QueueTrack? get() = queue.getOrNull(queueIndex)
    val ended: Boolean
        get() = status.durationMs > 0L && !status.playing && !status.starting &&
            status.positionMs >= status.durationMs && !busy && error.isEmpty()
    val hasNext: Boolean
        get() {
            if (queue.size <= 1 || orderPos !in order.indices) return false
            if (shuffleEnabled || repeatMode == PlaybackRepeatMode.All) return true
            return orderPos < order.lastIndex
        }
    val hasPrevious: Boolean
        get() = currentTrack != null && (
            queue.size > 1 || status.positionMs > 0L || orderPos > 0 ||
                repeatMode != PlaybackRepeatMode.Off || shuffleEnabled
            )

    fun play(
        label: String,
        subtitle: String,
        media: MusicMedia,
        artworkUrl: String? = null,
        key: String = "single:$label\u0000$subtitle",
        durationMs: Long? = null,
        bgMixEligible: Boolean = media is MusicMedia.Local,
    ) {
        val track = QueueTrack(
            key = key,
            title = label,
            artist = subtitle,
            media = media,
            artworkUrl = artworkUrl,
            durationMs = durationMs,
            bgMixEligible = bgMixEligible,
        )
        playQueue(listOf(track), startIndex = 0)
    }

    fun playQueue(tracks: List<QueueTrack>, startIndex: Int = 0) {
        if (deck == null || busy || tracks.isEmpty()) return
        val normalized = tracks.mapIndexed { index, track ->
            if (track.key.isBlank()) track.copy(key = "q-$index-${track.title}") else track
        }
        val start = startIndex.coerceIn(normalized.indices)
        queue = normalized
        queueIndex = start
        order = if (shuffleEnabled) {
            listOf(start) + normalized.indices.filter { it != start }.shuffled()
        } else {
            normalized.indices.toList()
        }
        orderPos = 0
        beginTrack(normalized[start], autoplay = true)
    }

    private fun beginTrack(track: QueueTrack, autoplay: Boolean = true) {
        val output = deck ?: return
        if (busy) return
        val active = ++generation
        busy = true; advancing = false; error = ""; seeking = false
        title = track.title
        artist = track.artist
        artworkUrl = track.artworkUrl
        status = DeckState(0, 0, false)
        liked = track.key in likedKeys
        resetBgMixForTrack()
        preparation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val media = withTimeout(25_000) { track.resolveMedia() }
                    ?: throw IllegalStateException("No playable source")
                withTimeout(25_000) { output.load(media) }
                beforePlayback()
                if (autoplay) output.resume()
                status = output.snapshot()
                advancing = status.playing || status.starting
            } catch (_: TimeoutCancellationException) {
                output.clear(); error = "Audio preparation timed out. Try again."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                output.clear(); error = "Could not play this audio. Check the output device or choose a supported file."
            } finally {
                // If Stop cancelled a pending native load, retire its output before admitting a new load.
                if (generation != active) output.clear()
                busy = false
                if (generation == active) updateBgMixState()
            }
        }
    }

    fun tick() {
        if (busy || title.isBlank() || error.isNotEmpty()) return
        val wasAdvancing = advancing
        try {
            status = deck?.snapshot() ?: return
            advancing = status.playing || status.starting
        } catch (_: Exception) {
            advancing = false; deck?.clear(); status = DeckState(0, 0, false)
            error = "Audio output stopped."
            updateBgMixState()
            return
        }
        if (wasAdvancing && !status.playing && !status.starting && status.durationMs > 0L &&
            status.positionMs >= status.durationMs && !busy && error.isEmpty()
        ) {
            handleTrackEnded()
            return
        }
        updateBgMixState()
    }

    private fun handleTrackEnded() {
        val current = currentTrack ?: return
        if (queue.isEmpty()) return
        if (repeatMode == PlaybackRepeatMode.One) {
            beginTrack(current, autoplay = true)
            return
        }
        if (queue.size <= 1) {
            if (repeatMode == PlaybackRepeatMode.All) beginTrack(current, autoplay = true)
            return
        }
        val nextPos = when {
            orderPos in 0 until order.lastIndex -> orderPos + 1
            repeatMode == PlaybackRepeatMode.All -> 0
            else -> return
        }
        orderPos = nextPos
        val nextIndex = order.getOrNull(orderPos) ?: return
        queueIndex = nextIndex
        beginTrack(queue[nextIndex], autoplay = true)
    }

    fun next() {
        if (busy || queue.isEmpty()) return
        if (queue.size <= 1) {
            if (repeatMode != PlaybackRepeatMode.Off || ended) {
                currentTrack?.let { beginTrack(it, autoplay = true) }
            }
            return
        }
        var target = orderPos + 1
        if (target > order.lastIndex) {
            if (repeatMode == PlaybackRepeatMode.All || shuffleEnabled) {
                if (shuffleEnabled && repeatMode == PlaybackRepeatMode.Off) {
                    val current = queueIndex
                    order = listOf(current) + queue.indices.filter { it != current }.shuffled()
                    orderPos = 0
                    return
                }
                target = 0
            } else return
        }
        if (target !in order.indices || order[target] !in queue.indices) return
        orderPos = target
        queueIndex = order[target]
        beginTrack(queue[queueIndex], autoplay = true)
    }

    fun previous() {
        if (busy || queue.isEmpty()) return
        val current = currentTrack ?: return
        if (status.positionMs >= 3_000L) {
            if (supportsSeek) { seekTo(0L); return }
            beginTrack(current, autoplay = true); return
        }
        if (orderPos > 0) {
            orderPos -= 1
            queueIndex = order[orderPos]
            beginTrack(queue[queueIndex], autoplay = true)
            return
        }
        if (orderPos in order.indices && ((repeatMode == PlaybackRepeatMode.All && queue.size > 1) || shuffleEnabled)) {
            orderPos = order.lastIndex
            queueIndex = order[orderPos]
            beginTrack(queue[queueIndex], autoplay = true)
            return
        }
        if (status.positionMs > 0L) {
            if (supportsSeek) seekTo(0L) else beginTrack(current, autoplay = true)
        }
    }

    fun playAt(index: Int) {
        if (busy || index !in queue.indices) return
        val existingPos = order.indexOf(index)
        if (existingPos >= 0) {
            queueIndex = index
            orderPos = existingPos
        } else {
            order = order + index
            queueIndex = index
            orderPos = order.lastIndex
        }
        beginTrack(queue[index], autoplay = true)
    }

    fun toggle() {
        if (busy || error.isNotEmpty()) return
        try {
            val output = deck ?: return
            if (output.snapshot().playing) {
                output.pause()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.pause() } }
            } else {
                beforePlayback(); output.resume()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.play() } }
            }
            tick()
        } catch (_: Exception) {
            advancing = false; error = "Audio output is unavailable."
            deck?.clear(); status = DeckState(0, 0, false)
        }
    }

    fun seekTo(positionMs: Long) {
        val output = deck ?: return
        if (busy || !output.supportsSeek || title.isBlank() || error.isNotEmpty()) return
        val duration = status.durationMs
        val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        seeking = true
        val active = generation
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val ok = withTimeout(25_000) { output.seekTo(target) }
                if (generation == active) {
                    if (ok) {
                        status = output.snapshot()
                        advancing = status.playing || status.starting
                        if (bgMixActive) runCatching { bgMixEngine?.seekTo(target) }
                    } else {
                        error = "Seeking is not available for this audio."
                    }
                }
            } catch (_: TimeoutCancellationException) {
                if (generation == active) error = "Seeking timed out. Try again."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == active) error = "Could not seek this audio."
            } finally {
                if (generation == active) seeking = false
            }
        }
    }

    fun seekToFraction(fraction: Float) {
        val duration = status.durationMs.takeIf { it > 0L } ?: currentTrack?.durationMs ?: return
        if (duration > 0L) seekTo((fraction.coerceIn(0f, 1f) * duration).toLong())
    }

    fun toggleShuffle() {
        if (queue.isEmpty()) { shuffleEnabled = !shuffleEnabled; return }
        shuffleEnabled = !shuffleEnabled
        val current = queueIndex.coerceIn(queue.indices)
        if (shuffleEnabled) {
            order = listOf(current) + queue.indices.filter { it != current }.shuffled()
            orderPos = 0
        } else {
            order = queue.indices.toList()
            orderPos = current
        }
    }

    fun toggleRepeat() {
        repeatMode = repeatMode.next()
        updateBgMixState()
    }

    fun updateVolume(value: Float) {
        val clamped = value.coerceIn(0f, 1f)
        volume = clamped
        deck?.setVolume(clamped)
    }

    fun toggleLike() {
        val track = currentTrack ?: return
        if (title.isBlank()) return
        val nextValue = !liked
        liked = nextValue
        if (nextValue) likedKeys.add(track.key) else likedKeys.remove(track.key)
        onLikeChanged?.invoke(track, nextValue)
    }

    fun enableBgMix(enabled: Boolean) {
        bgMixEnabled = enabled
        if (!enabled) {
            bgMixPreparing = false
            bgMixActive = false
            bgMixTransition = null
            scope.launch { runCatching { bgMixEngine?.close() } }
        }
        updateBgMixState()
    }

    fun pauseForVoice() {
        if (busy) { stop(); return }
        if (title.isNotBlank() && error.isBlank()) {
            try {
                deck?.pause()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.pause() } }
                tick()
            } catch (_: Exception) {
                advancing = false; error = "Audio output is unavailable."
            }
        }
    }

    fun stop() {
        ++generation
        val running = preparation
        advancing = false; seeking = false; title = ""; artist = ""; artworkUrl = null
        status = DeckState(0, 0, false); error = ""
        queue = emptyList(); queueIndex = -1; order = emptyList(); orderPos = -1; liked = false
        bgMixPreparing = false; bgMixActive = false; bgMixTransition = null
        bgMixAttemptedKey = null; bgMixBlockReason = BgMixHandoverBlockReason.Disabled
        if (bgMixEngine != null) scope.launch { runCatching { bgMixEngine.close() } }
        if (running != null && !running.isCompleted) {
            busy = true
            running.cancel() // its finally runs on the owning dispatcher and opens the gate
        } else {
            deck?.clear(); busy = false
        }
    }

    private fun resetBgMixForTrack() {
        bgMixAttemptedKey = null
        bgMixPreparing = false
        bgMixActive = false
        bgMixTransition = null
        bgMixBlockReason = if (bgMixEnabled) BgMixHandoverBlockReason.Disabled else BgMixHandoverBlockReason.Disabled
    }

    private fun nextPlaybackTrack(): QueueTrack? {
        if (queue.size <= 1 || orderPos !in order.indices) return null
        val nextPos = when {
            orderPos < order.lastIndex -> orderPos + 1
            repeatMode == PlaybackRepeatMode.All -> 0
            else -> return null
        }
        return order.getOrNull(nextPos)?.let(queue::getOrNull)
    }

    private fun updateBgMixState() {
        val track = currentTrack
        val engine = bgMixEngine
        val remaining = if (status.durationMs > 4000L) status.durationMs - status.positionMs else null
        val reason = bgMixHandoverBlockReason(
            enabled = bgMixEnabled,
            nativeAvailable = engine != null,
            isMusic = title.isNotBlank(),
            systemPrivate = false,
            isCandidate = track?.bgMixEligible == true,
            isRetiring = false,
            isRejected = false,
            isAttemptsExhausted = false,
            playing = status.playing,
            intentPlaying = status.playing || status.starting,
            ended = ended,
            waitingForNetwork = false,
            hasDeferredSeek = seeking,
            speed = 1f,
            remainingMs = remaining,
            minRemainingMs = 2_000L,
            fileReady = track?.bgMixEligible == true,
        )
        bgMixBlockReason = reason
        if (engine != null && reason == BgMixHandoverBlockReason.Ready && !bgMixActive &&
            !bgMixPreparing && track != null && bgMixAttemptedKey != track.key
        ) {
            bgMixAttemptedKey = track.key
            bgMixPreparing = true
            val trackId = TrackId(Provider.TELEGRAM, track.key)
            val next = nextPlaybackTrack()?.takeIf { it.bgMixEligible }
            val active = generation
            scope.launch {
                try {
                    engine.prepare(trackId)
                    if (next != null) engine.enqueue(TrackId(Provider.TELEGRAM, next.key))
                    if (generation == active && currentTrack?.key == track.key) {
                        val progress = runCatching { engine.transitionProgress() }.getOrNull()
                        if (progress != null) {
                            bgMixTransition = BgMixTransitionUi(
                                fromNativeId = null,
                                fromKey = track.key,
                                targetKey = next?.key,
                                progress = progress.coerceIn(0f, 1f),
                                paused = !status.playing,
                            )
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (generation == active) bgMixPreparing = false
                }
            }
        }
    }
}

private fun clock(ms: Long): String { val sec=ms.coerceAtLeast(0)/1000; return (sec/60).toString()+":"+(sec%60).toString().padStart(2,'0') }

@Composable internal fun MusicFrame(
    sessionKey: Any?,
    openAppearance: (() -> Unit)? = null,
    openSettings: (() -> Unit)? = null,
    drawerProfile: DesktopDrawerProfile? = null,
    onOpenSaved: (() -> Unit)? = null,
    onOpenContacts: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c=androidx.compose.material3.MaterialTheme.colorScheme
    val base=if(c.background.luminance() < 0.5f) darkColors() else lightColors()
    MaterialTheme(colors=base.copy(primary=c.primary, onPrimary=c.onPrimary, secondary=c.primary,
        background=c.background, onBackground=c.onBackground,surface=c.surface,onSurface=c.onSurface)) {
        Surface(color=c.background, contentColor=c.onBackground) {
            MusicFrameContent(sessionKey,openAppearance,openSettings,drawerProfile,onOpenSaved,onOpenContacts,content)
        }
    }
}
@Composable private fun MusicFrameContent(
    sessionKey: Any?,
    openAppearance: (() -> Unit)?,
    openSettings: (() -> Unit)?,
    drawerProfile: DesktopDrawerProfile?,
    onOpenSaved: (() -> Unit)?,
    onOpenContacts: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val p=workspaceColors()
    val deck=rememberMusicDeck()
    val scope=rememberCoroutineScope()
    val arbiter=remember { ChatAudioArbiter() }
    val s=remember(deck,scope,arbiter) { MusicSession(deck,scope,arbiter::beforeMusic) }
    var music by remember(sessionKey) { mutableStateOf(false) }
    var playerExpanded by remember(sessionKey) { mutableStateOf(false) }
    var drawerOpen by remember(sessionKey) { mutableStateOf(false) }
    val nightToggle = LocalAppearanceNightToggle.current
    val darkTheme = p.background.luminance() < 0.5f
    DisposableEffect(s,sessionKey) { onDispose { s.stop() } }
    LaunchedEffect(s,s.advancing) { while(isActive && s.advancing) { delay(180); s.tick() } }
    LaunchedEffect(s.title) { if (s.title.isBlank()) playerExpanded = false }
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    fun showMusic(open:Boolean) { focus.clearFocus(force=true); music=open }
    val railTop: (@Composable () -> Unit)? = if (openSettings != null) {
        {
            // Top burger opens the compact 280dp navigation drawer (distinct from the bottom Settings gear).
            DesktopIconButton(
                glyph = DesktopGlyph.Menu,
                contentDescription = "Меню",
                onClick = { drawerOpen = !drawerOpen },
                selected = drawerOpen,
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Меню",
                modifier = Modifier.testTag("drawerTrigger"),
            )
        }
    } else null
    val railBottom: @Composable () -> Unit = {
        Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DesktopIconButton(
                glyph = DesktopGlyph.Music,
                contentDescription = "Музыка",
                onClick = { showMusic(!music) },
                selected = music,
                size = 36.dp,
                glyphSize = 18.dp,
                tooltip = "Музыка",
            )
            if (openAppearance != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Appearance,
                    contentDescription = "Оформление",
                    onClick = openAppearance,
                    size = 36.dp,
                    glyphSize = 18.dp,
                    tooltip = "Оформление",
                )
            }
            if (openSettings != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Settings,
                    contentDescription = "Настройки",
                    onClick = openSettings,
                    size = 36.dp,
                    glyphSize = 18.dp,
                    tooltip = "Настройки",
                )
            }
        }
    }
    val chatTopPlayer: (@Composable () -> Unit)? = if (s.title.isNotBlank()) {
        { MiniMusicPlayer(s, onExpand = { playerExpanded = true }) }
    } else null
    val desktopSlots = DesktopChromeSlots(
        railTop = railTop,
        railBottom = railBottom,
        chatTopPlayer = chatTopPlayer,
    )
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
            // Keep chat and its unsent draft composed while the music screen overlays it.
            Box(Modifier.fillMaxSize().layout { measurable,constraints ->
                val child=measurable.measure(constraints)
                layout(child.width,child.height) { if(!music) child.place(0,0) }
            }) {
                CompositionLocalProvider(
                    LocalDesktopChrome provides desktopSlots,
                    LocalChatPlaybackActive provides !music,
                    LocalPauseMusicForVoice provides s::pauseForVoice,
                    LocalChatAudioArbiter provides arbiter,
                    content = content,
                )
            }
            if (music) {
                Column(Modifier.fillMaxSize().background(p.background)) {
                    Row(
                        Modifier.fillMaxWidth().height(44.dp).background(p.panel).padding(horizontal = 6.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        DesktopIconButton(
                            glyph = DesktopGlyph.Back,
                            contentDescription = "Назад к BeyGram",
                            onClick = { showMusic(false) },
                            size = 36.dp,
                            glyphSize = 18.dp,
                            tooltip = "Назад к чатам",
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Музыка", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
                    Box(Modifier.fillMaxSize()) { MusicLibrary(s) }
                }
            }
        }
        DesktopSideDrawer(
            open = drawerOpen,
            profile = drawerProfile ?: DesktopDrawerProfile(name = "BeyGram"),
            darkTheme = darkTheme,
            onNightThemeChange = { nightToggle?.invoke() },
            onSaved = {
                drawerOpen = false
                onOpenSaved?.invoke()
            },
            onContacts = {
                drawerOpen = false
                onOpenContacts?.invoke()
            },
            onMusic = {
                drawerOpen = false
                showMusic(true)
            },
            onAppearance = openAppearance?.let { open ->
                {
                    drawerOpen = false
                    open()
                }
            },
            onSettings = openSettings?.let { open ->
                {
                    drawerOpen = false
                    open()
                }
            },
            onDismiss = { drawerOpen = false },
        )
        if (playerExpanded && s.title.isNotBlank()) {
            FullMusicPlayer(s, onCollapse = { playerExpanded = false })
        }
    }
}
@Composable private fun MusicLibrary(s: MusicSession) {
    val p = workspaceColors()
    val picker = rememberAudioPicker { name, source -> s.play(name, "Your library", source) }
    val dark = MaterialTheme.colors.background.luminance() < 0.5f
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 340.dp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Surface(
                shape = RoundedCornerShape(24.dp),
                elevation = if (dark) 0.dp else 4.dp,
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF231D38))
                        .padding(20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "ОРИГИНАЛ BEYGRAM",
                            color = Color(0xffd2c4ff),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                        )
                        Text(
                            "Afterglow",
                            color = Color.White,
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        Text(
                            "Двенадцатисекундный оригинальный сигнал. Аккаунт и подключение не нужны.",
                            color = Color.White.copy(alpha = 0.86f),
                            style = MaterialTheme.typography.body2,
                        )
                        Spacer(Modifier.height(6.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = s.available && !s.busy,
                                onClick = { s.play("Afterglow", "BeyGram Originals", MusicMedia.Demo) },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    backgroundColor = Color(0xff8e7bff),
                                    contentColor = Color.White,
                                ),
                            ) {
                                Text("Включить Afterglow", fontWeight = FontWeight.SemiBold)
                            }
                            if (picker != null) {
                                OutlinedButton(
                                    enabled = !s.busy,
                                    onClick = picker,
                                    shape = CircleShape,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        backgroundColor = Color.White.copy(alpha = 0.12f),
                                        contentColor = Color.White,
                                    ),
                                ) {
                                    Text("Локальный файл", fontWeight = FontWeight.Medium)
                                }
                            }
                        }
                    }
                    if (wide) {
                        MusicVinylCollage()
                    }
                }
            }
            if (!s.available) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colors.surface,
                    modifier = Modifier.fillMaxWidth().border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(16.dp)),
                ) {
                    Text(
                        "Воспроизведение аудио на этой платформе пока недоступно.",
                        modifier = Modifier.padding(14.dp),
                        color = p.text,
                    )
                }
            }
            if (s.error.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colors.error.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(s.error, color = MaterialTheme.colors.error, modifier = Modifier.padding(14.dp))
                }
            }
            MusicCatalogPanel(s)
        }
    }
}

@Composable
private fun MusicVinylCollage() {
    Box(Modifier.size(width = 104.dp, height = 104.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(82.dp)
                .offset(x = 12.dp, y = (-6).dp)
                .clip(CircleShape)
                .background(Color(0xff191529))
                .border(1.5.dp, Color.White.copy(alpha = 0.18f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(22.dp).clip(CircleShape).background(Color(0xff6b59b5)))
        }
        Box(
            Modifier
                .size(72.dp)
                .offset(x = (-8).dp, y = 6.dp)
                .rotate(-8f)
                .shadow(6.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xff4a3b86))
                .border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(16.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text("♫", color = Color.White, fontSize = 26.sp, fontWeight = FontWeight.Bold)
        }
    }
}
