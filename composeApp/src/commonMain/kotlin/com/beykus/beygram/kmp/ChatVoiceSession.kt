package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import com.beykus.beygram.kmp.ui.*

internal const val VOICE_LIMIT = 2 * 1024 * 1024
internal const val VOICE_MAX_SECONDS = 120
internal data class VoiceSnapshot(val positionMs: Long, val durationMs: Long, val playing: Boolean, val starting: Boolean = false)
internal interface ChatVoicePlayer {
    suspend fun load(bytes: ByteArray)
    fun resume(): Boolean
    fun pause()
    fun snapshot(): VoiceSnapshot
    fun clear()
}
@Composable internal expect fun rememberChatVoicePlayer(): ChatVoicePlayer?
internal val LocalChatPlaybackActive = staticCompositionLocalOf { true }
internal val LocalPauseMusicForVoice = staticCompositionLocalOf<() -> Unit> { {} }

@Composable
internal fun ChatVoiceScope(gateway: Telegram, chat: Long?, content: @Composable () -> Unit) {
    val gatewayWithMedia = gateway as? ChatMediaGateway
    val enabled = LocalChatPlaybackActive.current
    val pauseMusic = LocalPauseMusicForVoice.current
    val controls = if (gatewayWithMedia == null || chat == null || !enabled) null else key(gateway, chat) {
        val player = rememberChatVoicePlayer()
        if (player == null) return@key null
        val scope = rememberCoroutineScope()
        val session = remember(player) { VoiceSession(player, scope, gatewayWithMedia) }
        DisposableEffect(session) { onDispose { session.stop() } }
        LaunchedEffect(session, session.state.playing) {
            while (session.state.playing) { delay(120); session.tick() }
        }
        UiVoiceControls(session.active, session.state) { ref ->
            if (ref.chat == chat && ref.message != null) {
                val model = ChatMediaRef(ref.chat, ref.file, ChatMediaKind.Voice, ref.bytes,
                    ref.width, ref.height, ref.allowed, ref.message, ref.revision)
                session.toggle(ref, model, pauseMusic)
            }
        }
    }
    CompositionLocalProvider(LocalChatVoiceControls provides controls, content = content)
}

private class VoiceSession(private val deck: ChatVoicePlayer, private val scope: CoroutineScope,
    private val gateway: ChatMediaGateway) {
    var active by mutableStateOf<UiMediaRef?>(null)
        private set
    var state by mutableStateOf(UiVoiceState())
        private set
    private var transfer: Job? = null
    private var generation = 0L
    private var loaded = false

    fun toggle(ref: UiMediaRef, model: ChatMediaRef, pauseMusic: () -> Unit) {
        if (ref == active && state.loading) { stop(); return }
        if (ref == active && loaded) {
            try {
                if (state.playing) { deck.pause(); state = state.copy(playing = false); tick() }
                else { pauseMusic(); check(deck.resume()); update() }
            } catch (_: Exception) { fail() }
            return
        }
        val old = transfer
        stop()
        val token = generation
        active = ref
        state = UiVoiceState(loading = true)
        transfer = scope.launch {
            old?.join()
            if (token != generation) return@launch
            try {
                var ready = false
                gateway.transferMedia(model).takeWhile { update ->
                    if (token != generation) return@takeWhile false
                    when (update) {
                        is ChatMediaTransfer.Downloading -> true
                        is ChatMediaTransfer.Cached -> {
                            if (!ready) {
                                val audio = checkNotNull(update.voiceBytes)
                                require(audio.size in 1..VOICE_LIMIT)
                                withTimeout(15_000) { deck.load(audio) }
                                ensureActive()
                                if (token != generation) return@takeWhile false
                                pauseMusic()
                                check(deck.resume())
                                ready = true
                                loaded = true
                                update()
                            }
                            true // Observe access loss as long as the note can still play.
                        }
                        else -> { fail(); false }
                    }
                }.collect()
            } catch (e: TimeoutCancellationException) { if (token == generation) fail() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (token == generation) fail() }
            finally {
                if (token == generation && !loaded) deck.clear()
            }
        }
    }

    private fun update() {
        val sample = deck.snapshot()
        state = UiVoiceState(playing = sample.playing || sample.starting,
            positionMs = sample.positionMs, durationMs = sample.durationMs)
    }
    fun tick() { if (loaded) try { update() } catch (_: Exception) { fail() } }
    private fun fail() { loaded = false; deck.clear(); state = UiVoiceState(error = true) }
    fun stop() {
        generation++
        val previous = transfer
        transfer = null
        previous?.cancel()
        loaded = false
        deck.clear()
        active = null
        state = UiVoiceState()
    }
}
