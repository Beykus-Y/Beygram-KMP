package com.beykus.beygram.kmp.music.lyrics.ui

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
import com.beykus.beygram.kmp.QueueTrack
import com.beykus.beygram.kmp.YandexTokensStore
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Provider
import com.beykus.beygram.kmp.music.lyrics.LrcLibLyricsProvider
import com.beykus.beygram.kmp.music.lyrics.LyricsCache
import com.beykus.beygram.kmp.music.lyrics.LyricsLoadState
import com.beykus.beygram.kmp.music.lyrics.LyricsRepository
import com.beykus.beygram.kmp.music.lyrics.LyricsTrack
import com.beykus.beygram.kmp.music.lyrics.YandexLyricsProvider
import com.beykus.beygram.kmp.newMusicHttpEngine
import com.beykus.beygram.kmp.rememberPlatformYandexTokensStore
import com.beykus.beygram.kmp.yandexMusicConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Creates the lyrics repository from the project's existing Yandex configuration (`SIGN_KEY` from
 * build config / desktop environment), the stored OAuth token and the platform disk cache.
 */
// Process-wide transport/repository: switching tabs or closing a lyrics panel must not recreate
// the HTTP client or drop the lyrics cache. The app-lifetime transport comes from MusicRuntime
// when available; otherwise one shared transport lives for the process.
private val sharedLyricsTransport: MusicTransport? by lazy { newMusicHttpEngine()?.let(::MusicTransport) }
private var sharedLyricsRepository: LyricsRepository? = null

@Composable
fun rememberLyricsRepository(): LyricsRepository {
    val runtimeTransport = com.beykus.beygram.kmp.LocalMusicRuntime.current?.transport
    val config = remember { yandexMusicConfig() }
    val tokenStore: YandexTokensStore = rememberPlatformYandexTokensStore()
    val disk = rememberPlatformLyricsDiskStorage()
    return remember(runtimeTransport, config, tokenStore, disk) {
        sharedLyricsRepository ?: run {
            val transport = runtimeTransport ?: sharedLyricsTransport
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
            LyricsRepository(primary = primary, fallback = fallback, cache = cache).also { sharedLyricsRepository = it }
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
        loadJob = scope.launch {
            val result = repository.load(track)
            if (trackKey == key && currentTrack == track) state = result
        }
    }

    fun retry() {
        val track = currentTrack ?: currentLyricsTrack() ?: return
        val key = track.cacheKey
        currentTrack = track
        trackKey = key
        loadJob?.cancel()
        state = LyricsLoadState.Loading
        loadJob = scope.launch {
            val result = repository.load(track, forceRefresh = true)
            if (trackKey == key && currentTrack == track) state = result
        }
    }

    fun seekTo(positionMs: Long) {
        session.seekTo(positionMs)
    }

    fun close() {
        loadJob?.cancel()
    }
}

private fun QueueTrack?.toLyricsTrack(title: String, artist: String, durationMs: Long?): LyricsTrack {
    val key = this?.key.orEmpty()
    if (key.startsWith("yandex:")) {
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
            )
        }
    }
    return LyricsTrack(title = title, artist = artist, durationMs = durationMs)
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
    LaunchedEffect(controller, session.currentTrack?.key, session.title, session.artist) {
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
    LyricsPanel(
        state = controller.state,
        positionMs = 0L,
        positionMsProvider = { session.status.positionMs },
        onSeekTo = controller::seekTo,
        onRetry = controller::retry,
        modifier = modifier,
    )
}
