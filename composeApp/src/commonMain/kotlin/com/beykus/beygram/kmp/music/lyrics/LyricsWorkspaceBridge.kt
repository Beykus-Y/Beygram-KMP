package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.TextButton
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.MusicSession
import com.beykus.beygram.kmp.MusicMedia
import com.beykus.beygram.kmp.MusicRuntime
import com.beykus.beygram.kmp.LocalMusicRuntime
import com.beykus.beygram.kmp.QueueTrack
import com.beykus.beygram.kmp.YandexTokensStore
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.CatalogVisibility
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.lyrics.LrcLibLyricsProvider
import com.beykus.beygram.kmp.music.lyrics.LyricsCache
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsRepository
import com.beykus.beygram.kmp.music.lyrics.LyricsSource
import com.beykus.beygram.kmp.music.lyrics.LyricsTrack
import com.beykus.beygram.kmp.music.lyrics.YandexLyricsProvider
import com.beykus.beygram.kmp.rememberPlatformYandexTokensStore
import com.beykus.beygram.kmp.yandexMusicConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Creates the lyrics repository from the project's existing Yandex configuration (`SIGN_KEY` from
 * build config / desktop environment), the stored OAuth token and the platform disk cache.
 */
// Keep cache and transport for the MusicFrame lifetime, never across its auth-epoch remount.
@Composable
internal fun rememberLyricsRepository(
    configOverride: YandexMusicConfig? = null,
    tokenStoreOverride: YandexTokensStore? = null,
    diskOverride: LyricsDiskStorage? = null,
): LyricsRepository {
    val frameRuntime = LocalMusicRuntime.current
    // Standalone previews/tests own their fallback runtime and release it on disposal.
    val ownedRuntime = remember(frameRuntime) { if (frameRuntime == null) MusicRuntime() else null }
    DisposableEffect(ownedRuntime) { onDispose { ownedRuntime?.close() } }
    val runtime = frameRuntime ?: checkNotNull(ownedRuntime)
    val config = configOverride ?: remember { yandexMusicConfig() }
    val tokenStore = tokenStoreOverride ?: rememberPlatformYandexTokensStore()
    val disk = diskOverride ?: rememberPlatformLyricsDiskStorage()
    return remember(runtime, config, tokenStore, disk) {
        runtime.lyricsRepository {
            val transport = runtime.transport
            val cache = LyricsCache(disk = disk)
            val primary = transport?.let { net ->
                YandexLyricsProvider(
                    transport = net,
                    token = { tokenStore.read()?.accessToken },
                    signKey = { config.signKey },
                    refreshToken = {
                        val current = tokenStore.read() ?: return@YandexLyricsProvider null
                        val refresh = current.refreshToken ?: return@YandexLyricsProvider null
                        val oauth = com.beykus.beygram.kmp.music.YandexOAuth(net)
                        val result = kotlinx.coroutines.withTimeoutOrNull(18_000) { oauth.refresh(config, refresh) }
                        if (result is com.beykus.beygram.kmp.music.Lookup.Found) {
                            tokenStore.write(result.value)
                            result.value.accessToken
                        } else {
                            null
                        }
                    },
                )
            }
            val fallback = transport?.let { net -> LrcLibLyricsProvider(net) }
            LyricsRepository(primary = primary, fallback = fallback, cache = cache)
        }
    }
}

/** State holder that connects [MusicSession] with the lyrics repository. */
@Stable
class LyricsWorkspaceController internal constructor(
    private val session: MusicSession,
    private val repository: LyricsRepository,
    private val scope: CoroutineScope,
) {
    var state: LyricsLoadState by mutableStateOf(LyricsLoadState.Loading)
        private set
    var trackKey: String? = null
        private set

    private var currentTrack: LyricsTrack? = null
    private var loadedQueueKey: String? = null
    private var loadJob: Job? = null
    private var loadVersion = 0L

    private data class ExternalApproval(val queueKey: String, val recording: LyricsTrack)
    private var approvedRecording: ExternalApproval? by mutableStateOf(null)

    // Duration is part of request consent. Only already-received text may survive a duration
    // drift, with word timing disabled; different title/artist/album/provider always revokes it.
    private fun sameRecordingMetadata(a: LyricsTrack?, b: LyricsTrack?): Boolean =
        a != null && b != null && a.title == b.title && a.artist == b.artist &&
            a.album == b.album && a.provider == b.provider && a.providerId == b.providerId &&
            a.externalLookupPublic == b.externalLookupPublic

    private fun publicRecording(): ExternalApproval? {
        val queue = session.currentTrack ?: return null
        if (queue.catalogProvider == null || queue.catalogVisibility != CatalogVisibility.PUBLIC) return null
        val recording = currentLyricsTrack()?.takeIf { it.externalLookupPublic } ?: return null
        return ExternalApproval(queue.key,recording)
    }

    private fun mayDisplayExternal(recording: ExternalApproval?): Boolean {
        val approval = approvedRecording ?: return false
        return recording != null && recording.queueKey == approval.queueKey &&
            sameRecordingMetadata(recording.recording,approval.recording) &&
            currentTrack == approval.recording && loadedQueueKey == approval.queueKey
    }

    val canRequestExternalLyrics: Boolean
        get() = publicRecording()?.let { it != approvedRecording } == true
    val hasProviderLyricsScope: Boolean
        get() = session.currentTrack?.catalogProvider == Provider.YANDEX ||
            session.currentTrack?.let { it.catalogProvider != null && it.catalogVisibility == CatalogVisibility.PUBLIC } == true

    fun authorizeExternalLyrics() {
        val recording = publicRecording() ?: return
        if (recording == approvedRecording) return
        approvedRecording = recording
        load(recording.recording,forceRefresh = true,requestExternal = true)
    }

    fun currentLyricsTrack(): LyricsTrack? {
        val title = session.title.trim()
        if (title.isEmpty()) return null
        val queueTrack = session.currentTrack
        val artist = session.artist
            .substringBefore(" · preview")
            .substringBefore(" · превью 30 с")
            .trim()
        val durationMs = session.status.durationMs.takeIf { it > 0L } ?: queueTrack?.durationMs
        return queueTrack.toLyricsTrack(title, artist, durationMs)
    }

    fun onTrackChanged() {
        val track = currentLyricsTrack()
        val queueKey = session.currentTrack?.key
        val now = publicRecording()
        val approval = approvedRecording
        if (approval != null && (now == null || now.queueKey != approval.queueKey ||
                !sameRecordingMetadata(now.recording,approval.recording))) {
            approvedRecording = null
        }
        if (track == null) {
            loadVersion++
            loadJob?.cancel()
            currentTrack = null
            loadedQueueKey = null
            trackKey = null
            state = LyricsLoadState.NotFound
            return
        }
        if (currentTrack == track && loadedQueueKey == queueKey) return
        if (loadedQueueKey == queueKey && sameRecordingMetadata(currentTrack,track) &&
            mayDisplayExternal(now) && (state as? LyricsLoadState.Ready)?.document?.source == LyricsSource.LrcLib) {
            // A duration drift invalidates exact timing, not previously consented text.
            // Keep the text until another explicit authorization, without another request.
            return
        }
        // Navigation/metadata effects may load the first party only. External calls originate
        // exclusively in explicit authorization or explicit retry of the exact approved recording.
        load(track,forceRefresh = false,requestExternal = false)
    }

    fun retry() {
        val track = currentLyricsTrack() ?: return
        load(track,forceRefresh = true,requestExternal = publicRecording()?.let { it == approvedRecording } == true)
    }

    private fun load(track: LyricsTrack, forceRefresh: Boolean, requestExternal: Boolean) {
        val queue = session.currentTrack
        val version = ++loadVersion
        currentTrack = track
        loadedQueueKey = queue?.key
        trackKey = track.cacheKey
        loadJob?.cancel()
        state = LyricsLoadState.Loading
        loadJob = scope.launch {
            if (version != loadVersion || session.currentTrack != queue ||
                !sameRecordingMetadata(currentLyricsTrack(),track)) return@launch
            val recording = publicRecording()
            val allowed = requestExternal && recording != null && recording == approvedRecording && recording.recording == track
            val result = repository.load(track,forceRefresh = forceRefresh,allowExternalFallback = allowed)
            if (version == loadVersion && session.currentTrack == queue && currentTrack == track &&
                sameRecordingMetadata(currentLyricsTrack(),track)) state = result
        }
    }

    internal fun displayedState(): LyricsLoadState {
        // Always observe load state even while metadata is changing, so a paused player
        // does not need another clock tick to expose the new result.
        val loadedState = state
        if (!hasProviderLyricsScope) return LyricsLoadState.NotFound
        val playingTrack = currentLyricsTrack() ?: return LyricsLoadState.NotFound
        if (playingTrack.cacheKey != trackKey || loadedQueueKey != session.currentTrack?.key ||
            !sameRecordingMetadata(playingTrack,currentTrack)) return LyricsLoadState.Loading
        val ready = loadedState as? LyricsLoadState.Ready ?: return loadedState
        if (ready.document.source == LyricsSource.LrcLib && !mayDisplayExternal(publicRecording())) return LyricsLoadState.NotFound
        val queue = session.currentTrack
        val preview = queue?.previewOnly == true || (queue?.media as? MusicMedia.Stream)?.previewOnly == true
        // A preview can start at an unknown origin. An updated recording/duration also invalidates
        // precise external timings. Preserve line text, and never auto-request the external source.
        if (ready.document.hasWordTimings &&
            (preview || (ready.document.source == LyricsSource.LrcLib && playingTrack != currentTrack))) {
            return LyricsLoadState.Ready(ready.document.withoutWordTimings())
        }
        return ready
    }

    fun seekTo(positionMs: Long) {
        session.seekTo(positionMs)
    }

    fun close() {
        loadVersion++
        loadJob?.cancel()
        approvedRecording = null
    }
}

internal fun QueueTrack?.toLyricsTrack(title: String, artist: String, durationMs: Long?): LyricsTrack? {
    val queue = this ?: return null
    val key = queue.key
    // First-party lyrics by known provider ID retain their existing policy. Other external
    // metadata searches require a provider-confirmed public record and separate opt-in.
    if (queue.catalogProvider == Provider.YANDEX && key.startsWith("yandex:")) {
        val rest = key.removePrefix("yandex:")
        val separator = rest.lastIndexOf(':')
        val id = if (separator > 0) rest.substring(0, separator) else rest
        if (id.isNotBlank()) {
            return LyricsTrack(
                title = title,
                artist = artist,
                durationMs = durationMs,
                provider = Provider.YANDEX,
                providerId = id,
                externalLookupPublic = queue.catalogVisibility == CatalogVisibility.PUBLIC,
            )
        }
    }
    if (queue.catalogProvider == null || queue.catalogVisibility != CatalogVisibility.PUBLIC) return null
    return LyricsTrack(title = title, artist = artist, durationMs = durationMs,
        provider = queue.catalogProvider, providerId = key.substringAfter(':').substringBefore(':').takeIf { it.isNotBlank() },
        externalLookupPublic = true)
}

@Composable
internal fun rememberLyricsWorkspaceController(session: MusicSession): LyricsWorkspaceController {
    val repository = rememberLyricsRepository()
    val scope = rememberCoroutineScope()
    val controller = remember(session, repository, scope) {
        LyricsWorkspaceController(session, repository, scope)
    }
    DisposableEffect(controller) {
        onDispose { controller.close() }
    }
    LaunchedEffect(controller, session.currentTrack?.key, session.currentTrack?.catalogProvider,
        session.currentTrack?.catalogVisibility, session.title, session.artist) {
        controller.onTrackChanged()
    }
    return controller
}

/**
 * Ready-to-use lyrics screen for the player. It observes the current track and position from
 * [MusicSession] and seeks the player when a timed line is clicked.
 */
@Composable
internal fun LyricsWorkspaceHost(
    session: MusicSession,
    modifier: Modifier = Modifier,
) {
    LyricsWorkspaceContent(
        session, rememberLyricsWorkspaceController(session), rememberLyricsPresentationStore(), modifier,
    )
}

@Composable
internal fun LyricsWorkspaceContent(
    session: MusicSession,
    controller: LyricsWorkspaceController,
    presentationStore: LyricsPresentationStore,
    modifier: Modifier = Modifier,
) {
    val presentation by presentationStore.mode.collectAsState()
    val visibleState by remember(controller) { derivedStateOf { controller.displayedState() } }
    val canAuthorize by remember(controller) { derivedStateOf { controller.canRequestExternalLyrics } }
    val playbackPosition = remember(session) { { session.status.positionMs } }
    Column(modifier) {
        val visibleDocument = (visibleState as? LyricsLoadState.Ready)?.document
        if (canAuthorize && (visibleDocument == null || visibleDocument.source == LyricsSource.LrcLib)) {
            TextButton(onClick = controller::authorizeExternalLyrics, modifier = Modifier.fillMaxWidth()) {
                Text("Искать в LRCLIB: отправить название, исполнителя и длительность")
            }
        } else if (!controller.hasProviderLyricsScope) {
            Text("Внешний поиск отключён: публичность аудио не подтверждена.")
        }
        LyricsPanel(
            state = visibleState,
            positionMs = 0L,
            positionMsProvider = playbackPosition,
            onSeekTo = controller::seekTo,
            onRetry = controller::retry,
            presentation = presentation,
            onPresentationChange = presentationStore::select,
            modifier = Modifier.weight(1f),
        )
    }
}
