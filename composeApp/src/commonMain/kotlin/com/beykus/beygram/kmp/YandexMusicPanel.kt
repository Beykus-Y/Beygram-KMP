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
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.OutlinedTextField
import androidx.compose.material.Surface
import androidx.compose.material.Text
import androidx.compose.material.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Track
import com.beykus.beygram.kmp.music.YandexDeviceCode
import com.beykus.beygram.kmp.music.YandexMusic
import com.beykus.beygram.kmp.music.YandexOAuth
import com.beykus.beygram.kmp.music.YandexPollOutcome
import com.beykus.beygram.kmp.music.YandexRadio
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.music.YandexWave
import com.beykus.beygram.kmp.music.YandexWaveBatch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.random.Random

private fun Lookup<*>.catalogDescription(): String = when (this) {
    Lookup.Missing -> "Ничего не найдено."
    Lookup.Unauthorized -> "Нужен вход в Яндекс Музыку."
    is Lookup.Retry -> "Сервис временно недоступен. Попробуйте позже."
    is Lookup.Invalid -> "Сервис вернул неподдерживаемый ответ."
    is Lookup.Found -> ""
}

private fun newDeviceId(): String {
    val a = Random.nextInt(1, Int.MAX_VALUE).toString(16)
    val b = Random.nextInt(1, Int.MAX_VALUE).toString(16)
    return "beygram-kmp-$a$b"
}

@Composable
internal fun YandexMusicPanel(session: MusicSession) {
    val transport = remember { newMusicHttpEngine()?.let(::MusicTransport) }
    DisposableEffect(transport) { onDispose { transport?.close() } }
    if (transport == null) {
        Text("Catalog access is not available on this platform yet.")
        return
    }
    val p = workspaceColors()
    val config = remember { yandexMusicConfig() }
    if (!config.isOAuthConfigured) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colors.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Яндекс Музыка", style = MaterialTheme.typography.h6, fontWeight = FontWeight.Bold)
                Text(
                    "Вход в Яндекс Музыку не настроен в этой сборке.",
                    style = MaterialTheme.typography.subtitle1,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "Укажите OAUTH_CLIENT_ID, OAUTH_CLIENT_SECRET, MP3_SALT и SIGN_KEY в окружении сборки или запуска.",
                    style = MaterialTheme.typography.body2,
                    color = p.text.copy(alpha = 0.72f),
                )
            }
        }
        return
    }

    val scope = rememberCoroutineScope()
    val oauth = remember(transport) { YandexOAuth(transport) }
    val tokenStore = rememberPlatformYandexTokensStore()
    val tokensState = remember(tokenStore) { mutableStateOf(tokenStore.read()) }
    val tokens = tokensState.value
    fun updateTokens(next: YandexTokens?) {
        tokensState.value = next
        tokenStore.write(next)
    }
    val api = remember(transport, config) {
        YandexMusic(transport, config, { tokensState.value?.accessToken })
    }
    val radio = remember(transport) {
        YandexRadio(transport) { tokensState.value?.accessToken }
    }
    val openUrl = rememberExternalUrlOpener()
    val deviceId = remember { newDeviceId() }

    var pending by remember { mutableStateOf<YandexDeviceCode?>(null) }
    var authBusy by remember { mutableStateOf(false) }
    var authNote by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Track>()) }
    var searchBusy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var resolving by remember { mutableStateOf<kotlin.String?>(null) }
    var waveTracks by remember { mutableStateOf(emptyList<Track>()) }
    var waveSessionId by remember { mutableStateOf<String?>(null) }
    var waveQueue by remember { mutableStateOf(emptyList<String>()) }
    var waveBusy by remember { mutableStateOf(false) }
    var waveNote by remember { mutableStateOf("") }

    suspend fun refreshSession(): Boolean {
        val current = tokensState.value ?: return false
        val refreshToken = current.refreshToken ?: return false
        return try {
            when (val res = withTimeout(18_000) { oauth.refresh(config, refreshToken) }) {
                is Lookup.Found -> {
                    updateTokens(res.value)
                    true
                }
                Lookup.Unauthorized -> {
                    updateTokens(null)
                    false
                }
                else -> false
            }
        } catch (_: TimeoutCancellationException) {
            false
        }
    }

    fun startSignIn() {
        if (authBusy || pending != null) return
        authBusy = true
        authNote = ""
        scope.launch {
            try {
                when (val res = withTimeout(18_000) { oauth.requestDeviceCode(config, deviceId) }) {
                    is Lookup.Found -> {
                        pending = res.value
                        authNote = ""
                    }
                    Lookup.Unauthorized -> authNote = "Яндекс отклонил ключи OAuth этой сборки."
                    Lookup.Missing, is Lookup.Retry -> authNote = "Сервис входа временно недоступен. Попробуйте позже."
                    is Lookup.Invalid -> authNote = "Не удалось начать вход. Проверьте ключи OAuth в окружении сборки."
                }
            } catch (_: TimeoutCancellationException) {
                authNote = "Запрос входа не успел завершиться. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                authNote = "Не удалось начать вход в Яндекс Музыку."
            } finally {
                authBusy = false
            }
        }
    }

    fun doSearch() {
        val q = query.trim()
        if (q.isEmpty() || searchBusy) return
        searchBusy = true
        note = ""
        scope.launch {
            try {
                var res = withTimeout(18_000) { api.search(q) }
                if (res is Lookup.Unauthorized) {
                    val refreshed = refreshSession()
                    if (refreshed) res = withTimeout(18_000) { api.search(q) }
                    else note = if (tokensState.value == null) "Сессия истекла. Войдите снова." else "Не удалось обновить сессию. Попробуйте ещё раз или войдите снова."
                }
                when (res) {
                    is Lookup.Found -> {
                        results = res.value.take(30)
                        note = if (results.isEmpty()) "Ничего не найдено." else ""
                    }
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry ->
                        note = if (note.isBlank()) res.catalogDescription() else note
                    Lookup.Unauthorized -> note = "Сессия истекла. Войдите снова."
                }
            } catch (_: TimeoutCancellationException) {
                note = "Запрос не успел завершиться. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                note = "Не удалось выполнить запрос."
            } finally {
                searchBusy = false
            }
        }
    }

    fun playTrack(track: Track, queueSource: List<Track>, report: (String) -> Unit) {
        if (resolving != null || session.busy) return
        resolving = track.id.id
        report("")
        scope.launch {
            try {
                var res = withTimeout(25_000) { api.resolve(track.id) }
                if (res is Lookup.Unauthorized) {
                    val refreshed = refreshSession()
                    if (refreshed) res = withTimeout(25_000) { api.resolve(track.id) }
                    else report(if (tokensState.value == null) "Сессия истекла. Войдите снова." else "Не удалось обновить сессию. Войдите снова.")
                }
                when (res) {
                    is Lookup.Found -> {
                        val stream = res.value
                        val source = queueSource.ifEmpty { listOf(track) }
                        val start = source.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                        val queue = source.mapIndexed { index, item ->
                            val isCurrent = item.id == track.id && index == start
                            QueueTrack(
                                key = "yandex:${item.id.id}:$index",
                                title = item.title,
                                artist = item.artist + if (isCurrent && stream.previewOnly) " · preview" else "",
                                media = if (isCurrent) MusicMedia.Stream(stream.url, stream.isHls) else null,
                                durationMs = item.durationMs,
                                bgMixEligible = false,
                                resolve = if (isCurrent) null else {
                                    {
                                        val next = withTimeout(25_000) { api.resolve(item.id) }
                                        if (next is Lookup.Found) MusicMedia.Stream(next.value.url, next.value.isHls) else null
                                    }
                                },
                            )
                        }
                        session.playQueue(queue, start)
                    }
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry ->
                        if (res !is Lookup.Unauthorized) report(res.catalogDescription())
                    Lookup.Unauthorized -> report("Сессия истекла. Войдите снова.")
                }
            } catch (_: TimeoutCancellationException) {
                report("Не удалось получить поток. Попробуйте ещё раз.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                report("Не удалось воспроизвести трек.")
            } finally {
                resolving = null
            }
        }
    }

    fun loadWave(more: Boolean) {
        if (waveBusy) return
        waveBusy = true
        waveNote = ""
        scope.launch {
            try {
                suspend fun requestBatch(): Lookup<YandexWaveBatch> {
                    val sessionId = waveSessionId
                    return if (!more || sessionId == null) {
                        withTimeout(18_000) { radio.startMyWave(waveQueue) }
                    } else {
                        withTimeout(18_000) { radio.next(sessionId, waveQueue) }
                    }
                }
                var res = requestBatch()
                if (res is Lookup.Unauthorized) {
                    val refreshed = refreshSession()
                    if (refreshed) res = requestBatch()
                    else waveNote = if (tokensState.value == null) "Сессия истекла. Войдите снова." else "Не удалось обновить сессию. Войдите снова."
                }
                when (res) {
                    is Lookup.Found -> {
                        val batch = res.value
                        val heard = waveTracks.map { it.id }.toSet()
                        val fresh = batch.tracks
                            .filter { it.id !in heard && YandexWave.queueId(it) !in waveQueue }
                            .distinctBy { it.id }
                        if (more) {
                            waveTracks = waveTracks + fresh
                            waveNote = if (fresh.isEmpty()) "Новых треков пока нет." else ""
                        } else {
                            waveTracks = batch.tracks.distinctBy { it.id }
                            waveNote = if (waveTracks.isEmpty()) "Волна пока не вернула треки." else ""
                        }
                        waveQueue = (waveQueue + batch.tracks.map { YandexWave.queueId(it) })
                            .distinct()
                            .takeLast(YandexWave.QUEUE_HINT)
                        waveSessionId = batch.sessionId?.takeIf { !batch.unknownSession && !batch.terminated }
                        if (batch.unknownSession || batch.terminated) {
                            waveNote = (if (waveNote.isBlank()) "" else waveNote + " ") +
                                "Сессия волны завершена; следующая загрузка начнёт новую."
                        }
                    }
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry ->
                        if (waveNote.isBlank()) waveNote = res.catalogDescription()
                    Lookup.Unauthorized -> waveNote = "Сессия истекла. Войдите снова."
                }
            } catch (_: TimeoutCancellationException) {
                waveNote = "Волна не ответила вовремя. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                waveNote = "Не удалось загрузить волну."
            } finally {
                waveBusy = false
            }
        }
    }

    // Auto-poll the device code while it is pending. slow_down increases the interval, 429 honours Retry-After.
    LaunchedEffect(pending) {
        val code = pending ?: return@LaunchedEffect
        var intervalMs = code.intervalSec.coerceAtLeast(1) * 1000L
        var remainingMs = code.expiresInSec.coerceAtLeast(1) * 1000L
        authNote = "Ожидание подтверждения на странице Яндекса…"
        while (isActive && remainingMs > 0L && pending == code) {
            val wait = minOf(intervalMs, remainingMs)
            delay(wait)
            remainingMs -= wait
            if (remainingMs <= 0L) break
            val outcome = try {
                oauth.pollToken(config, code.deviceCode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                YandexPollOutcome.NetworkError
            }
            when (outcome) {
                is YandexPollOutcome.Tokens -> {
                    updateTokens(outcome.tokens)
                    results = emptyList()
                    note = ""
                    waveTracks = emptyList()
                    waveSessionId = null
                    waveQueue = emptyList()
                    waveNote = ""
                    authNote = ""
                    pending = null
                    break
                }
                YandexPollOutcome.Pending -> authNote = "Ожидание подтверждения на странице Яндекса…"
                YandexPollOutcome.SlowDown -> {
                    intervalMs += 5_000L
                    authNote = "Яндекс попросил опрашивать реже; ждём дольше…"
                }
                YandexPollOutcome.AccessDenied -> {
                    authNote = "Вход отклонён на странице Яндекса."
                    pending = null
                    break
                }
                YandexPollOutcome.Expired -> {
                    authNote = "Код входа истёк. Начните вход заново."
                    pending = null
                    break
                }
                YandexPollOutcome.NetworkError -> authNote = "Ошибка сети при проверке входа; повторяем…"
                is YandexPollOutcome.Failed -> {
                    val status = outcome.status
                    if (status == 429) {
                        val seconds = outcome.retryAfter?.trim()?.toLongOrNull() ?: 5L
                        intervalMs = maxOf(intervalMs, seconds.coerceIn(1L, 60L) * 1000L)
                        authNote = "Яндекс попросил подождать перед следующей проверкой…"
                    } else if (status == 401 || status == 403) {
                        authNote = "Не удалось войти. Начните вход заново."
                        pending = null
                        break
                    } else if (status != null && status in 500..599) {
                        authNote = "Сервис входа временно недоступен; повторяем…"
                    } else {
                        authNote = "Не удалось войти (код ответа ${status ?: "—"})."
                        pending = null
                        break
                    }
                }
            }
        }
        if (isActive && pending == code && remainingMs <= 0L) {
            authNote = "Код входа истёк. Начните вход заново."
            pending = null
        }
    }

    if (tokens == null) {
        val code = pending
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colors.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Яндекс Музыка", style = MaterialTheme.typography.h6, fontWeight = FontWeight.Bold)
                if (code == null) {
                    Text(
                        "Подключите аккаунт через OAuth device flow для поиска треков и «Моей волны».",
                        style = MaterialTheme.typography.body2,
                        color = p.text.copy(alpha = 0.75f),
                    )
                    Button(
                        enabled = !authBusy,
                        onClick = { startSignIn() },
                        shape = CircleShape,
                    ) {
                        Text(if (authBusy) "Начинаем вход…" else "Войти в Яндекс Музыку", fontWeight = FontWeight.SemiBold)
                    }
                    if (authNote.isNotBlank()) Text(authNote, style = MaterialTheme.typography.body2)
                } else {
                    Text("Откройте страницу Яндекса и введите код:", style = MaterialTheme.typography.body2)
                    Text(code.verificationUrl, style = MaterialTheme.typography.caption, color = p.accentInk)
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colors.primary.copy(alpha = 0.1f))
                            .padding(vertical = 14.dp, horizontal = 18.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            code.userCode,
                            style = MaterialTheme.typography.h4,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 3.sp,
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = {
                                if (!openUrl(code.verificationUrl)) {
                                    authNote = "Не удалось открыть браузер. Откройте ссылку вручную: ${code.verificationUrl}"
                                }
                            },
                            shape = CircleShape,
                        ) { Text("Открыть страницу") }
                        OutlinedButton(
                            onClick = {
                                authNote = "Вход отменён."
                                pending = null
                            },
                            shape = CircleShape,
                        ) { Text("Отмена") }
                    }
                    Text(authNote.ifBlank { "Ожидание подтверждения…" }, style = MaterialTheme.typography.caption)
                }
            }
        }
        return
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .background(
                        Brush.linearGradient(
                            listOf(Color(0xff2c1f33), Color(0xff5b2a47), Color(0xff84423b)),
                        ),
                    )
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "ЯНДЕКС МУЗЫКА · МОЯ ВОЛНА",
                        color = Color(0xffffd180),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                    )
                    TextButton(
                        enabled = !searchBusy && !waveBusy && resolving == null,
                        onClick = {
                            updateTokens(null)
                            pending = null
                            authNote = ""
                            query = ""
                            results = emptyList()
                            note = ""
                            waveTracks = emptyList()
                            waveSessionId = null
                            waveQueue = emptyList()
                            waveNote = ""
                        },
                    ) { Text("Выйти", color = Color.White.copy(alpha = 0.88f)) }
                }
                Text(
                    "Персональный поток",
                    color = Color.White,
                    fontSize = 22.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        enabled = !waveBusy && !searchBusy && resolving == null,
                        onClick = { loadWave(more = false) },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            backgroundColor = Color(0xffffcc00),
                            contentColor = Color(0xff1a1610),
                        ),
                    ) { Text(if (waveBusy && waveTracks.isEmpty()) "Загружаем…" else "Моя волна", fontWeight = FontWeight.Bold) }
                    if (waveTracks.isNotEmpty()) {
                        OutlinedButton(
                            enabled = !waveBusy && !searchBusy && resolving == null,
                            onClick = { loadWave(more = true) },
                            shape = CircleShape,
                            colors = ButtonDefaults.outlinedButtonColors(
                                backgroundColor = Color.White.copy(alpha = 0.14f),
                                contentColor = Color.White,
                            ),
                        ) { Text(if (waveBusy) "Загружаем…" else "Ещё треки") }
                    }
                }
                if (waveNote.isNotBlank()) Text(waveNote, color = Color.White.copy(alpha = 0.88f), style = MaterialTheme.typography.body2)
            }
        }

        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colors.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(20.dp)),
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
                        enabled = !searchBusy && resolving == null,
                        label = { Text("Исполнитель или трек") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f),
                    )
                    Button(
                        enabled = !searchBusy && !waveBusy && resolving == null && query.isNotBlank(),
                        onClick = { doSearch() },
                        shape = CircleShape,
                    ) { Text(if (searchBusy) "Ищем…" else "Найти") }
                }
                if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.body2)
            }
        }

        if (!session.streamSupported) {
            Text(
                "Воспроизведение потоков не поддерживается этим аудио-бэкендом.",
                style = MaterialTheme.typography.caption,
            )
        }

        if (results.isNotEmpty()) {
            YandexTrackCard(
                title = "Результаты поиска",
                tracks = results,
                canPlay = session.streamSupported,
                busy = session.busy || searchBusy || waveBusy,
                resolvingId = resolving,
                onPlay = { track -> playTrack(track, results) { note = it } },
            )
        }

        if (waveTracks.isNotEmpty()) {
            YandexTrackCard(
                title = "Моя волна",
                tracks = waveTracks,
                canPlay = session.streamSupported,
                busy = session.busy || searchBusy || waveBusy,
                resolvingId = resolving,
                onPlay = { track -> playTrack(track, waveTracks) { waveNote = it } },
            )
        }
    }
}

@Composable
private fun YandexTrackCard(
    title: String,
    tracks: List<Track>,
    canPlay: Boolean,
    busy: Boolean,
    resolvingId: String?,
    onPlay: (Track) -> Unit,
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
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colors.surface,
            modifier = Modifier
                .fillMaxWidth()
                .border(1.dp, p.text.copy(alpha = 0.1f), RoundedCornerShape(20.dp)),
        ) {
            Column(Modifier.padding(vertical = 4.dp)) {
                tracks.forEachIndexed { index, track ->
                    key(track.id) {
                        if (index > 0) {
                            Divider(color = p.text.copy(alpha = 0.08f), modifier = Modifier.padding(start = 70.dp))
                        }
                        YandexTrackRow(
                            track = track,
                            canPlay = canPlay,
                            busy = busy,
                            resolving = resolvingId == track.id.id,
                            onPlay = { onPlay(track) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun YandexTrackRow(
    track: Track,
    canPlay: Boolean,
    busy: Boolean,
    resolving: Boolean,
    onPlay: () -> Unit,
) {
    val p = workspaceColors()
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (canPlay && !busy && !resolving) Modifier.clickable(onClick = onPlay) else Modifier)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colors.primary.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text("♫", color = p.accentInk, fontSize = 18.sp, fontWeight = FontWeight.Bold)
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
                track.artist,
                style = MaterialTheme.typography.caption,
                color = p.text.copy(alpha = 0.7f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (canPlay) {
            TextButton(enabled = !busy && !resolving, onClick = onPlay) {
                Text(if (resolving) "Загрузка…" else "Play", color = p.accentInk, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
