package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Divider
import androidx.compose.material.DropdownMenu
import androidx.compose.material.DropdownMenuItem
import androidx.compose.material.IconButton
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.SoundCloudPlaylist
import com.beykus.beygram.kmp.music.SoundCloudTrack
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import kotlinx.coroutines.*

private fun Lookup<*>.soundCloudDescription(): String = when (this) {
    Lookup.Missing -> "Ничего не найдено."
    Lookup.Unauthorized -> "SoundCloud отклонил анонимный доступ. Попробуйте ещё раз."
    is Lookup.Retry -> when (status) {
        429 -> "SoundCloud ограничил частоту запросов. Попробуйте позже."
        404 -> "Выбранный аудиопоток SoundCloud недоступен. Попробуйте позже."
        else -> "SoundCloud временно недоступен. Попробуйте позже."
    }
    is Lookup.Invalid -> "SoundCloud вернул неподдерживаемый ответ."
    is Lookup.Found -> ""
}

/** Fixed, secret-free user-facing classification from the actual playback resolver. */
internal class SoundCloudResolveFailure(val userMessage: String) : Exception("SoundCloud resolution failed")

private fun Lookup<*>.soundCloudPlaybackDescription(): String = when (this) {
    Lookup.Missing -> "У трека нет доступного полного потока (SNIP/BLOCK)."
    is Lookup.Invalid -> "Не удалось получить ссылку на поток."
    else -> soundCloudDescription()
}

/**
 * Builds the SoundCloud play queue. Every row (including the current one) keeps a non-null
 * [QueueTrack.resolve] so reconnect (`forceFresh = true`) fetches a fresh signed CDN URL and the
 * stream carries the SoundCloud track id (never the generic "stream").
 */
internal fun buildSoundCloudQueue(
    source: List<SoundCloudTrack>,
    currentTrackId: String,
    start: Int,
    stream: com.beykus.beygram.kmp.music.PlaybackStream,
    resolve: suspend (String) -> com.beykus.beygram.kmp.music.PlaybackStream?,
): List<QueueTrack> = source.mapIndexed { index, item ->
    val initial = stream.takeIf { item.id == currentTrackId && index == start }
    buildSoundCloudQueueEntry(item, "soundcloud:${item.id}:$index", initial, resolve)
}

private fun buildSoundCloudQueueEntry(
    item: SoundCloudTrack,
    key: String,
    initial: com.beykus.beygram.kmp.music.PlaybackStream?,
    resolve: suspend (String) -> com.beykus.beygram.kmp.music.PlaybackStream?,
): QueueTrack = QueueTrack(
    key = key,
    catalogProvider = com.beykus.beygram.kmp.music.Provider.SOUNDCLOUD,
    catalogVisibility = item.visibility,
    catalogTrackId = item.id,
    title = item.title,
    artist = item.artist.ifBlank { "SoundCloud" } + if (initial?.previewOnly == true) " · превью 30 с" else "",
    media = initial?.let { stream ->
        MusicMedia.Stream(stream.url, stream.isHls, stream.headers,
            trackId = item.id, previewOnly = stream.previewOnly)
    },
    artworkUrl = item.artworkUrl,
    durationMs = item.durationMs,
    bgMixEligible = false,
    previewOnly = initial?.previewOnly == true,
    resolve = {
        val next = resolve(item.id)
        next?.let { MusicMedia.Stream(it.url, it.isHls, it.headers,
            trackId = item.id, previewOnly = it.previewOnly) }
    },
)

private fun soundCloudDuration(ms: Long?): String {
    if (ms == null || ms <= 0L) return ""
    val totalSeconds = ms / 1000L
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) {
        "$hours:${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    } else {
        "$minutes:${seconds.toString().padStart(2, '0')}"
    }
}

@Composable
internal fun SoundCloudPanel(session: MusicSession, transportOverride: MusicTransport? = null) {
    val runtimeTransport = LocalMusicRuntime.current?.transport
    val transport = transportOverride ?: runtimeTransport ?: session.soundCloudFallbackTransport()
    if (transport == null) {
        Text("SoundCloud недоступен на этой платформе: нет HTTP-движка.")
        return
    }
    val p = workspaceColors()
    val client = remember(session,transport) { session.soundCloudClient(transport) }
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var tracks by remember { mutableStateOf(emptyList<SoundCloudTrack>()) }
    var playlists by remember { mutableStateOf(emptyList<SoundCloudPlaylist>()) }
    var openedPlaylist by remember { mutableStateOf<SoundCloudPlaylist?>(null) }
    var openedPlaylistTracks by remember { mutableStateOf(emptyList<SoundCloudTrack>()) }
    var loadingPlaylistId by remember { mutableStateOf<String?>(null) }
    var resolvingId by remember { mutableStateOf<String?>(null) }

    suspend fun resolveQueuedStream(id: String): com.beykus.beygram.kmp.music.PlaybackStream? {
        val result = withTimeout(30_000) { client.resolveStream(id) }
        return when (result) {
            is Lookup.Found -> result.value
            else -> throw SoundCloudResolveFailure(result.soundCloudPlaybackDescription())
        }
    }

    fun nextCandidate(track: SoundCloudTrack): QueueTrack? = track.takeIf { it.playable }?.let {
        buildSoundCloudQueueEntry(it, "soundcloud:${it.id}:next", initial = null, resolve = ::resolveQueuedStream)
    }

    fun playNextIntent(track: SoundCloudTrack): SoundCloudNextIntent? {
        if (busy || resolvingId != null || loadingPlaylistId != null) return null
        return nextCandidate(track)?.let(session::soundCloudNextIntent)
    }

    fun queueNext(track: SoundCloudTrack, intent: SoundCloudNextIntent) {
        val candidate = nextCandidate(track)
        if (candidate == null || playNextIntent(track) != intent || !session.queueSoundCloudNext(candidate, intent)) {
            note = "Очередь изменилась. Выберите трек ещё раз."
        } else {
            note = "Трек добавлен следующим."
        }
    }

    fun playTrack(track: SoundCloudTrack, queueSource: List<SoundCloudTrack> = listOf(track)) {
        if (resolvingId != null || session.busy || !session.streamSupported) return
        resolvingId = track.id
        note = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { withTimeout(30_000) { client.resolveStream(track.id) } }
                when (result) {
                    is Lookup.Found -> {
                        val stream = result.value
                        val source = queueSource.ifEmpty { listOf(track) }
                        val start = source.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        val queue = buildSoundCloudQueue(source, track.id, start, stream, ::resolveQueuedStream)
                        session.playQueue(queue, start)
                    }
                    else -> note = result.soundCloudPlaybackDescription()
                }
            } catch (_: TimeoutCancellationException) {
                note = "SoundCloud не ответил вовремя. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note = "Не удалось воспроизвести трек."
            } finally {
                resolvingId = null
            }
        }
    }

    fun doSearch() {
        val q = query.trim()
        if (q.isEmpty() || busy) return
        busy = true
        note = ""
        scope.launch {
            try {
                val tracksResult = withTimeout(25_000) { client.searchTracks(q, limit = 30) }
                val playlistsResult = withTimeout(25_000) { client.searchPlaylists(q, limit = 20) }
                tracks = (tracksResult as? Lookup.Found)?.value.orEmpty()
                playlists = (playlistsResult as? Lookup.Found)?.value.orEmpty()
                openedPlaylist = null
                openedPlaylistTracks = emptyList()
                if (tracksResult !is Lookup.Found && playlistsResult !is Lookup.Found) {
                    note = tracksResult.soundCloudDescription()
                } else if (tracks.isEmpty() && playlists.isEmpty()) {
                    note = "Ничего не найдено."
                }
            } catch (_: TimeoutCancellationException) {
                note = "Запрос не успел завершиться. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note = "Не удалось выполнить запрос к SoundCloud."
            } finally {
                busy = false
            }
        }
    }

    fun openPlaylist(playlist: SoundCloudPlaylist) {
        if (loadingPlaylistId != null) return
        loadingPlaylistId = playlist.id
        note = ""
        scope.launch {
            try {
                when (val result = withTimeout(25_000) { client.playlist(playlist.id) }) {
                    is Lookup.Found -> {
                        openedPlaylist = result.value
                        openedPlaylistTracks = result.value.tracks
                    }
                    Lookup.Missing, Lookup.Unauthorized, is Lookup.Retry, is Lookup.Invalid ->
                        note = result.soundCloudDescription()
                }
            } catch (_: TimeoutCancellationException) {
                note = "Плейлист не загрузился вовремя. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note = "Не удалось загрузить плейлист."
            } finally {
                loadingPlaylistId = null
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (LocalCompactMusicLayout.current) {
            CompactMusicSearch(
                query = query,
                setQuery = { query = it },
                enabled = !busy && resolvingId == null,
                submit = { doSearch() },
                tag = "soundCloudQuery",
            )
            Text(
                if (busy) "Ищем в SoundCloud…" else "SoundCloud · Треки и плейлисты без входа",
                color = p.muted, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
            if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.body2)
        } else {
            ProviderWorkspaceCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.linearGradient(
                                listOf(Color(0xff1f1208), Color(0xff5c2408), Color(0xffff5500)),
                            ),
                        )
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "SOUNDCLOUD · АНОНИМНЫЙ ДОСТУП",
                        color = Color(0xffffd6c2),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                    )
                    Text(
                        "Музыка SoundCloud",
                        color = Color.White,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                    Text(
                        "Поиск треков и плейлистов, HLS и progressive-потоки. Вход и ручной ввод токена не нужны.",
                        color = Color.White.copy(alpha = 0.88f),
                        style = MaterialTheme.typography.body2,
                    )
                }
            }

            ProviderWorkspaceCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            enabled = !busy && resolvingId == null,
                            label = { Text("Трек, исполнитель или плейлист") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { if (!busy && resolvingId == null && query.isNotBlank()) doSearch() }),
                            shape = RoundedCornerShape(workspaceGeometry().buttonRadius),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("soundCloudQuery")
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.Enter) {
                                        if (!busy && resolvingId == null && query.isNotBlank()) doSearch()
                                        true
                                    } else false
                                },
                        )
                        Button(
                            enabled = !busy && resolvingId == null && query.isNotBlank(),
                            onClick = { doSearch() },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                backgroundColor = Color(0xffff5500),
                                contentColor = Color.White,
                            ),
                        ) { Text(if (busy) "Ищем…" else "Найти", fontWeight = FontWeight.SemiBold) }
                    }
                    if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.body2)
                }
            }
        }

        if (!session.streamSupported) {
            Text(
                "Воспроизведение потоков не поддерживается этим аудио-бэкендом.",
                style = MaterialTheme.typography.caption,
            )
        }

        val playlist = openedPlaylist
        if (playlist != null) {
            ProviderWorkspaceCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                playlist.title,
                                style = MaterialTheme.typography.h6,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                listOfNotNull(
                                    playlist.artist.takeIf { it.isNotBlank() },
                                    "${playlist.trackCount} треков",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.caption,
                                color = p.text.copy(alpha = 0.7f),
                            )
                        }
                        TextButton(onClick = {
                            openedPlaylist = null
                            openedPlaylistTracks = emptyList()
                        }) { Text("К результатам", color = p.accentInk) }
                    }
                }
            }
            SoundCloudTrackCard(
                title = "Плейлист",
                tracks = openedPlaylistTracks,
                canPlay = session.streamSupported,
                busy = session.busy || busy,
                resolvingId = resolvingId,
                emptyText = "В плейлисте нет доступных треков.",
                onPlay = { track -> playTrack(track, openedPlaylistTracks) },
                playNextIntent = ::playNextIntent,
                onPlayNext = ::queueNext,
            )
        } else {
            if (tracks.isNotEmpty()) {
                SoundCloudTrackCard(
                    title = "Треки",
                    tracks = tracks,
                    canPlay = session.streamSupported,
                    busy = session.busy || busy,
                    resolvingId = resolvingId,
                    emptyText = "Треки не найдены.",
                    onPlay = { track -> playTrack(track, tracks) },
                    playNextIntent = ::playNextIntent,
                    onPlayNext = ::queueNext,
                )
            }
            if (playlists.isNotEmpty()) {
                Text(
                    "ПЛЕЙЛИСТЫ",
                    color = p.text.copy(alpha = 0.65f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                ProviderWorkspaceCard(
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(vertical = 4.dp)) {
                        playlists.forEachIndexed { index, item ->
                            key(item.id) {
                                if (index > 0) Divider(
                                    color = p.text.copy(alpha = 0.08f),
                                    modifier = Modifier.padding(start = 70.dp),
                                )
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clickable(enabled = loadingPlaylistId == null) { openPlaylist(item) }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(
                                        Modifier
                                            .size(44.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                            .background(Color(0xffff5500).copy(alpha = 0.16f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text("≡", color = Color(0xffff7a33), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            item.title,
                                            style = MaterialTheme.typography.subtitle1,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            listOfNotNull(
                                                item.artist.takeIf { it.isNotBlank() },
                                                "${item.trackCount} треков",
                                                if (item.isAlbum) "альбом" else null,
                                            ).joinToString(" · "),
                                            style = MaterialTheme.typography.caption,
                                            color = p.text.copy(alpha = 0.7f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    if (loadingPlaylistId == item.id) {
                                        Text("Загрузка…", style = MaterialTheme.typography.caption, color = p.accentInk)
                                    } else {
                                        TextButton(
                                            enabled = loadingPlaylistId == null,
                                            onClick = { openPlaylist(item) },
                                        ) { Text("Открыть", color = p.accentInk, fontWeight = FontWeight.SemiBold) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (tracks.isEmpty() && playlists.isEmpty() && !busy && note.isBlank()) {
                Text(
                    "Введите запрос, чтобы найти треки и плейлисты SoundCloud.",
                    style = MaterialTheme.typography.body2,
                    color = p.text.copy(alpha = 0.7f),
                )
            }
        }
    }
}

@Composable
private fun SoundCloudTrackCard(
    title: String,
    tracks: List<SoundCloudTrack>,
    canPlay: Boolean,
    busy: Boolean,
    resolvingId: String?,
    emptyText: String,
    onPlay: (SoundCloudTrack) -> Unit,
    playNextIntent: (SoundCloudTrack) -> SoundCloudNextIntent?,
    onPlayNext: (SoundCloudTrack, SoundCloudNextIntent) -> Unit,
) {
    val p = workspaceColors()
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            title.uppercase(),
            color = p.text.copy(alpha = 0.65f),
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        ProviderWorkspaceCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (tracks.isEmpty()) {
                Text(
                    emptyText,
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.body2,
                    color = p.text.copy(alpha = 0.7f),
                )
            } else {
                Column(Modifier.padding(vertical = 4.dp)) {
                    tracks.forEachIndexed { index, track ->
                        key(track.id) {
                            if (index > 0) {
                                Divider(color = p.text.copy(alpha = 0.08f), modifier = Modifier.padding(start = 70.dp))
                            }
                            SoundCloudTrackRow(
                                track = track,
                                canPlay = canPlay,
                                busy = busy,
                                resolving = resolvingId == track.id,
                                onPlay = { onPlay(track) },
                                nextIntent = playNextIntent(track),
                                onPlayNext = { intent -> onPlayNext(track, intent) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SoundCloudTrackRow(
    track: SoundCloudTrack,
    canPlay: Boolean,
    busy: Boolean,
    resolving: Boolean,
    onPlay: () -> Unit,
    nextIntent: SoundCloudNextIntent?,
    onPlayNext: (SoundCloudNextIntent) -> Unit,
) {
    val p = workspaceColors()
    val enabled = canPlay && !busy && !resolving && track.playable
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (enabled) Modifier.clickable(onClick = onPlay) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color(0xffff5500).copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("☁", color = Color(0xffff7a33), fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.subtitle1,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                listOfNotNull(
                    track.artist.takeIf { it.isNotBlank() },
                    track.genre?.takeIf { it.isNotBlank() },
                ).joinToString(" · "),
                style = MaterialTheme.typography.caption,
                color = p.text.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val duration = soundCloudDuration(track.durationMs)
            if (duration.isNotBlank()) {
                Text(duration, style = MaterialTheme.typography.caption, color = p.muted)
            }
        }
        if (canPlay) {
            if (nextIntent != null && !resolving) {
                var menuIntent by remember(track.id, nextIntent.owner) { mutableStateOf<SoundCloudNextIntent?>(null) }
                Box {
                    IconButton(
                        enabled = !busy,
                        onClick = { menuIntent = nextIntent },
                        modifier = Modifier.size(36.dp)
                            .testTag("soundCloudNextMenu-${track.id}")
                            .semantics { contentDescription = "Действия с треком SoundCloud" },
                    ) { Text("⋯", color = p.accentInk) }
                    val captured = menuIntent
                    DropdownMenu(
                        expanded = captured != null && captured == nextIntent,
                        onDismissRequest = { menuIntent = null },
                    ) {
                        DropdownMenuItem(onClick = {
                            menuIntent = null
                            if (captured != null) onPlayNext(captured)
                        }) { Text("Играть следующим") }
                    }
                }
            }
            if (track.playable) {
                TextButton(enabled = !busy && !resolving, onClick = onPlay) {
                    Text(if (resolving) "Загрузка…" else "Слушать", color = p.accentInk, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Text("Недоступно", style = MaterialTheme.typography.caption, color = p.muted)
            }
        }
    }
}
