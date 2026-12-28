package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.luminance
import com.beykus.beygram.kmp.music.*
import com.beykus.beygram.kmp.ui.DesktopChromeSlots
import com.beykus.beygram.kmp.ui.desktopTwoPane
import com.beykus.beygram.kmp.ui.desktopSidePanelFits
import com.beykus.beygram.kmp.ui.DesktopGlyph
import com.beykus.beygram.kmp.ui.DesktopGlyphIcon
import com.beykus.beygram.kmp.ui.workspaceGeometry
import com.beykus.beygram.kmp.ui.DesktopIconButton
import com.beykus.beygram.kmp.ui.LocalAppearanceNightToggle
import com.beykus.beygram.kmp.ui.stickers.LocalChatPlaybackActiveUi
import com.beykus.beygram.kmp.ui.LocalDesktopChrome
import com.beykus.beygram.kmp.ui.LocalTelegramMusicAction
import com.beykus.beygram.kmp.ui.WorkspaceChrome
import com.beykus.beygram.kmp.ui.workspaceChrome
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.WithCompactWarmWorkspace
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One playable entry in the player queue. Provider rows may resolve their stream lazily when they become current. */
internal data class QueueTrack(
    val key: String = "",
    val title: String,
    val artist: String,
    val media: MusicMedia? = null,
    val artworkUrl: String? = null,
    val durationMs: Long? = null,
    val bgMixEligible: Boolean = media is MusicMedia.Local,
    val previewOnly: Boolean = false,
    val resolve: (suspend () -> MusicMedia?)? = null,
    // Set only by real provider mappings; a local file or a key prefix proves no privacy scope.
    val catalogProvider: Provider? = null,
    val catalogVisibility: CatalogVisibility = CatalogVisibility.UNKNOWN,
    val catalogTrackId: String? = null,
    val telegramMusic: TelegramMusicTrack? = null,
) {
    suspend fun resolveMedia(forceFresh: Boolean = false): MusicMedia? =
        if (forceFresh && catalogProvider == Provider.SOUNDCLOUD) resolve?.invoke()
        else if (forceFresh) (resolve?.invoke() ?: media) else (media ?: resolve?.invoke())
}

/** Captured by an actionable menu; an old owner/source/order can never edit a replacement queue. */
internal data class SoundCloudNextIntent(
    val owner: Any,
    val generation: Long,
    val queueRevision: Long,
    val trackId: String,
)

internal class MusicSession(
    private val deck: MusicDeck?,
    private val scope: CoroutineScope,
    private val beforePlayback: () -> Unit = {},
    private val onLikeChanged: ((QueueTrack, Boolean) -> Unit)? = null,
    private val bgMixEngine: BgMixEngine? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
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
    private var seekJob: Job? = null
    private var generation = 0L
    private var telegramRecentSeekRevision by mutableLongStateOf(0L)
    private val soundCloudQueueOwner = Any()
    private var queueRevision by mutableLongStateOf(0L)
    private var handledEndGeneration = -1L
    private var reconnectAttempts = 0
    private var lastKnownPositionMs = 0L
    private var lastKnownDurationMs = 0L
    private var resumeAfterVoiceFlag = false
    private var pausePendingForVoice = false
    private var retiringFromStop = false
    private var dormantTelegramRestore by mutableStateOf(false)
    internal val telegramRestoreDormant get() = dormantTelegramRestore
    internal val telegramResumeWritable get() = !dormantTelegramRestore && (currentTrack?.telegramMusic == null || preparedTelegram != null)
    private var preparedTelegram by mutableStateOf<TelegramMusicTrack?>(null)
    private var artworkJob: Job? = null
    private val artworkReadLock = Mutex() // at most one local decode per session, including cancelling a native decoder
    private data class CurrentArtwork(val generation: Long, val track: QueueTrack, val bitmap: ImageBitmap)
    private var localArtwork by mutableStateOf<CurrentArtwork?>(null)

    /** No persistent or cross-account bitmap cache; every read is tied to one prepared occurrence. */
    internal val embeddedArtwork: ImageBitmap?
        get() {
            val cover = localArtwork ?: return null
            val telegram = cover.track.telegramMusic
            return cover.bitmap.takeIf { cover.generation == generation && currentTrack === cover.track &&
                !dormantTelegramRestore && error.isEmpty() &&
                (telegram == null || (preparedTelegram === telegram && telegram.allowed())) }
        }

    private fun clearEmbeddedArtwork() {
        artworkJob?.cancel()
        artworkJob = null
        localArtwork = null
    }

    private fun loadEmbeddedArtwork(media: MusicMedia, track: QueueTrack, active: Long) {
        val source = (media as? MusicMedia.Local)?.artworkSource ?: return
        if (!track.artworkUrl.isNullOrBlank()) return
        // The IO task runs after the exact current deck has been prepared. Cancellation
        // handles next/stop; the capability additionally checks the live native grant.
        artworkJob = scope.launch {
            val image = try {
                withContext(ioDispatcher) {
                    artworkReadLock.withLock {
                        if (track.telegramMusic?.allowed() == false) null else source.load()
                    }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) { null }
            if (generation == active && currentTrack === track && !dormantTelegramRestore && error.isEmpty() &&
                enforceTelegramMusicAuthority() && image != null) {
                val telegram = track.telegramMusic
                if (telegram == null || (preparedTelegram === telegram && telegram.allowed()))
                    localArtwork = CurrentArtwork(active, track, image)
            }
        }
    }
    private var pendingQueue: Pair<List<QueueTrack>, Int>? = null
    private var lastEofPositionMs: Long? = null
    var pausedExternally by mutableStateOf(false)
        private set
    val playbackGeneration: Long get() = generation
    internal fun telegramPersistenceStamp() = TelegramMusicPersistenceStamp(generation,queueRevision,queueIndex,
        currentTrack?.key,currentTrack?.telegramMusic?.origin)

    /** Sample the real prepared native deck state; dormant resume metadata is not a listen. */
    internal fun telegramRecentSample(): TelegramRecentSample? {
        val track = currentTrack?.telegramMusic ?: return null
        if (preparedTelegram !== track || dormantTelegramRestore || busy || error.isNotEmpty() || !track.allowed()) return null
        val duration = status.durationMs.takeIf { it > 0L } ?: track.durationMs ?: 0L
        return TelegramRecentSample(track,generation,telegramRecentSeekRevision,status.positionMs,duration,
            status.playing && !status.starting,seeking)
    }

    // Owned by the persistent player, not a catalog panel. The runtime transport
    // lives equally long; the per-device token store is retained across remounts.
    // SoundCloud playback resolver and its rate-limit gate survive catalog
    // panel remounts; queued callbacks retain the same owner/transport.
    private var soundCloudOwner: Pair<MusicTransport,SoundCloudClient>? = null
    private val standaloneSoundCloudTransport by lazy {
        newMusicHttpEngine()?.let(::MusicTransport)?.also { transport ->
            scope.coroutineContext[Job]?.invokeOnCompletion { transport.close() }
        }
    }
    fun soundCloudFallbackTransport(): MusicTransport? = standaloneSoundCloudTransport
    fun soundCloudClient(transport: MusicTransport): SoundCloudClient {
        soundCloudOwner?.let { if (it.first === transport) return it.second }
        return SoundCloudClient(transport).also { soundCloudOwner = transport to it }
    }

    private var yandexOwner: YandexMusicController? = null
    private val standaloneYandexTransport by lazy {
        newMusicHttpEngine()?.let(::MusicTransport)?.also { transport ->
            scope.coroutineContext[Job]?.invokeOnCompletion { transport.close() }
        }
    }
    fun yandexFallbackTransport(): MusicTransport? = standaloneYandexTransport

    fun yandexController(transport: MusicTransport,config: YandexMusicConfig,store: YandexTokensStore): YandexMusicController {
        yandexOwner?.let {
            check(it.transport === transport && it.config == config) { "Yandex runtime changed within one music session" }
            return it
        }
        return YandexMusicController(transport,config,store,scope,onLogout=::stopYandexPlayback).also { yandexOwner = it }
    }

    /** Called on this session's owner dispatcher, inside OAuth revocation. */
    internal fun stopYandexPlayback() {
        // A pending Yandex queue must not be resurrected after the prior deck
        // retires. Do not clear an unrelated provider's currently active queue.
        val pending = pendingQueue
        if (pending != null && pending.first.getOrNull(pending.second)?.catalogProvider == Provider.YANDEX) pendingQueue = null
        if (currentTrack?.catalogProvider == Provider.YANDEX) stop()
    }

    val available get() = deck != null
    val bgMixAvailable: Boolean get() = bgMixEngine != null
    val streamSupported get() = deck?.supportsCatalogStreams == true
    val supportsSeek get() = deck?.supportsSeek == true
    val supportsVolume get() = deck?.supportsVolume == true
    val currentTrack: QueueTrack? get() = queue.getOrNull(queueIndex)
    val ended: Boolean
        get() = status.durationMs > 0L && !status.playing && !status.starting &&
            !status.earlyEof &&
            (status.endedNaturally || (status.positionMs >= status.durationMs && !isEarlyStreamEof(status.positionMs, status.durationMs))) &&
            !busy && error.isEmpty()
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
        if (deck == null || tracks.isEmpty()) return
        val normalized = tracks.mapIndexed { index, track ->
            if (track.key.isBlank()) track.copy(key = "q-$index-${track.title}") else track
        }
        if (retiringFromStop) {
            // A previous load is still retiring; keep the request instead of silently dropping it.
            pendingQueue = normalized to startIndex
            return
        }
        playQueueInternal(normalized, startIndex)
    }

    private fun playQueueInternal(normalized: List<QueueTrack>, startIndex: Int) {
        val start = startIndex.coerceIn(normalized.indices)
        queue = normalized
        queueIndex = start
        order = if (shuffleEnabled) {
            listOf(start) + normalized.indices.filter { it != start }.shuffled()
        } else {
            normalized.indices.toList()
        }
        orderPos = order.indexOf(start)
        beginTrack(normalized[start], autoplay = true)
    }

    /** Install a verified dormant queue. No audio backend load/download/resume occurs here. */
    internal fun restoreTelegramQueuePaused(
        tracks: List<QueueTrack>, index: Int, positionMs: Long,
        shuffle: Boolean, repeat: PlaybackRepeatMode,
    ): Boolean {
        if (deck == null || busy || title.isNotBlank() || tracks.size !in 1..MAX_TELEGRAM_MUSIC_ITEMS ||
            index !in tracks.indices) return false
        val entries = tracks.map { it.telegramMusic ?: return false }
        if (entries.any { !it.allowed() || !it.origin.valid || it.origin.owner != entries[index].origin.owner } ||
            entries.map { it.origin }.distinct().size != entries.size) return false
        clearEmbeddedArtwork()
        ++generation
        ++queueRevision
        queue = tracks
        queueIndex = index
        shuffleEnabled = shuffle
        repeatMode = repeat
        order = if (shuffle) listOf(index)+tracks.indices.filter { it != index }.shuffled() else tracks.indices.toList()
        orderPos = if (shuffle) 0 else index
        val selected = tracks[index]
        title = selected.title; artist = selected.artist; artworkUrl = null
        lastKnownDurationMs = selected.durationMs ?: 0L
        lastKnownPositionMs = positionMs.coerceIn(0L,lastKnownDurationMs.takeIf { it > 0L } ?: 86_400_000L)
        status = DeckState(lastKnownPositionMs,lastKnownDurationMs,false)
        error = ""; busy = false; advancing = false; seeking = false
        resetBgMixForTrack()
        dormantTelegramRestore = true
        return true
    }

    /** Used by the auth/media update observer and before any backend action. */
    internal fun enforceTelegramMusicAuthority(): Boolean {
        val current = currentTrack?.telegramMusic
        if ((current != null && !current.allowed()) || preparedTelegram?.allowed() == false) {
            runCatching { deck?.pause() }
            stop()
            return false
        }
        return true
    }

    private fun beginTrack(track: QueueTrack, autoplay: Boolean = true, resumeFromMs: Long = 0L,
                           isReconnect: Boolean = false, exactRestoreSeek: Boolean = false) {
        val output = deck ?: return
        if (retiringFromStop) return
        if (track.telegramMusic?.allowed() == false) { runCatching { output.pause() }; stop(); return }
        if (track.telegramMusic != null || preparedTelegram != null) {
            // Do not keep a previous Telegram file playing during a new asynchronous resolve.
            runCatching { output.pause() }
            preparedTelegram = null
        }
        clearEmbeddedArtwork()
        dormantTelegramRestore = false
        val active = ++generation
        ++queueRevision
        preparation?.cancel()
        seekJob?.cancel()
        if (!isReconnect) {
            reconnectAttempts = 0
            lastKnownPositionMs = if (exactRestoreSeek) resumeFromMs else 0L
            lastKnownDurationMs = track.durationMs ?: 0L
            resumeAfterVoiceFlag = false
            pausePendingForVoice = false
            lastEofPositionMs = null
            handledEndGeneration = -1L
            pausedExternally = false
        }
        busy = true; advancing = false; error = ""; seeking = false
        title = track.title
        artist = track.artist
        artworkUrl = track.artworkUrl
        status = DeckState(resumeFromMs, track.durationMs ?: lastKnownDurationMs, false, starting = true)
        liked = track.key in likedKeys
        if (!isReconnect) resetBgMixForTrack()
        preparation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val media = if (!isReconnect && track.media != null) {
                    track.media
                } else {
                    withTimeout(25_000) {
                        withContext(ioDispatcher) { track.resolveMedia(forceFresh = isReconnect) }
                    }
                } ?: throw IllegalStateException("No playable source")
                if (generation != active || !enforceTelegramMusicAuthority()) return@launch
                withTimeout(25_000) { output.load(media) }
                if (generation != active || !enforceTelegramMusicAuthority()) return@launch
                if (exactRestoreSeek && resumeFromMs > 0L) {
                    val limit = output.snapshot().durationMs.takeIf { it > 0L } ?: resumeFromMs
                    check(output.supportsSeek && withTimeout(15_000) { output.seekTo(resumeFromMs.coerceAtMost(limit)) })
                } else if (resumeFromMs > 1_000L && output.supportsSeek) {
                    runCatching { withTimeout(15_000) { output.seekTo(resumeFromMs) } }
                }
                if (generation != active || !enforceTelegramMusicAuthority()) return@launch
                preparedTelegram = track.telegramMusic
                if (pausePendingForVoice) {
                    pausePendingForVoice = false
                    resumeAfterVoiceFlag = true
                } else if (autoplay) {
                    // A prepared-but-paused deck must not evict the currently playing note.
                    beforePlayback()
                    if (generation != active || !enforceTelegramMusicAuthority()) return@launch
                    output.resume()
                }
                if (generation != active) return@launch
                status = output.snapshot()
                if (status.durationMs > 0L) lastKnownDurationMs = status.durationMs
                advancing = status.playing || status.starting
                loadEmbeddedArtwork(media, track, active)
            } catch (_: TimeoutCancellationException) {
                if (generation == active) {
                    output.clear()
                    error = "Превышено время ожидания загрузки аудио. Попробуйте снова."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SoundCloudResolveFailure) {
                if (generation == active) {
                    output.clear()
                    error = e.userMessage
                }
            } catch (_: Exception) {
                if (generation == active) {
                    output.clear()
                    error = if (isReconnect) {
                        "Поток прервался и не удалось переподключиться. Нажмите Воспроизвести."
                    } else {
                        "Не удалось воспроизвести аудио. Проверьте устройство вывода или выберите поддерживаемый файл."
                    }
                }
            } finally {
                if (generation != active && retiringFromStop) {
                    output.clear()
                    retiringFromStop = false
                    busy = false
                    val queued = pendingQueue
                    pendingQueue = null
                    if (queued != null) {
                        scope.launch(start = CoroutineStart.UNDISPATCHED) { playQueueInternal(queued.first, queued.second) }
                    }
                } else if (generation == active) {
                    busy = false
                    updateBgMixState()
                }
            }
        }
    }

    fun tick() {
        if (!enforceTelegramMusicAuthority() || dormantTelegramRestore || busy || title.isBlank() || error.isNotEmpty()) return
        val active = generation
        val wasAdvancing = advancing
        val snap: DeckState = try {
            deck?.snapshot() ?: return
        } catch (_: Exception) {
            // Hardware/output failures are not network drops: never auto-reconnect them.
            if (generation != active) return
            val track = currentTrack
            val dur = lastKnownDurationMs.takeIf { it > 0L } ?: track?.durationMs ?: 0L
            advancing = false; deck?.clear(); status = DeckState(lastKnownPositionMs, dur, false)
            error = "Аудиоустройство недоступно. Проверьте устройство вывода и нажмите Воспроизвести."
            updateBgMixState()
            return
        }
        if (generation != active) return
        status = snap
        if (snap.positionMs > 0L) lastKnownPositionMs = snap.positionMs
        if (snap.durationMs > 0L) lastKnownDurationMs = snap.durationMs
        advancing = snap.playing || snap.starting

        val effectiveDuration = snap.durationMs.takeIf { it > 0L } ?: currentTrack?.durationMs ?: lastKnownDurationMs
        val activeTrack = currentTrack
        val previewOnly = activeTrack?.previewOnly == true ||
            (activeTrack?.media as? MusicMedia.Stream)?.previewOnly == true
        // Only an explicit network EOF triggers reconnect. A plain stop (focus loss, call, unplugged
        // headphones) is an external pause and must never steal audio focus back.
        val droppedEarly = snap.earlyEof && isEarlyStreamEof(snap.positionMs, effectiveDuration, previewOnly, lastEofPositionMs)
        if (droppedEarly) {
            val track = currentTrack
            if (track != null && reconnectAttempts < MAX_RECONNECT_ATTEMPTS) {
                lastEofPositionMs = snap.positionMs
                reconnectAttempts++
                beginTrack(track, autoplay = true, resumeFromMs = snap.positionMs, isReconnect = true)
                return
            }
            advancing = false
            deck?.pause()
            error = "Поток прервался (${playerClock(snap.positionMs)} / ${playerClock(effectiveDuration)}). Нажмите Воспроизвести."
            updateBgMixState()
            return
        }
        if (snap.earlyEof) {
            if (previewOnly) {
                // A 30s preview reaching its natural end must simply finish (or advance like a
                // natural end), never reconnect.
                advancing = false
                if (wasAdvancing && !busy && error.isEmpty() && handledEndGeneration != active) {
                    handledEndGeneration = active
                    handleTrackEnded()
                } else {
                    updateBgMixState()
                }
                return
            }
            // Repeated EOF at the same position (or too close to the end to matter): stop honestly
            // instead of reconnect-looping forever.
            advancing = false
            deck?.pause()
            error = "Поток прервался (${playerClock(snap.positionMs)} / ${playerClock(effectiveDuration)}). Нажмите Воспроизвести."
            updateBgMixState()
            return
        }

        val endThreshold = if (effectiveDuration > 10_000L) effectiveDuration - 1_500L else effectiveDuration
        val naturalEnd = wasAdvancing && !snap.playing && !snap.starting && effectiveDuration > 0L &&
            (snap.endedNaturally || snap.positionMs >= endThreshold)
        if (naturalEnd && !busy && error.isEmpty() && handledEndGeneration != active) {
            handledEndGeneration = active
            pausedExternally = false
            handleTrackEnded()
            return
        }
        if (wasAdvancing && !snap.playing && !snap.starting) {
            // Playback stopped without a natural end or an explicit stream EOF: an external pause.
            pausedExternally = true
            advancing = false
        }
        updateBgMixState()
    }

    /** Marks that an external actor (phone call, audio focus loss, route change) paused playback. */
    fun onExternalPause() {
        pausedExternally = true
        advancing = false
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

    private fun QueueTrack.isPublicSoundCloud(): Boolean =
        catalogProvider == Provider.SOUNDCLOUD && catalogVisibility == CatalogVisibility.PUBLIC &&
            !catalogTrackId.isNullOrBlank() && !bgMixEligible && resolve != null

    // The catalog can contain many rows. Validate the existing timeline once per queue/order
    // change, not separately for every row on each progress tick.
    private val soundCloudTimelineSafe by derivedStateOf {
        queue.isNotEmpty() && queue.all { it.isPublicSoundCloud() } &&
            queue.map { it.catalogTrackId }.distinct().size == queue.size &&
            order.size == queue.size && order.toSet().size == queue.size &&
            order.all { it in queue.indices } && order.getOrNull(orderPos) == queueIndex
    }

    /** No transport/deck work is performed by this read. Only an existing stable public SC queue is editable. */
    fun soundCloudNextIntent(candidate: QueueTrack): SoundCloudNextIntent? {
        val current = currentTrack ?: return null
        if (!streamSupported || busy || seeking || retiringFromStop || error.isNotEmpty() || ended ||
            status.starting || status.earlyEof || status.endedNaturally ||
            (!status.playing && status.durationMs <= 0L) || bgMixActive || bgMixPreparing ||
            !candidate.isPublicSoundCloud() || candidate.media != null ||
            !current.isPublicSoundCloud() || candidate.catalogTrackId == current.catalogTrackId ||
            !soundCloudTimelineSafe
        ) return null
        return SoundCloudNextIntent(soundCloudQueueOwner, generation, queueRevision,
            checkNotNull(candidate.catalogTrackId))
    }

    /**
     * Insert/move the proposed public track immediately after the current entry in both the
     * authored list and active traversal order. Do not prepare/seek/pause/resume the current deck.
     */
    fun queueSoundCloudNext(candidate: QueueTrack, expected: SoundCloudNextIntent): Boolean {
        if (expected != soundCloudNextIntent(candidate)) return false
        // UI status is sampled; revalidate the real current deck at the action boundary.
        val live = runCatching { deck?.snapshot() }.getOrNull() ?: return false
        if (live.starting || live.earlyEof || live.endedNaturally || live.playing != status.playing ||
            (!live.playing && (live.durationMs <= 0L || live.positionMs >= live.durationMs))) return false
        val current = currentTrack ?: return false
        val currentId = current.catalogTrackId ?: return false
        val id = expected.trackId
        val oldOrderIds = order.map { checkNotNull(queue[it].catalogTrackId) }
        val existing = queue.firstOrNull { it.catalogTrackId == id }
        val replacement = existing?.let { candidate.copy(key = it.key) } ?: candidate
        val edited = queue.filterNot { it.catalogTrackId == id }.toMutableList()
        val currentAt = edited.indexOfFirst { it.catalogTrackId == currentId }
        if (currentAt < 0) return false
        edited.add(currentAt + 1, replacement)
        val traversal = oldOrderIds.filterNot { it == id }.toMutableList()
        val currentOrder = traversal.indexOf(currentId)
        if (currentOrder < 0) return false
        traversal.add(currentOrder + 1, id)
        val indexById = edited.mapIndexed { index, track -> checkNotNull(track.catalogTrackId) to index }.toMap()
        val newOrder = traversal.map { indexById.getValue(it) }
        queue = edited.toList()
        queueIndex = currentAt
        order = newOrder
        orderPos = currentOrder
        ++queueRevision
        return true
    }

    fun next() {
        if (queue.isEmpty()) return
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
        if (queue.isEmpty()) return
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
        if (index !in queue.indices) return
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
        if (busy || !enforceTelegramMusicAuthority()) return
        if (dormantTelegramRestore) {
            val track = currentTrack ?: return
            beginTrack(track,autoplay = true,resumeFromMs = status.positionMs,exactRestoreSeek = true)
            return
        }
        if (error.isNotEmpty()) {
            val track = currentTrack ?: return
            beginTrack(track, autoplay = true, resumeFromMs = lastKnownPositionMs, isReconnect = true,
                exactRestoreSeek = track.telegramMusic != null)
            return
        }
        try {
            val output = deck ?: return
            val snapshot = output.snapshot()
            // Every player surface exposes Pause during native startup as well as running.
            // Treat a pending start as an active request; another resume would reset its gate.
            if (snapshot.playing || snapshot.starting) {
                resumeAfterVoiceFlag = false
                pausedExternally = false
                advancing = false
                output.pause()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.pause() } }
            } else {
                resumeAfterVoiceFlag = false
                pausedExternally = false
                handledEndGeneration = -1L
                beforePlayback(); if (!enforceTelegramMusicAuthority()) return; output.resume()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.play() } }
            }
            tick()
        } catch (_: Exception) {
            advancing = false; error = "Аудиоустройство недоступно."
            deck?.clear(); status = DeckState(0, 0, false)
        }
    }

    fun seekTo(positionMs: Long) {
        val output = deck ?: return
        if (!enforceTelegramMusicAuthority() || busy || !output.supportsSeek || title.isBlank() || error.isNotEmpty()) return
        val duration = status.durationMs
        val target = if (duration > 0L) positionMs.coerceIn(0L, duration) else positionMs.coerceAtLeast(0L)
        if (dormantTelegramRestore) {
            status = status.copy(positionMs = target)
            lastKnownPositionMs = target
            return
        }
        telegramRecentSeekRevision++
        seeking = true
        seekJob?.cancel()
        val active = generation
        seekJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val ok = withTimeout(25_000) { output.seekTo(target) }
                if (generation == active && enforceTelegramMusicAuthority()) {
                    if (ok) {
                        status = output.snapshot()
                        advancing = status.playing || status.starting
                        if (bgMixActive) runCatching { bgMixEngine?.seekTo(target) }
                    } else {
                        error = "Перемотка недоступна для этого аудио."
                    }
                }
            } catch (_: TimeoutCancellationException) {
                if (generation == active) error = "Перемотка не завершилась вовремя. Попробуйте снова."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (generation == active) error = "Не удалось выполнить перемотку."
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
        ++queueRevision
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
        ++queueRevision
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
        if (!enforceTelegramMusicAuthority() || dormantTelegramRestore) return
        if (busy) {
            // A track is still loading: keep the queue/dock, just make sure it does not start
            // playing over the voice note once preparation completes.
            pausePendingForVoice = true
            return
        }
        if (title.isNotBlank() && error.isBlank()) {
            try {
                val wasPlaying = deck?.snapshot()?.playing == true || status.playing || status.starting
                if (wasPlaying) {
                    resumeAfterVoiceFlag = true
                    deck?.pause()
                    if (bgMixActive) scope.launch { runCatching { bgMixEngine?.pause() } }
                    tick()
                }
            } catch (_: Exception) {
                advancing = false; error = "Аудиоустройство недоступно."
            }
        }
    }

    fun resumeAfterVoice() {
        if (!enforceTelegramMusicAuthority() || dormantTelegramRestore) return
        if (busy) {
            // Voice finished before preparation did. The original autoplay remains valid;
            // remove the deferred pause rather than leaving a prepared deck stuck.
            pausePendingForVoice = false
            resumeAfterVoiceFlag = false
            return
        }
        if (!resumeAfterVoiceFlag) return
        resumeAfterVoiceFlag = false
        if (busy || title.isBlank() || error.isNotEmpty()) return
        try {
            val output = deck ?: return
            if (!output.snapshot().playing) {
                pausedExternally = false
                handledEndGeneration = -1L
                beforePlayback()
                if (!enforceTelegramMusicAuthority()) return
                output.resume()
                if (bgMixActive) scope.launch { runCatching { bgMixEngine?.play() } }
                tick()
            }
        } catch (_: Exception) {
            advancing = false; error = "Аудиоустройство недоступно."
        }
    }

    fun stop() {
        clearEmbeddedArtwork()
        if (preparedTelegram != null || currentTrack?.telegramMusic != null) runCatching { deck?.pause() }
        preparedTelegram = null
        dormantTelegramRestore = false
        ++generation
        ++queueRevision
        val running = preparation
        seekJob?.cancel()
        resumeAfterVoiceFlag = false
        pausePendingForVoice = false
        pendingQueue = null
        lastEofPositionMs = null
        pausedExternally = false
        reconnectAttempts = 0
        lastKnownPositionMs = 0L
        lastKnownDurationMs = 0L
        advancing = false; seeking = false; title = ""; artist = ""; artworkUrl = null
        status = DeckState(0, 0, false); error = ""
        queue = emptyList(); queueIndex = -1; order = emptyList(); orderPos = -1; liked = false
        bgMixPreparing = false; bgMixActive = false; bgMixTransition = null
        bgMixAttemptedKey = null; bgMixBlockReason = BgMixHandoverBlockReason.Disabled
        if (bgMixEngine != null) scope.launch { runCatching { bgMixEngine.close() } }
        if (running != null && !running.isCompleted) {
            retiringFromStop = true
            busy = true
            running.cancel()
        } else {
            retiringFromStop = false
            deck?.clear()
            busy = false
        }
    }

    companion object {
        internal const val MAX_RECONNECT_ATTEMPTS = 2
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
                        bgMixPreparing = false
                        bgMixActive = true
                        runCatching {
                            if (status.playing || status.starting) engine.play() else engine.pause()
                        }
                        if (status.positionMs > 1_000L) {
                            runCatching { engine.seekTo(status.positionMs) }
                        }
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
                    if (generation == active) bgMixPreparing = false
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
    onPlayerPanelOpened: (() -> Unit)? = null,
    playerPanelCloseSignal: Int = 0,
    telegramMusic: TelegramMusicGateway? = null,
    onOpenCalls: (() -> Unit)? = null,
    desktopWorkspace: Boolean = false,
    onOpenDesktopChats: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val c=androidx.compose.material3.MaterialTheme.colorScheme
    val base=if(c.background.luminance() < 0.5f) darkColors() else lightColors()
    val m3Shapes = androidx.compose.material3.MaterialTheme.shapes
    MaterialTheme(
        colors = base.copy(
            primary = c.primary, onPrimary = c.onPrimary, secondary = c.primary,
            secondaryVariant = c.primary, background = c.background, onBackground = c.onBackground,
            surface = c.surface, onSurface = c.onSurface, error = c.error, onError = c.onError,
        ),
        shapes = androidx.compose.material.Shapes(
            small = m3Shapes.small, medium = m3Shapes.medium, large = m3Shapes.large,
        ),
    ) {
        Surface(color=c.background, contentColor=c.onBackground) {
            MusicFrameContent(sessionKey,openAppearance,openSettings,drawerProfile,onOpenSaved,onOpenContacts,onPlayerPanelOpened,playerPanelCloseSignal,telegramMusic,onOpenCalls,desktopWorkspace,onOpenDesktopChats,content)
        }
    }
}
/** Optional in-process playback backend for deterministic workspace integration proofs. */
internal val LocalWorkspaceMusicDeck = staticCompositionLocalOf<MusicDeck?> { null }

@Composable private fun MusicFrameContent(
    sessionKey: Any?,
    openAppearance: (() -> Unit)?,
    openSettings: (() -> Unit)?,
    drawerProfile: DesktopDrawerProfile?,
    onOpenSaved: (() -> Unit)?,
    onOpenContacts: (() -> Unit)?,
    onPlayerPanelOpened: (() -> Unit)?,
    playerPanelCloseSignal: Int,
    telegramMusic: TelegramMusicGateway?,
    onOpenCalls: (() -> Unit)?,
    desktopWorkspace: Boolean,
    onOpenDesktopChats: (() -> Unit)?,
    content: @Composable () -> Unit,
) {
    val p=workspaceColors()
    val deck=LocalWorkspaceMusicDeck.current ?: rememberMusicDeck()
    val scope=rememberCoroutineScope()
    val arbiter=remember { ChatAudioArbiter() }
    val s=remember(deck,scope,arbiter) { MusicSession(deck,scope,arbiter::beforeMusic) }
    val telegramActions = rememberTelegramMusicActions(s,telegramMusic)
    val playTelegramMusic = telegramActions?.playChat
    val recentStore = rememberTelegramRecentHistory(s,telegramMusic)
    val playlists = rememberTelegramLocalPlaylists(telegramMusic)
    // App-lifetime catalog transport: owned by the music workspace frame, not individual tabs,
    // so closing a catalog panel or leaving the music screen never kills its HTTP engine.
    val runtime = remember { MusicRuntime() }
    DisposableEffect(runtime) { onDispose { runtime.close() } }
    var music by remember(sessionKey) { mutableStateOf(false) }
    var playerSidePanelOpen by remember(sessionKey) { mutableStateOf(false) }
    var playerExpanded by remember(sessionKey) { mutableStateOf(false) }
    val libraryBinding = telegramMusic?.takeIf { it.librarySupported }?.let { TelegramMusicLibraryBinding(it,telegramActions?.playLibrary, !playerExpanded) }
    var drawerOpen by remember(sessionKey) { mutableStateOf(false) }
    val nightToggle = LocalAppearanceNightToggle.current
    val darkTheme = p.background.luminance() < 0.5f
    DisposableEffect(s,sessionKey) { onDispose { s.stop() } }
    LaunchedEffect(playerPanelCloseSignal) { if (playerPanelCloseSignal > 0) playerSidePanelOpen = false }
    LaunchedEffect(s,s.advancing) { while(isActive && s.advancing) { delay(180); s.tick() } }
    LaunchedEffect(s.title) {
        if (s.title.isBlank()) {
            playerSidePanelOpen = false
            playerExpanded = false
        }
    }
    val focus=androidx.compose.ui.platform.LocalFocusManager.current
    fun showMusic(open:Boolean) { focus.clearFocus(force=true); music=open }
    fun openFullPlayer() {
        focus.clearFocus(force = true)
        playerExpanded = true
    }
    val menuAction: (@Composable (Dp) -> Unit)? = if (openSettings != null) {
        { size ->
            // The same drawer action is available on wide rail and compact list.
            DesktopIconButton(
                glyph = DesktopGlyph.Menu,
                contentDescription = "Меню",
                onClick = { drawerOpen = !drawerOpen },
                selected = drawerOpen,
                size = size,
                glyphSize = 18.dp,
                tooltip = "Меню",
                modifier = Modifier.testTag("drawerTrigger"),
            )
        }
    } else null
    val railTop: (@Composable () -> Unit)? = if (menuAction != null) {
        { menuAction(36.dp) }
    } else null
    val navigationActions: @Composable (Dp) -> Unit = { size ->
        if (desktopWorkspace) DesktopIconButton(
            glyph = DesktopGlyph.Chat,
            contentDescription = "Чаты",
            onClick = { showMusic(false); onOpenDesktopChats?.invoke() },
            selected = !music,
            size = size,
            glyphSize = 18.dp,
            tooltip = "Чаты",
            modifier = Modifier.testTag("desktopChatsNavButton"),
        )
        DesktopIconButton(
            glyph = DesktopGlyph.Music,
            contentDescription = "Музыка",
            onClick = { showMusic(!music) },
            selected = music,
            size = size,
            glyphSize = 18.dp,
            tooltip = "Музыка",
            modifier = Modifier.testTag("musicNavButton"),
        )
        if (openAppearance != null) {
            DesktopIconButton(
                glyph = DesktopGlyph.Appearance,
                contentDescription = "Оформление",
                onClick = openAppearance,
                size = size,
                glyphSize = 18.dp,
                tooltip = "Оформление",
                modifier = Modifier.testTag("appearanceNavButton"),
            )
        }
        if (openSettings != null) {
            DesktopIconButton(
                glyph = DesktopGlyph.Settings,
                contentDescription = "Настройки",
                onClick = openSettings,
                size = size,
                glyphSize = 18.dp,
                tooltip = "Настройки",
                modifier = Modifier.testTag("settingsNavButton"),
            )
        }
    }
    val railBottom: @Composable () -> Unit = {
        Column(horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
            navigationActions(36.dp)
        }
    }
    // Phone chrome follows the original MainTabs host: labelled destinations at
    // the bottom; settings/appearance shortcuts are not four anonymous rail icons.
    val compactHeaderActions: @Composable () -> Unit = {
        menuAction?.invoke(48.dp)
        if (openAppearance != null) {
            DesktopIconButton(
                glyph = DesktopGlyph.Appearance,
                contentDescription = "Оформление",
                onClick = openAppearance,
                size = 48.dp,
                glyphSize = 20.dp,
                tooltip = "Оформление",
                modifier = Modifier.testTag("appearanceNavButton"),
            )
        }
    }
    val compactListNavigation: @Composable (Boolean, Boolean, Boolean, Boolean, () -> Unit) -> Unit = { contactsAvailable, contactsSelected, callsAvailable, callsSelected, onChats ->
        val colors = workspaceColors()
        val g = workspaceGeometry()
        val capsule = RoundedCornerShape(if (g.glass) 24.dp else if (g.tonal) 20.dp else 0.dp)
        // The glass material is concentrated in the dock, not a floating
        // desktop panel wrapped around the entire phone.
        Row(
            Modifier.fillMaxWidth()
                .padding(start = if (g.classic) 0.dp else 12.dp, end = if (g.classic) 0.dp else 12.dp,
                    bottom = if (g.classic) 0.dp else 8.dp)
                .clip(capsule).background(colors.panel)
                .then(if (g.classic) Modifier else Modifier.border(1.dp, colors.line, capsule))
                .padding(horizontal = 4.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            CompactNavDestination("Чаты", DesktopGlyph.Chat, !contactsSelected && !callsSelected, "compactChatsTab", onChats, Modifier.weight(1f))
            if (callsAvailable && onOpenCalls != null) {
                CompactNavDestination("Звонки", DesktopGlyph.Phone, callsSelected, "callsNavButton", onOpenCalls, Modifier.weight(1f))
            } else {
                CompactNavDestination("Музыка", DesktopGlyph.Music, false, "musicNavButton", { showMusic(true) }, Modifier.weight(1f))
            }
            if (contactsAvailable && onOpenContacts != null) {
                CompactNavDestination("Контакты", DesktopGlyph.Users, contactsSelected, "contactsNavButton", onOpenContacts, Modifier.weight(1f))
            }
            if (openSettings != null) {
                CompactNavDestination("Настройки", DesktopGlyph.Settings, false, "settingsNavButton", openSettings, Modifier.weight(1f))
            }
            if (callsAvailable && onOpenCalls != null) {
                CompactNavDestination("Музыка", DesktopGlyph.Music, false, "musicNavButton", { showMusic(true) }, Modifier.weight(1f))
            }
        }
    }
    Box(Modifier.fillMaxSize()) {
    WorkspaceSafeWidth { usableWidth ->
    val compactLayout = if (desktopWorkspace) !desktopTwoPane(usableWidth.value) else usableWidth < 880.dp
    val wideLayout = !compactLayout
    val panelFits = if (desktopWorkspace) desktopSidePanelFits(usableWidth.value, music) else wideLayout
    val chatListBottomDock: (@Composable () -> Unit)? = if (s.title.isNotBlank()) {
        {
            val usableWide = panelFits
            ChatListMusicDock(
                session = s,
                panelOpen = playerSidePanelOpen && usableWide,
                onTogglePanel = {
                    // Use the same post-inset breakpoint as ChatWorkspace; a
                    // compact phone cannot toggle an unplaced desktop player.
                    if (usableWide) {
                        val next = !playerSidePanelOpen
                        playerSidePanelOpen = next
                        if (next) onPlayerPanelOpened?.invoke()
                    } else {
                        openFullPlayer()
                    }
                },
            )
        }
    } else null
    val rightPlayerPanel: (@Composable () -> Unit)? = if (panelFits && playerSidePanelOpen && s.title.isNotBlank()) {
        {
            DesktopPlayerSidePanel(
                session = s,
                onExpandFocus = { openFullPlayer() },
                onClose = { playerSidePanelOpen = false },
            )
        }
    } else null
    // A real desktop catalog is the current feed destination, not a sibling
    // window-sized overlay. Keep one provider/session owner in the frame.
    val desktopMusicPane: (@Composable () -> Unit)? = if (desktopWorkspace && music) {
        {
            CompositionLocalProvider(LocalMusicRuntime provides runtime, LocalTelegramMusicLibrary provides libraryBinding,
                LocalTelegramRecentStore provides recentStore, LocalTelegramPlaylistStore provides playlists) {
                MusicLibraryScreen(
                    s,
                    onBack = { if (!playerExpanded) showMusic(false) },
                    onOpenPlayer = { if (!playerExpanded) openFullPlayer() },
                    desktopPresentation = true,
                )
            }
        }
    } else null
    val desktopSlots = DesktopChromeSlots(
        railTop = railTop,
        railBottom = railBottom,
        chatTopPlayer = null,
        chatListBottomDock = chatListBottomDock,
        rightPanel = rightPlayerPanel,
        rightPanelWidth = 380.dp,
        compactHeaderActions = compactHeaderActions,
        compactListNavigation = compactListNavigation,
        chatBackEnabled = !playerExpanded && !drawerOpen && !music,
        desktopWorkspace = desktopWorkspace,
        desktopInspectorFits = desktopSidePanelFits(usableWidth.value),
        desktopMusicPane = desktopMusicPane,
        onReturnToChats = if (desktopWorkspace && music) ({ showMusic(false) }) else null,
    )
            // On mobile the catalog remains its original full-screen route. Desktop
            // places the music pane through ChatWorkspace and retains the shell.
            Box(Modifier.fillMaxSize().layout { measurable,constraints ->
                val child=measurable.measure(constraints)
                layout(child.width,child.height) { if((desktopWorkspace || !music) && !playerExpanded) child.place(0,0) }
            }) {
                CompositionLocalProvider(
                    LocalDesktopChrome provides desktopSlots.copy(compactLayout = compactLayout),
                    LocalTelegramMusicAction provides playTelegramMusic,
                    LocalChatPlaybackActive provides !music,
                    LocalChatPlaybackActiveUi provides !music,
                    LocalPauseMusicForVoice provides s::pauseForVoice,
                    LocalResumeMusicAfterVoice provides s::resumeAfterVoice,
                    LocalChatAudioArbiter provides arbiter,
                    LocalMusicRuntime provides runtime,
                    content = content,
                )
            }
            if (music && !desktopWorkspace) {
                // Keep the catalog, search and provider owner alive under the full player, but
                // do not place its UI. A focusable player is not a modal hit-test interceptor.
                Box(Modifier.fillMaxSize().layout { measurable, constraints ->
                    val child = measurable.measure(constraints)
                    layout(child.width, child.height) { if (!playerExpanded) child.place(0, 0) }
                }) {
                    CompositionLocalProvider(LocalMusicRuntime provides runtime, LocalTelegramMusicLibrary provides libraryBinding,
                        LocalTelegramRecentStore provides recentStore, LocalTelegramPlaylistStore provides playlists) {
                        MusicLibraryScreen(
                            s,
                            onBack = { if (!playerExpanded) showMusic(false) },
                            onOpenPlayer = { if (!playerExpanded) openFullPlayer() },
                        )
                    }
                }
            }
    }
        // Registered after the chat content so visible overlays have priority
        // over in-chat hardware Back on Android. No handler on the root list.
        WorkspaceSystemBackHandler(enabled = playerExpanded || drawerOpen || music) {
            when {
                playerExpanded -> playerExpanded = false
                drawerOpen -> drawerOpen = false
                music -> showMusic(false)
                else -> Unit
            }
        }
        DesktopSideDrawer(
            open = drawerOpen,
            profile = drawerProfile ?: DesktopDrawerProfile(name = "BeyGram"),
            darkTheme = darkTheme,
            onNightThemeChange = { nightToggle?.invoke() },
            onSaved = {
                drawerOpen = false
                if (desktopWorkspace) showMusic(false)
                onOpenSaved?.invoke()
            },
            onContacts = {
                drawerOpen = false
                if (desktopWorkspace) showMusic(false)
                onOpenContacts?.invoke()
            },
            onCalls = onOpenCalls?.let { open ->
                { drawerOpen = false; if (desktopWorkspace) showMusic(false); open() }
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
            CompositionLocalProvider(LocalMusicRuntime provides runtime) {
                FullMusicPlayer(s, onCollapse = { playerExpanded = false })
            }
        }
    }
}
@Composable
private fun CompactNavDestination(
    label: String,
    glyph: DesktopGlyph,
    selected: Boolean,
    tag: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspaceColors()
    val g = workspaceGeometry()
    val ink = if (selected) p.accent else p.muted
    Column(
        modifier.heightIn(min = 60.dp).testTag(tag)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            Modifier.widthIn(max = 56.dp).fillMaxWidth().height(29.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(if (selected && !g.classic) p.selection else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            DesktopGlyphIcon(glyph, ink, Modifier.size(22.dp), strokeScale = 1f)
        }
        Text(label, color = ink, fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** ChatWorkspace receives these exact usable constraints, not the outer window
 * before safe drawing insets. Keep the hardware Back decision at the same
 * 880dp breakpoint even when a cutout reduces a near-boundary viewport. */
@Composable
internal fun WorkspaceSafeContent(
    insets: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable (compactLayout: Boolean) -> Unit,
) {
    WorkspaceSafeWidth(insets) { width -> content(width < 880.dp) }
}

@Composable
private fun WorkspaceSafeWidth(
    insets: WindowInsets = WindowInsets.safeDrawing,
    content: @Composable (Dp) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(insets)) { content(maxWidth) }
}

@Composable
internal fun MusicLibraryScreen(
    session: MusicSession,
    onBack: () -> Unit,
    onOpenPlayer: (() -> Unit)? = null,
    desktopPresentation: Boolean = false,
    catalog: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = !desktopPresentation && maxWidth < 880.dp
        WithCompactWarmWorkspace(enabled = compact) {
            val p = workspaceColors()
            val m2 = MaterialTheme.colors
            val colors = if (compact) m2.copy(
                primary = p.accent, onPrimary = p.onAccent, secondary = p.accent,
                secondaryVariant = p.accent, background = p.background, onBackground = p.text,
                surface = p.surface, onSurface = p.text,
            ) else m2
            MaterialTheme(colors = colors) {
                CompositionLocalProvider(
                    LocalCompactMusicLayout provides compact,
                    LocalContentColor provides if (compact) p.text else LocalContentColor.current,
                ) {
                    Column(
                        Modifier.fillMaxSize().background(p.background)
                            .then(if (compact) Modifier.testTag("compactMusicHome") else Modifier),
                    ) {
                        if (compact) {
                            CompactMusicHeader(onBack)
                        } else {
                            Row(
                                Modifier.fillMaxWidth().height(44.dp).background(p.panel).padding(horizontal = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                DesktopIconButton(
                                    glyph = DesktopGlyph.Back,
                                    contentDescription = "Назад к BeyGram",
                                    onClick = onBack,
                                    size = 36.dp,
                                    glyphSize = 18.dp,
                                    tooltip = "Назад к чатам",
                                    modifier = Modifier.testTag("musicBackToChats"),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("Музыка", color = p.text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Box(Modifier.fillMaxWidth().height(1.dp).background(p.line))
                        }
                        // A width change only swaps presentation, never the provider or session owner.
                        MusicLibrary(session, catalog, Modifier.weight(1f), fillDesktopPane = desktopPresentation)
                        if (compact && onOpenPlayer != null) CompactMusicHomeMiniPlayer(session, onOpenPlayer)
                    }
                }
            }
        }
    }
}

@Composable
internal fun MusicLibrary(
    s: MusicSession,
    catalog: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier.fillMaxSize(),
    fillDesktopPane: Boolean = false,
) {
    val p = workspaceColors()
    val compact = LocalCompactMusicLayout.current
    val picker = rememberAudioPicker { name, source -> s.play(name, "Локальная библиотека", source) }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier
                .then(if (fillDesktopPane) Modifier else Modifier.widthIn(max = 1200.dp))
                .fillMaxWidth()
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (compact) {
                CompactMusicActions(s, picker)
            } else {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 36.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "Библиотека",
                        modifier = Modifier.weight(1f),
                        color = p.text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    TextButton(
                        enabled = s.available && !s.busy,
                        onClick = { s.play("Afterglow", "BeyGram Originals", MusicMedia.Demo) },
                        modifier = Modifier.testTag("musicPlayAfterglow"),
                    ) {
                        Text("Afterglow", color = p.accentInk, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    }
                    if (picker != null) {
                        OutlinedButton(
                            enabled = !s.busy,
                            onClick = picker,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.testTag("musicLocalFile"),
                        ) {
                            Text("Локальный файл", fontSize = 12.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
            if (!s.available) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = p.playerBar,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Воспроизведение аудио на этой платформе пока недоступно.",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        color = p.muted,
                        fontSize = 12.sp,
                    )
                }
            }
            if (s.error.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colors.error.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(s.error, color = MaterialTheme.colors.error, modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), fontSize = 12.sp)
                }
            }
            if (catalog != null) catalog() else MusicCatalogPanel(s)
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
