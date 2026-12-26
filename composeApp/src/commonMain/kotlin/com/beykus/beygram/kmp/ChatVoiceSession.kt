package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.beykus.beygram.kmp.ui.*
import com.beykus.beygram.kmp.ui.videonotes.LocalVideoNotePlaybackCoordinator
import com.beykus.beygram.kmp.ui.videonotes.VideoNotePlaybackCoordinator

internal const val VOICE_LIMIT = 2 * 1024 * 1024
internal const val VOICE_MAX_SECONDS = 120
internal data class VoiceSnapshot(
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val starting: Boolean = false,
    val ended: Boolean = false,
)
internal interface ChatVoicePlayer {
    suspend fun load(bytes: ByteArray)
    fun resume(): Boolean
    fun pause()
    fun snapshot(): VoiceSnapshot
    fun clear()
    fun onForegroundLost(callback: (() -> Unit)?) {}
    /** True only when the platform can actually change playback speed (no fake UI speed chip). */
    val supportsSpeed: Boolean get() = false
    fun setSpeed(speed: Float): Boolean = false
}
@Composable internal expect fun rememberChatVoicePlayer(): ChatVoicePlayer?
internal val LocalChatPlaybackActive = staticCompositionLocalOf { true }
internal val LocalPauseMusicForVoice = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalResumeMusicAfterVoice = staticCompositionLocalOf<() -> Unit> { {} }
internal val LocalChatAudioArbiter = staticCompositionLocalOf<ChatAudioArbiter?> { null }
internal val LocalChatMediaBarSlot = compositionLocalOf<(@Composable () -> Unit)?> { null }

/** Called on the composition dispatcher. A superseded chat cannot unregister the new one. */
internal class ChatAudioArbiter {
    private var voice: Pair<Any, () -> Unit>? = null
    fun attach(owner: Any, onMusicStarts: () -> Unit) { voice = owner to onMusicStarts }
    fun detach(owner: Any) { if (voice?.first === owner) voice = null }
    fun beforeMusic() { voice?.second?.invoke() }
}

@Composable
internal fun ChatVoiceScope(
    gateway: Telegram,
    chat: Long?,
    chatTitle: String = "",
    onJumpToMessage: (Long) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val media = gateway as? ChatMediaGateway
    val pauseMusic by rememberUpdatedState(LocalPauseMusicForVoice.current)
    val resumeMusic by rememberUpdatedState(LocalResumeMusicAfterVoice.current)
    val currentOnJumpToMessage by rememberUpdatedState(onJumpToMessage)
    val arbiter = LocalChatAudioArbiter.current
    val chatPlaybackActive = LocalChatPlaybackActive.current
    // The voice session lives above direct chat A→B switches, but leaving the
    // chat workspace altogether must cancel pending loads and release its deck.
    val player = if (media == null) null else rememberChatVoicePlayer()
    val scope = rememberCoroutineScope()
    var playbackSpeed by remember(gateway) { mutableStateOf(1f) }
    val session = if (player == null || media == null) null else {
        val s = remember(player, media, scope) {
            VoiceSession(player, scope, media, onReleaseFocus = { resumeMusic() })
        }
        DisposableEffect(s, player, arbiter) {
            player.onForegroundLost(s::stop)
            onDispose { player.onForegroundLost(null); s.stop() }
        }
        LaunchedEffect(s, s.state.playing, s.state.loading) {
            while (s.state.playing || s.state.loading) { delay(120); s.tick() }
        }
        s
    }
    val currentSession by rememberUpdatedState(session)
    val video = remember(gateway) {
        VideoNotePlaybackCoordinator(
            acquireAudio = { currentSession?.stopForMusic(); pauseMusic() },
            releaseAudio = { resumeMusic() },
        )
    }
    DisposableEffect(video, arbiter) {
        arbiter?.attach(video) { currentSession?.stopForMusic(); video.close(releaseFocus = false) }
        onDispose { arbiter?.detach(video); video.close() }
    }
    ChatPlaybackRouteLifetime(session, video, chat, chatPlaybackActive)
    val pauseForVoice: () -> Unit = { video.close(releaseFocus = false); pauseMusic() }
    val controls = session?.let { s ->
        UiVoiceControls(s.active, s.state) { ref ->
            if (ref.chat == chat && ref.message != null) {
                video.cancelPending()
                val model = ChatMediaRef(ref.chat, ref.file, ChatMediaKind.Voice, ref.bytes,
                    ref.width, ref.height, ref.allowed, ref.message, ref.revision)
                s.toggle(ref, model, pauseForVoice)
            }
        }
    }
    val activeVoice = session?.active
    val activeVideo = video.active
    val mediaBarSlot: (@Composable () -> Unit)? = if (activeVideo != null && activeVideo.ref.chat == chat && activeVideo.ref.message != null) {
        {
            SlimChatMediaBar(
                state = UiChatMediaBarState(
                    messageId = activeVideo.ref.message!!,
                    senderName = chatTitle.ifBlank { "Чат" },
                    kind = ChatMediaBarKind.VideoNote,
                    playing = activeVideo.playing,
                    positionMs = activeVideo.positionMs,
                    durationMs = activeVideo.durationMs,
                ),
                showSpeed = false,
                onTogglePlay = video::toggle,
                onCycleSpeed = {},
                onJumpToMessage = { messageId -> currentOnJumpToMessage(messageId) },
                onClose = { video.close() },
            )
        }
    } else if (session != null && activeVoice != null && activeVoice.message != null) {
        {
            SlimChatMediaBar(
                state = UiChatMediaBarState(
                    messageId = activeVoice.message!!,
                    senderName = chatTitle.ifBlank { "Чат" },
                    kind = ChatMediaBarKind.Voice,
                    playing = session.state.playing,
                    positionMs = session.state.positionMs,
                    durationMs = session.state.durationMs,
                    speed = playbackSpeed,
                ),
                showSpeed = session.supportsSpeed,
                onTogglePlay = {
                    video.cancelPending()
                    val model = ChatMediaRef(
                        activeVoice.chat, activeVoice.file, ChatMediaKind.Voice, activeVoice.bytes,
                        activeVoice.width, activeVoice.height, activeVoice.allowed, activeVoice.message, activeVoice.revision,
                    )
                    session.toggle(activeVoice, model, pauseForVoice)
                },
                onCycleSpeed = {
                    if (session.supportsSpeed) {
                        val next = when {
                            playbackSpeed < 1.4f -> 1.5f
                            playbackSpeed < 1.9f -> 2f
                            else -> 1f
                        }
                        if (session.setSpeed(next)) playbackSpeed = next
                    }
                },
                onJumpToMessage = { messageId -> currentOnJumpToMessage(messageId) },
                onClose = { session.stop() },
            )
        }
    } else null
    CompositionLocalProvider(
        LocalChatVoiceControls provides controls,
        LocalVideoNotePlaybackCoordinator provides video,
        LocalChatMediaBarSlot provides mediaBarSlot,
        content = content,
    )
}

/**
 * The route can be hidden without disposing ChatVoiceScope (mobile back to chat
 * list or music overlay). Dispose the open-route effect synchronously when the
 * last chat closes, not on a direct non-null chat switch. Cancelling both owners
 * also prevents an in-flight download from starting playback after the route left.
 */
@Composable
internal fun ChatPlaybackRouteLifetime(
    session: VoiceSession?,
    video: VideoNotePlaybackCoordinator,
    chat: Long?,
    workspaceVisible: Boolean,
) {
    val routeOpen = chat != null && workspaceVisible
    DisposableEffect(session, video, routeOpen) {
        onDispose {
            if (routeOpen) {
                video.close()
                session?.stop()
            }
        }
    }
}

internal class VoiceSession(
    private val deck: ChatVoicePlayer,
    private val scope: CoroutineScope,
    private val gateway: ChatMediaGateway,
    private val onReleaseFocus: () -> Unit = {},
) {
    var active by mutableStateOf<UiMediaRef?>(null)
        private set
    var state by mutableStateOf(UiVoiceState())
        private set
    val supportsSpeed: Boolean get() = deck.supportsSpeed

    fun setSpeed(speed: Float): Boolean = if (deck.supportsSpeed) deck.setSpeed(speed) else false

    private var transfer: Job? = null
    private var checking: Job? = null
    private var mark: Job? = null
    private var generation = 0L
    private var loaded = false
    private var announced = false
    private var currentRef: ChatMediaRef? = null

    fun toggle(ref: UiMediaRef, model: ChatMediaRef, pauseMusic: () -> Unit) {
        if (ref == active && state.loading) { stop(); return }
        if (ref == active && loaded) {
            if (state.playing) {
                try { deck.pause(); update(); onReleaseFocus() } catch (_: Exception) { fail() }
            } else {
                val token = generation
                state = state.copy(loading = true)
                checking = scope.launch { guarded(token) { resumeIfAuthorized(model, token, pauseMusic) } }
            }
            return
        }
        val old = transfer
        // Switching note A→B must not release audio focus, otherwise background music flashes on
        // while B is downloading.
        stopInternal(releaseFocus = false)
        val token = generation
        currentRef = model
        active = ref
        state = UiVoiceState(loading = true)
        transfer = scope.launch {
            old?.join()
            guarded(token) {
                var ready = false
                gateway.transferMedia(model).collectLatest { result ->
                    if (token != generation) return@collectLatest
                    when (result) {
                        is ChatMediaTransfer.Downloading -> Unit
                        is ChatMediaTransfer.Cached -> if (!ready) {
                            val audio = checkNotNull(result.voiceBytes)
                            require(audio.size in 1..VOICE_LIMIT)
                            withTimeout(15_000) { deck.load(audio) }
                            loaded = true
                            resumeIfAuthorized(model, token, pauseMusic)
                            ready = true
                        }
                        else -> fail()
                    }
                }
                // A finite/closed stream provides no ongoing permission to play this note.
                if (token == generation) fail()
            }
        }
    }

    private suspend fun resumeIfAuthorized(ref: ChatMediaRef, token: Long, pauseMusic: () -> Unit) {
        check(withTimeout(10_000) { gateway.validateVoice(ref) })
        currentCoroutineContext().ensureActive()
        if (token == generation && loaded) {
            check(gateway.voiceStillAllowed(ref))
            pauseMusic()
            check(deck.resume())
            update()
        }
    }
    private suspend fun guarded(token: Long, action: suspend () -> Unit) {
        try { action() }
        catch (_: TimeoutCancellationException) { if (token == generation) fail() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (token == generation) fail() }
    }
    private fun update() {
        val ref = checkNotNull(currentRef)
        if (!gateway.voiceStillAllowed(ref)) { fail(); return }
        val wasPlaying = state.playing
        val sample = deck.snapshot()
        val nowPlaying = sample.playing || sample.starting
        state = UiVoiceState(playing = nowPlaying,
            positionMs = sample.positionMs, durationMs = sample.durationMs)
        val naturalEnd = sample.ended ||
            (sample.durationMs > 0L && sample.positionMs >= sample.durationMs - 50L && !nowPlaying && wasPlaying)
        if (wasPlaying && !nowPlaying && naturalEnd) {
            onReleaseFocus()
            stopInternal(releaseFocus = false)
            return
        }
        if (sample.playing && sample.positionMs > 0 && !announced) {
            announced = true
            mark = scope.launch {
                try { withTimeout(10_000) { gateway.reportVoiceStarted(ref) } }
                catch (_: TimeoutCancellationException) { /* No automatic replay of a listened mark. */ }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* A failed receipt cannot justify another side-effect. */ }
            }
        }
    }
    fun tick() { if (loaded) try { update() } catch (_: Exception) { fail() } }
    private fun fail() {
        generation++
        loaded = false; checking?.cancel(); mark?.cancel(); transfer?.cancel(); deck.clear()
        state = UiVoiceState(error = true)
        onReleaseFocus()
    }
    fun stopForMusic() {
        stopInternal(releaseFocus = false)
    }
    fun stop() {
        stopInternal(releaseFocus = true)
    }
    private fun stopInternal(releaseFocus: Boolean) {
        val hadActive = active != null || loaded || state.playing
        generation++
        transfer?.cancel(); transfer = null
        checking?.cancel(); checking = null
        mark?.cancel(); mark = null
        loaded = false; announced = false; currentRef = null
        deck.clear()
        active = null
        state = UiVoiceState()
        if (releaseFocus && hadActive) onReleaseFocus()
    }
}
