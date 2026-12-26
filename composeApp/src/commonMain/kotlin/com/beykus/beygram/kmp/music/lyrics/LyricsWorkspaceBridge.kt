package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.TextButton
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.MusicSession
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
    private var loadJob: Job? = null
    private var approvedPublicTrackKey: String? by mutableStateOf(null)

    val canRequestExternalLyrics: Boolean
        get() = session.currentTrack?.let { it.catalogProvider != null && it.catalogVisibility == CatalogVisibility.PUBLIC } == true &&
            !externalAuthorized
    private val externalAuthorized: Boolean
        get() = session.currentTrack?.let { it.catalogProvider != null && it.catalogVisibility == CatalogVisibility.PUBLIC &&
            it.key == approvedPublicTrackKey } == true
    val hasProviderLyricsScope: Boolean
        get() = session.currentTrack?.catalogProvider == Provider.YANDEX ||
            session.currentTrack?.let { it.catalogProvider != null && it.catalogVisibility == CatalogVisibility.PUBLIC } == true

    fun authorizeExternalLyrics() {
        if (!canRequestExternalLyrics) return
        approvedPublicTrackKey = session.currentTrack?.key
        retry()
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
        if (approvedPublicTrackKey != session.currentTrack?.key || session.currentTrack?.catalogVisibility != CatalogVisibility.PUBLIC) {
            approvedPublicTrackKey = null
        }
        if (track == null) {
            loadJob?.cancel()
            currentTrack = null
            trackKey = null
            state = LyricsLoadState.NotFound
            return
        }
        val key = track.cacheKey
        if (key == trackKey && currentTrack == track && state !is LyricsLoadState.Loading) return
        currentTrack = track
        trackKey = key
        loadJob?.cancel()
        state = LyricsLoadState.Loading
        val queue = session.currentTrack
        val approved = externalAuthorized
        loadJob = scope.launch {
            if (session.currentTrack != queue) return@launch
            val result = repository.load(track, allowExternalFallback = approved)
            if (session.currentTrack == queue && trackKey == key && currentTrack == track) state = result
        }
    }

    fun retry() {
        val track = currentLyricsTrack() ?: return
        val key = track.cacheKey
        currentTrack = track
        trackKey = key
        loadJob?.cancel()
        state = LyricsLoadState.Loading
        val queue = session.currentTrack
        val approved = externalAuthorized
        loadJob = scope.launch {
            if (session.currentTrack != queue) return@launch
            val result = repository.load(track, forceRefresh = true, allowExternalFallback = approved)
            if (session.currentTrack == queue && trackKey == key && currentTrack == track) state = result
        }
    }

    fun seekTo(positionMs: Long) {
        session.seekTo(positionMs)
    }

    fun close() {
        loadJob?.cancel()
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
    val controller = rememberLyricsWorkspaceController(session)
    Column(modifier) {
        if (controller.canRequestExternalLyrics && controller.state !is LyricsLoadState.Ready) {
            TextButton(onClick = controller::authorizeExternalLyrics, modifier = Modifier.fillMaxWidth()) {
                Text("Искать в LRCLIB: отправить название, исполнителя и длительность")
            }
        } else if (!controller.hasProviderLyricsScope) {
            Text("Внешний поиск отключён: публичность аудио не подтверждена.")
        }
        LyricsPanel(
            state = when {
                !controller.hasProviderLyricsScope -> LyricsLoadState.NotFound
                controller.currentLyricsTrack()?.cacheKey != controller.trackKey -> LyricsLoadState.Loading
                else -> controller.state
            },
            positionMs = 0L,
            positionMsProvider = { session.status.positionMs },
            onSeekTo = controller::seekTo,
            onRetry = controller::retry,
            modifier = Modifier.weight(1f),
        )
    }
}
