package com.beykus.beygram.kmp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.Button
import androidx.compose.material.ButtonDefaults
import androidx.compose.material.CircularProgressIndicator
import androidx.compose.material.Divider
import androidx.compose.material.MaterialTheme
import androidx.compose.material.OutlinedButton
import androidx.compose.material.OutlinedTextField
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.music.Lookup
import com.beykus.beygram.kmp.music.PlaybackStream
import com.beykus.beygram.kmp.music.MusicTransport
import com.beykus.beygram.kmp.music.Track
import com.beykus.beygram.kmp.music.YandexAlbum
import com.beykus.beygram.kmp.music.YandexAlbumDetails
import com.beykus.beygram.kmp.music.validYandexAlbumId
import com.beykus.beygram.kmp.music.YandexDeviceCode
import com.beykus.beygram.kmp.music.YandexMusic
import com.beykus.beygram.kmp.music.YandexMusicConfig
import com.beykus.beygram.kmp.music.YandexOAuth
import com.beykus.beygram.kmp.music.YandexPlaylist
import com.beykus.beygram.kmp.music.YandexPollOutcome
import com.beykus.beygram.kmp.music.YandexRadio
import com.beykus.beygram.kmp.music.YandexTokens
import com.beykus.beygram.kmp.music.YandexWave
import com.beykus.beygram.kmp.music.YandexWaveBatch
import com.beykus.beygram.kmp.music.YandexWaveCatalog
import com.beykus.beygram.kmp.music.YandexWaveSettingGroup
import com.beykus.beygram.kmp.music.YandexWaveSettings
import com.beykus.beygram.kmp.music.seedsFor
import com.beykus.beygram.kmp.music.titlesFor
import com.beykus.beygram.kmp.ui.CLIPBOARD_BUSY_MESSAGE
import com.beykus.beygram.kmp.ui.rememberSafeClipboardCopy
import com.beykus.beygram.kmp.ui.workspaceColors
import com.beykus.beygram.kmp.ui.workspaceGeometry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.math.min
import kotlin.random.Random

private data class YandexLibraryAuthority(val generation: Int,val accountUid: String,val revision: Int)

private data class YandexAlbumShelf(
    val authority: YandexLibraryAuthority, val albums: List<YandexAlbum> = emptyList(),
    val busy: Boolean = false, val note: String = "",
)
private data class YandexAlbumSearchBinding(
    val authority: YandexLibraryAuthority, val query: String, val nonce: Int, val tracks: List<Track>,
)

private sealed interface YandexCollectionPage {
    data object Liked : YandexCollectionPage
    data class Playlist(val playlist: YandexPlaylist) : YandexCollectionPage
    data class Album(val id: String, val seed: YandexAlbum?, val authority: YandexLibraryAuthority, val fromSearch: Boolean) : YandexCollectionPage
}

private data class AlbumOccurrence(
    val page: YandexCollectionPage.Album, val ticket: Long, val source: List<Track>, val index: Int,
) {
    fun matches(track: Track): Boolean = source.getOrNull(index) == track
}

private class AlbumQueueBinding(
    val page: YandexCollectionPage.Album, val ticket: Long, val source: List<Track>, val queue: List<QueueTrack>,
) {
    fun activeIndex(session: MusicSession, candidate: AlbumOccurrence): Int? =
        session.queueIndex.takeIf {
            candidate.page === page && candidate.ticket == ticket && candidate.source === source &&
                it in queue.indices && session.currentTrack === queue[it] &&
                session.queue.size == queue.size && session.queue.indices.all { i -> session.queue[i] === queue[i] }
        }
}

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

private fun formatDuration(ms: Long?): String {
    if (ms == null || ms <= 0L) return ""
    val total = ms / 1000L
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0) "$h:${m.toString().padStart(2, '0')}:${s.toString().padStart(2, '0')}"
    else "$m:${s.toString().padStart(2, '0')}"
}

private fun YandexWaveSettings.Activity.label(): String = when (this) {
    YandexWaveSettings.Activity.NONE -> "Любое"
    YandexWaveSettings.Activity.WORK -> "Работа"
    YandexWaveSettings.Activity.FOCUS -> "Концентрация"
    YandexWaveSettings.Activity.WORKOUT -> "Тренировка"
    YandexWaveSettings.Activity.RELAX -> "Отдых"
}

private fun YandexWaveSettings.Mood.label(): String = when (this) {
    YandexWaveSettings.Mood.DEFAULT -> "Любое"
    YandexWaveSettings.Mood.CALM -> "Спокойное"
    YandexWaveSettings.Mood.ENERGETIC -> "Бодрое"
}

private fun YandexWaveSettings.Character.label(): String = when (this) {
    YandexWaveSettings.Character.DEFAULT -> "По вашему вкусу"
    YandexWaveSettings.Character.DISCOVER -> "Открытия"
    YandexWaveSettings.Character.POPULAR -> "Популярное"
}

private fun YandexWaveSettings.Language.label(): String = when (this) {
    YandexWaveSettings.Language.DEFAULT -> "Любое"
    YandexWaveSettings.Language.RUSSIAN -> "Русский"
    YandexWaveSettings.Language.FOREIGN -> "Иностранный"
}

private fun waveSummary(
    settings: YandexWaveSettings,
    serverCatalog: YandexWaveCatalog?,
    serverChoice: Map<String, String>,
): String {
    val covered = serverCatalog?.groups?.map { it.id }.orEmpty().toSet()
    val parts = buildList {
        if ("contexts" !in covered && "activity" !in covered && settings.activity != YandexWaveSettings.Activity.NONE) {
            add(settings.activity.label())
        }
        if ("moodEnergy" !in covered && "mood" !in covered && settings.mood != YandexWaveSettings.Mood.DEFAULT) {
            add(settings.mood.label())
        }
        if ("diversity" !in covered && "character" !in covered && settings.character != YandexWaveSettings.Character.DEFAULT) {
            add(settings.character.label())
        }
        if ("language" !in covered && settings.language != YandexWaveSettings.Language.DEFAULT) {
            add(settings.language.label())
        }
        if (serverCatalog != null) addAll(serverCatalog.titlesFor(serverChoice))
    }
    return if (parts.isEmpty()) "По вашему вкусу" else parts.joinToString(" · ")
}

@Composable
private fun YandexCoverBox(
    url: String?,
    modifier: Modifier = Modifier,
    corner: Dp = 12.dp,
    symbol: String = "♫",
    symbolSize: TextUnit = 20.sp,
) {
    val image = rememberRemoteArtwork(url)
    Box(
        modifier
            .clip(RoundedCornerShape(corner))
            .background(
                Brush.linearGradient(
                    listOf(Color(0xff3a2a1a), Color(0xff7a5a1f), Color(0xffffcc00).copy(alpha = 0.85f)),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) {
            Image(
                bitmap = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        } else {
            Text(symbol, color = Color(0xff1a1610), fontSize = symbolSize, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun YandexMusicPanel(
    session: MusicSession,
    transportOverride: MusicTransport? = null,
    configOverride: YandexMusicConfig? = null,
    tokensStoreOverride: YandexTokensStore? = null,
    openUrlOverride: ((String) -> Boolean)? = null,
) {
    val runtimeTransport = LocalMusicRuntime.current?.transport
    val transport = transportOverride ?: runtimeTransport ?: session.yandexFallbackTransport()
    if (transport == null) {
        Text("Каталог пока недоступен на этой платформе.")
        return
    }
    val p = workspaceColors()
    val compact = LocalCompactMusicLayout.current
    val config = configOverride ?: remember { yandexMusicConfig() }
    if (!config.isOAuthConfigured) {
        ProviderWorkspaceCard(
            modifier = Modifier.fillMaxWidth(),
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
    val platformTokenStore = rememberPlatformYandexTokensStore()
    val tokenStore = tokensStoreOverride ?: platformTokenStore
    val controller = remember(session,transport,config) {
        session.yandexController(transport,config,tokenStore)
    }
    val tokens = controller.tokens
    val api = controller.api
    val radio = controller.radio
    suspend fun updateTokens(next: YandexTokens?, newSignIn: Boolean = false) {
        controller.updateTokens(next, newSignIn)
    }
    val platformOpenUrl = rememberExternalUrlOpener()
    val openUrl = openUrlOverride ?: platformOpenUrl
    val deviceId = remember { newDeviceId() }
    val safeCopy = rememberSafeClipboardCopy()
    var copyError by remember { mutableStateOf<String?>(null) }

    var pending by remember { mutableStateOf<YandexDeviceCode?>(null) }
    var authBusy by remember { mutableStateOf(false) }
    var authNote by remember { mutableStateOf("") }
    var copied by remember(pending?.userCode) { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    suspend fun <T> authorized(block: suspend () -> Lookup<T>): Lookup<T> = controller.authorized(block)

    fun startSignIn() {
        if (authBusy || pending != null) return
        authBusy = true
        authNote = ""
        controller.launch("auth",scope) {
            try {
                when (val res = controller.requestDeviceCode(deviceId)) {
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
                controller.pollToken(code.deviceCode)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                YandexPollOutcome.NetworkError
            }
            when (outcome) {
                is YandexPollOutcome.Tokens -> {
                    updateTokens(outcome.tokens, newSignIn = true)
                    pending = null
                    authNote = ""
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
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProviderWorkspaceCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .then(if (compact) Modifier else Modifier.background(
                            Brush.linearGradient(
                                listOf(Color(0xff1a1410), Color(0xff33230f), Color(0xff6b4a0a)),
                            ),
                        ))
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "ЯНДЕКС МУЗЫКА · ВХОД",
                        color = if (compact) p.accentInk else Color(0xffffcc00),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                    )
                    Text("Яндекс Музыка", color = if (compact) p.text else Color.White, fontSize = if (compact) 19.sp else 24.sp, fontWeight = FontWeight.ExtraBold)
                    Text(
                        "Войдите через Yandex ID, чтобы слушать «Мою волну», «Мне нравится» и свои плейлисты. Используйте только свой аккаунт.",
                        color = if (compact) p.muted else Color.White.copy(alpha = 0.86f),
                        style = MaterialTheme.typography.body2,
                    )
                }
            }
            ProviderWorkspaceCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (code == null) {
                        Text(
                            "Подключите аккаунт через OAuth device flow. Код и ссылка для входа появятся на следующем шаге.",
                            style = MaterialTheme.typography.body2,
                            color = p.text.copy(alpha = 0.78f),
                        )
                        Button(
                            enabled = !authBusy,
                            onClick = { startSignIn() },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                backgroundColor = Color(0xffffcc00),
                                contentColor = Color(0xff1a1610),
                            ),
                            modifier = Modifier.testTag("yandexSignInStart"),
                        ) {
                            Text(if (authBusy) "Начинаем вход…" else "Войти в Яндекс Музыку", fontWeight = FontWeight.Bold)
                        }
                        if (authNote.isNotBlank()) Text(authNote, style = MaterialTheme.typography.body2)
                    } else {
                        Text("Откройте страницу входа и введите код:", style = MaterialTheme.typography.subtitle2, fontWeight = FontWeight.SemiBold)
                        Text(
                            code.verificationUrl,
                            style = MaterialTheme.typography.caption,
                            color = p.accentInk,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(18.dp))
                                .background(Color(0xffffcc00).copy(alpha = 0.16f))
                                .border(1.dp, Color(0xffffcc00).copy(alpha = 0.35f), RoundedCornerShape(18.dp))
                                .padding(vertical = 18.dp, horizontal = 18.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                code.userCode,
                                style = MaterialTheme.typography.h4,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 4.sp,
                                modifier = Modifier.testTag("yandexAuthCode"),
                            )
                        }
                        Button(
                            onClick = {
                                if (safeCopy(code.userCode)) {
                                    copied = true
                                    copyError = null
                                } else {
                                    copied = false
                                    copyError = CLIPBOARD_BUSY_MESSAGE
                                }
                            },
                            shape = RoundedCornerShape(workspaceGeometry().buttonRadius),
                            colors = ButtonDefaults.buttonColors(
                                backgroundColor = Color(0xffffcc00),
                                contentColor = Color(0xff1a1610),
                            ),
                            modifier = Modifier.fillMaxWidth().testTag("yandexCopyCode"),
                        ) {
                            Text(if (copied) "Скопировано ✓" else "Скопировать код", fontWeight = FontWeight.Bold)
                        }
                        if (copied) {
                            Text(
                                "Код скопирован в буфер обмена",
                                color = p.online,
                                style = MaterialTheme.typography.caption,
                                modifier = Modifier.testTag("yandexCopiedIndicator"),
                            )
                        } else if (copyError != null) {
                            Text(
                                copyError!!,
                                color = MaterialTheme.colors.error,
                                style = MaterialTheme.typography.caption,
                                modifier = Modifier.testTag("yandexCopyError"),
                            )
                        }
                        OutlinedButton(
                            onClick = {
                                if (!openUrl(code.verificationUrl)) {
                                    authNote = "Не удалось открыть браузер. Откройте ссылку вручную: ${code.verificationUrl}"
                                }
                            },
                            shape = RoundedCornerShape(workspaceGeometry().buttonRadius),
                            modifier = Modifier.fillMaxWidth().testTag("yandexOpenLogin"),
                        ) { Text("Открыть страницу входа", fontWeight = FontWeight.SemiBold) }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                authNote.ifBlank { "Ожидание подтверждения…" },
                                style = MaterialTheme.typography.caption,
                                color = p.text.copy(alpha = 0.72f),
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = {
                                    authNote = "Вход отменён."
                                    pending = null
                                },
                                modifier = Modifier.testTag("yandexCancelLogin"),
                            ) { Text("Отмена") }
                        }
                    }
                }
            }
        }
        return
    }

    // ---------- Authenticated Yandex Music workspace ----------
    var uid by remember { mutableStateOf<String?>(null) }
    var accountName by remember { mutableStateOf("") }
    var hasPlus by remember { mutableStateOf<Boolean?>(null) }
    var libraryBusy by remember { mutableStateOf(false) }
    var libraryNote by remember { mutableStateOf("") }
    var libraryReload by remember { mutableStateOf(0) }
    var likedIds by remember { mutableStateOf(emptySet<String>()) }
    var likedTracks by remember { mutableStateOf(emptyList<Track>()) }
    var playlists by remember { mutableStateOf(emptyList<YandexPlaylist>()) }
    var libraryAuthority by remember { mutableStateOf<YandexLibraryAuthority?>(null) }
    var albumShelf by remember { mutableStateOf<YandexAlbumShelf?>(null) }
    var albumQueueBinding by remember { mutableStateOf<AlbumQueueBinding?>(null) }
    var albumQueueSerial by remember { mutableStateOf(0L) }
    var collectionAlbumDetails by remember { mutableStateOf<YandexAlbumDetails?>(null) }
    var collectionTicket by remember { mutableStateOf(0L) }
    var openPage by remember { mutableStateOf<YandexCollectionPage?>(null) }
    var collectionTracks by remember { mutableStateOf(emptyList<Track>()) }
    var collectionBusy by remember { mutableStateOf(false) }
    var collectionNote by remember { mutableStateOf("") }
    var likingId by remember { mutableStateOf<String?>(null) }

    var waveTracks by remember { mutableStateOf(emptyList<Track>()) }
    var waveSessionId by remember { mutableStateOf<String?>(null) }
    var waveBatchId by remember { mutableStateOf<String?>(null) }
    var waveQueue by remember { mutableStateOf(emptyList<String>()) }
    var waveBusy by remember { mutableStateOf(false) }
    var waveNote by remember { mutableStateOf("") }
    var waveStarted by remember { mutableStateOf(false) }
    var waveSettings by remember { mutableStateOf(YandexWaveSettings.DEFAULTS) }
    var waveSettingsOpen by remember { mutableStateOf(false) }
    var waveServerCatalog by remember { mutableStateOf<YandexWaveCatalog?>(null) }
    var waveServerChoice by remember { mutableStateOf(emptyMap<String, String>()) }

    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<Track>()) }
    var searchBusy by remember { mutableStateOf(false) }
    var searchNote by remember { mutableStateOf("") }
    var searchAlbumBinding by remember { mutableStateOf<YandexAlbumSearchBinding?>(null) }
    var searchNonce by remember { mutableStateOf(0) }
    var immediateSearch by remember { mutableStateOf(false) }
    var resolving by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf("") }

    fun closeCollection() {
        collectionTicket++
        controller.cancel("playlist")
        collectionAlbumDetails = null
        openPage = null; collectionTracks = emptyList(); collectionNote = ""; collectionBusy = false
    }

    val signInGeneration = controller.signInGeneration
    fun currentAuthority(authority: YandexLibraryAuthority?): Boolean =
        scope.isActive && authority != null && libraryAuthority == authority && controller.signInGeneration == authority.generation &&
            uid == authority.accountUid && libraryReload == authority.revision && controller.tokens != null

    LaunchedEffect(signInGeneration, libraryReload) {
        if (controller.tokens == null) return@LaunchedEffect
        val generation = signInGeneration
        val reload = libraryReload
        fun currentLibrary() = controller.signInGeneration == generation && controller.tokens != null && libraryReload == reload
        suspend fun <T> read(owner: String,block: suspend (YandexMusic) -> Lookup<T>): Lookup<T> =
            controller.authorizedCatalogRead(generation,::currentLibrary,expectedUid=owner,block=block)
        uid = null; likedIds = emptySet(); likedTracks = emptyList(); playlists = emptyList(); libraryAuthority = null
        albumShelf = null
        resolving = null; likingId = null
        closeCollection()
        waveTracks = emptyList(); waveSessionId = null; waveBatchId = null; waveQueue = emptyList()
        waveStarted = false; waveNote = ""
        libraryBusy = true; libraryNote = ""
        try {
            val status = controller.catalogAccountStatus(generation,::currentLibrary)
            if (!currentLibrary()) return@LaunchedEffect
            if (status !is Lookup.Found) {
                libraryNote = status.catalogDescription()
                return@LaunchedEffect
            }
            val account = status.value
            uid = account.uid
            accountName = account.displayName
            hasPlus = account.hasPlus

            val idsRes = read(account.uid) { it.likedTrackIds(account.uid) }
            if (!currentLibrary()) return@LaunchedEffect
            if (idsRes is Lookup.Found) {
                val ids = idsRes.value
                likedIds = ids.toSet()
                if (ids.isNotEmpty()) {
                    val tracksRes = read(account.uid) { it.tracksByIds(ids.take(100)) }
                    if (!currentLibrary()) return@LaunchedEffect
                    if (tracksRes is Lookup.Found) {
                        val byId = tracksRes.value.associateBy { it.id.id }
                        likedTracks = ids.take(100).mapNotNull { byId[it] }
                    }
                }
            }

            val ownRes = read(account.uid) { it.playlists(account.uid) }
            if (!currentLibrary()) return@LaunchedEffect
            val likedPlRes = read(account.uid) { it.likedPlaylists(account.uid) }
            if (!currentLibrary()) return@LaunchedEffect
            val own = (ownRes as? Lookup.Found)?.value.orEmpty()
            val followed = (likedPlRes as? Lookup.Found)?.value.orEmpty()
            // Never merge different owners with equal numeric kinds, nor conflate unresolved owners.
            val seen = mutableSetOf<com.beykus.beygram.kmp.music.YandexPlaylistAddress>()
            playlists = (own + followed).filter { row -> row.address?.let(seen::add) ?: true }
            libraryAuthority = YandexLibraryAuthority(generation,account.uid,reload)
            if (idsRes !is Lookup.Found && ownRes !is Lookup.Found && likedPlRes !is Lookup.Found) {
                libraryNote = idsRes.catalogDescription()
            }
        } catch (_: TimeoutCancellationException) {
            if (currentLibrary()) libraryNote = "Библиотека не загрузилась вовремя. Попробуйте ещё раз."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (currentLibrary()) libraryNote = "Не удалось загрузить библиотеку."
        } finally {
            if (currentLibrary()) libraryBusy = false
        }
    }

    // The optional album shelf is independent of the existing likes/playlists load.
    LaunchedEffect(libraryAuthority, signInGeneration, libraryReload) {
        val authority = libraryAuthority ?: return@LaunchedEffect
        fun current() = currentAuthority(authority)
        if (!current()) return@LaunchedEffect
        albumShelf = YandexAlbumShelf(authority, busy = true)
        try {
            val res = controller.authorizedCatalogRead(authority.generation, ::current, expectedUid = authority.accountUid) {
                it.likedAlbums(authority.accountUid)
            }
            if (!current()) return@LaunchedEffect
            albumShelf = when (res) {
                is Lookup.Found -> YandexAlbumShelf(authority, albums = res.value)
                else -> YandexAlbumShelf(authority, note = res.catalogDescription())
            }
        } catch (_: TimeoutCancellationException) {
            if (current()) albumShelf = YandexAlbumShelf(authority, note = "Альбомы не загрузились вовремя.")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current()) albumShelf = YandexAlbumShelf(authority, note = "Не удалось загрузить альбомы.")
        }
    }

    LaunchedEffect(waveSettingsOpen, signInGeneration) {
        if (!waveSettingsOpen || waveServerCatalog != null) return@LaunchedEffect
        try {
            val res = authorized { api.waveSettings() }
            if (res is Lookup.Found) waveServerCatalog = res.value
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Static settings remain available when the server catalog is not.
        }
    }

    // Smooth search: debounce typing, cancel stale queries, and let the button search immediately.
    LaunchedEffect(signInGeneration, query, searchNonce, libraryAuthority) {
        if (controller.tokens == null) return@LaunchedEffect
        val q = query.trim()
        val generation = signInGeneration
        val nonce = searchNonce
        val authority = libraryAuthority?.takeIf(::currentAuthority)
        fun current() = scope.isActive && controller.signInGeneration == generation &&
            controller.tokens != null && query.trim() == q && searchNonce == nonce &&
            (authority == null || currentAuthority(authority))
        results = emptyList(); searchAlbumBinding = null; searchNote = ""; searchBusy = false
        if (q.isEmpty()) return@LaunchedEffect
        if (!immediateSearch) delay(350)
        if (!current()) return@LaunchedEffect
        immediateSearch = false
        searchBusy = true
        try {
            val res = if (authority == null) authorized { api.search(q) }
            else controller.authorizedCatalogRead(generation, ::current, expectedUid = authority.accountUid) { it.search(q) }
            if (!current()) return@LaunchedEffect
            when (res) {
                is Lookup.Found -> {
                    results = res.value.take(30)
                    if (authority != null) searchAlbumBinding = YandexAlbumSearchBinding(authority, q, nonce, results)
                    searchNote = if (results.isEmpty()) "Ничего не найдено." else ""
                }
                is Lookup.Invalid, Lookup.Missing, is Lookup.Retry -> searchNote = res.catalogDescription()
                Lookup.Unauthorized -> searchNote = "Сессия истекла. Войдите снова."
            }
        } catch (_: TimeoutCancellationException) {
            if (current()) searchNote = "Запрос не успел завершиться. Попробуйте ещё раз."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (current()) searchNote = "Не удалось выполнить запрос."
        } finally {
            if (current()) searchBusy = false
        }
    }

    fun activeWaveSeeds(): List<String> {
        val catalog = waveServerCatalog
        val covered = catalog?.groups?.map { it.id }.orEmpty().toSet()
        val effective = waveSettings.copy(
            activity = if ("contexts" in covered || "activity" in covered) YandexWaveSettings.Activity.NONE else waveSettings.activity,
            mood = if ("moodEnergy" in covered || "mood" in covered) YandexWaveSettings.Mood.DEFAULT else waveSettings.mood,
            character = if ("diversity" in covered || "character" in covered) YandexWaveSettings.Character.DEFAULT else waveSettings.character,
            language = if ("language" in covered) YandexWaveSettings.Language.DEFAULT else waveSettings.language,
        )
        return effective.seeds(YandexWave.MY_WAVE_SEED) + catalog?.seedsFor(waveServerChoice).orEmpty()
    }

    val activeYandexTrackId = session.currentTrack?.key
        ?.takeIf { it.startsWith("yandex:") }
        ?.removePrefix("yandex:")
        ?.substringBefore(':')
    val activeYandexPlaying = session.status.playing || session.status.starting


    fun playTrack(track: Track, queueSource: List<Track> = listOf(track),
                  authority: YandexLibraryAuthority? = null, stillWanted: () -> Boolean = { true },
                  occurrence: AlbumOccurrence? = null,
                  report: (String) -> Unit): Boolean {
        val generation = controller.signInGeneration
        fun current() = scope.isActive && controller.signInGeneration == generation && controller.tokens != null && stillWanted() &&
            (authority == null || currentAuthority(authority)) &&
            (occurrence == null || (authority == occurrence.page.authority && openPage === occurrence.page &&
                collectionTicket == occurrence.ticket && collectionTracks === occurrence.source &&
                queueSource === occurrence.source && occurrence.matches(track)))
        if (!current() || resolving != null) return false
        val capturedAlbumQueue = albumQueueBinding
        fun exactAlbumOccurrenceActive(): Boolean = occurrence != null &&
            albumQueueBinding === capturedAlbumQueue &&
            capturedAlbumQueue?.activeIndex(session, occurrence) == occurrence.index && session.error.isBlank()
        val toggleActive = if (occurrence != null) exactAlbumOccurrenceActive()
            else activeYandexTrackId == track.id.id && session.error.isBlank()
        resolving = track.id.id
        report("")
        controller.launch("resolve",scope) {
            try {
                if (toggleActive) {
                    fun currentToggle() = current() && (occurrence == null || exactAlbumOccurrenceActive())
                    if (authority == null) { if (currentToggle()) session.toggle() }
                    else controller.authorizedCatalogRead(authority.generation,::currentToggle,authority.accountUid,
                        onFound={ if (currentToggle()) session.toggle() }) { Lookup.Found(Unit) }
                    return@launch
                }
                fun playResolved(stream: PlaybackStream) {
                    if (!current()) return
                    val source = queueSource.ifEmpty { listOf(track) }
                    val start = occurrence?.index ?: source.indexOfFirst { it.id == track.id }.coerceAtLeast(0)
                    val albumQueueKey = occurrence?.let { "album-${session.playbackGeneration}-${++albumQueueSerial}" }
                    val queue = source.mapIndexed { index,item ->
                        val isCurrent = item.id == track.id && index == start
                        QueueTrack(
                            key = "yandex:${item.id.id}:" + (albumQueueKey?.let { "$it-$index" } ?: "$index"),
                            catalogProvider = item.id.provider,
                            catalogVisibility = item.visibility,
                            title = item.title,
                            artist = item.artist + if (isCurrent && stream.previewOnly) " · превью 30 с" else "",
                            media = if (isCurrent) MusicMedia.Stream(stream.url,stream.isHls,trackId=item.id.id,previewOnly=stream.previewOnly) else null,
                            artworkUrl = item.artworkUrl,
                            durationMs = item.durationMs,
                            bgMixEligible = false,
                            previewOnly = isCurrent && stream.previewOnly,
                            resolve = {
                                // A queued item may play after returning to the library, but
                                // can never resolve using a replacement account.
                                val next = if (authority == null) {
                                    if (controller.signInGeneration != generation) Lookup.Unauthorized
                                    else authorized { api.resolve(item.id) }
                                } else controller.authorizedCatalogRead(authority.generation,expectedUid=authority.accountUid) { it.resolve(item.id) }
                                if (next is Lookup.Found && controller.signInGeneration == generation)
                                    MusicMedia.Stream(next.value.url,next.value.isHls,trackId=item.id.id,previewOnly=next.value.previewOnly) else null
                            },
                        )
                    }
                    if (!current()) return
                    if (occurrence != null) albumQueueBinding = AlbumQueueBinding(occurrence.page, occurrence.ticket, source, queue)
                    session.playQueue(queue,start)
                }
                val res = if (authority == null) authorized { api.resolve(track.id) }
                    else controller.authorizedCatalogRead(authority.generation,::current,authority.accountUid,onFound=::playResolved) { it.resolve(track.id) }
                if (!current()) return@launch
                when (res) {
                    is Lookup.Found -> if (authority == null) playResolved(res.value)
                    else -> report(res.catalogDescription())
                }
            } catch (_: TimeoutCancellationException) {
                if (current()) report("Не удалось получить поток. Попробуйте ещё раз.")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) report("Не удалось воспроизвести трек.")
            } finally {
                if (controller.signInGeneration == generation) resolving = null
            }
        }
        return true
    }

    fun toggleLike(track: Track, authority: YandexLibraryAuthority? = libraryAuthority,
                   stillWanted: () -> Boolean = { true }) {
        if (authority == null || !currentAuthority(authority) || !stillWanted() || likingId != null) return
        val accountUid = authority.accountUid
        fun current() = currentAuthority(authority) && stillWanted()
        val wasLiked = track.id.id in likedIds
        likingId = track.id.id
        controller.launch("like",scope) {
            try {
                val res = controller.authorizedCatalogRead(authority.generation,::current,accountUid,onFound={
                    likedIds = if (wasLiked) likedIds - track.id.id else likedIds + track.id.id
                    if (!wasLiked) likedTracks = (listOf(track) + likedTracks).distinctBy { it.id.id }
                    else {
                        likedTracks = likedTracks.filterNot { it.id.id == track.id.id }
                        if (openPage == YandexCollectionPage.Liked)
                            collectionTracks = collectionTracks.filterNot { it.id.id == track.id.id }
                    }
                }) { it.setLiked(accountUid,track.id.id,!wasLiked) }
                if (current() && res !is Lookup.Found) note = res.catalogDescription()
            } catch (_: TimeoutCancellationException) {
                if (current()) note = "Не удалось изменить «Мне нравится»: сервис не ответил вовремя."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) note = "Не удалось изменить «Мне нравится»."
            } finally {
                if (controller.signInGeneration == authority.generation) likingId = null
            }
        }
    }

    fun startWave(clearQueue: Boolean = false) {
        if (waveBusy || resolving != null) return
        if (clearQueue) {
            waveQueue = emptyList()
            waveSessionId = null
            waveBatchId = null
        }
        waveBusy = true
        waveNote = ""
        waveTracks = emptyList()
        waveStarted = false
        val seeds = activeWaveSeeds()
        val history = if (clearQueue) emptyList() else waveQueue
        controller.launch("wave",scope) {
            try {
                when (val res = authorized { radio.start(seeds = seeds, queue = history) }) {
                    is Lookup.Found -> {
                        val batch = res.value
                        val tracks = batch.tracks.distinctBy { it.id }
                        waveTracks = tracks
                        waveQueue = (waveQueue + batch.tracks.map { YandexWave.queueId(it) }).distinct().takeLast(YandexWave.QUEUE_HINT)
                        waveSessionId = batch.sessionId?.takeIf { !batch.unknownSession && !batch.terminated }
                        waveBatchId = batch.batchId
                        waveStarted = true
                        waveNote = if (tracks.isEmpty()) "Волна пока не вернула треки." else ""
                        if (tracks.isNotEmpty() && session.error.isBlank()) {
                            playTrack(tracks.first(), tracks) { waveNote = it }
                        }
                    }
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry -> waveNote = res.catalogDescription()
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

    fun loadMoreWave() {
        if (waveBusy || resolving != null) return
        waveBusy = true
        waveNote = ""
        controller.launch("wave",scope) {
            try {
                val sessionId = waveSessionId
                suspend fun requestBatch(): Lookup<YandexWaveBatch> =
                    if (sessionId == null) radio.start(seeds = activeWaveSeeds(), queue = waveQueue)
                    else radio.next(sessionId, waveQueue)
                when (val res = authorized { requestBatch() }) {
                    is Lookup.Found -> {
                        val batch = res.value
                        val heard = waveTracks.map { it.id }.toSet()
                        val fresh = batch.tracks
                            .filter { it.id !in heard && YandexWave.queueId(it) !in waveQueue }
                            .distinctBy { it.id }
                        waveTracks = waveTracks + fresh
                        waveQueue = (waveQueue + batch.tracks.map { YandexWave.queueId(it) })
                            .distinct()
                            .takeLast(YandexWave.QUEUE_HINT)
                        waveSessionId = batch.sessionId?.takeIf { !batch.unknownSession && !batch.terminated }
                        waveBatchId = batch.batchId
                        waveNote = if (fresh.isEmpty()) "Новых треков пока нет." else ""
                        if (batch.unknownSession || batch.terminated) {
                            waveNote = (if (waveNote.isBlank()) "" else waveNote + " ") +
                                "Сессия волны завершена; следующая загрузка начнёт новую."
                        }
                    }
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry -> waveNote = res.catalogDescription()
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

    fun openPlaylist(playlist: YandexPlaylist,authority: YandexLibraryAuthority?) {
        if (authority == null || !currentAuthority(authority) || playlist !in playlists) return
        val page = YandexCollectionPage.Playlist(playlist)
        val ticket = ++collectionTicket
        controller.cancel("playlist")
        openPage = page
        collectionAlbumDetails = null
        collectionTracks = emptyList()
        collectionNote = ""
        val address = playlist.address
        if (address == null) {
            collectionBusy = false
            collectionNote = "Не удалось определить владельца плейлиста. Обновите библиотеку."
            return
        }
        collectionBusy = true
        fun current() = libraryAuthority == authority && controller.signInGeneration == authority.generation &&
            uid == authority.accountUid && libraryReload == authority.revision && controller.tokens != null && collectionTicket == ticket && openPage == page
        // Opening another playlist cancels the previous request; owner and kind belong to the selected card,
        // not to the authenticated viewer. The captured authorization also fences an old OAuth retry.
        controller.launch("playlist",scope) {
            try {
                val res = controller.authorizedCatalogRead(authority.generation,::current,expectedUid=authority.accountUid) {
                    it.playlistTracks(address.ownerUid,address.kind)
                }
                if (!current()) return@launch
                when (res) {
                    is Lookup.Found -> collectionTracks = res.value
                    is Lookup.Invalid, Lookup.Missing, is Lookup.Retry -> collectionNote = res.catalogDescription()
                    Lookup.Unauthorized -> collectionNote = "Сессия истекла. Войдите снова."
                }
            } catch (_: TimeoutCancellationException) {
                if (current()) collectionNote = "Плейлист не загрузился вовремя. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) collectionNote = "Не удалось загрузить плейлист."
            } finally {
                if (current()) collectionBusy = false
            }
        }
    }

    fun openAlbum(id: String, seed: YandexAlbum?, authority: YandexLibraryAuthority, fromSearch: Boolean,
                  stillWanted: () -> Boolean) {
        if (!currentAuthority(authority) || !stillWanted() || !validYandexAlbumId(id)) return
        val page = YandexCollectionPage.Album(id, seed, authority, fromSearch)
        val ticket = ++collectionTicket
        controller.cancel("playlist")
        openPage = page
        collectionAlbumDetails = null
        collectionTracks = emptyList()
        collectionNote = ""
        collectionBusy = true
        fun current() = currentAuthority(authority) && collectionTicket == ticket && openPage == page && stillWanted()
        controller.launch("playlist", scope) {
            try {
                val res = controller.authorizedCatalogRead(authority.generation, ::current, expectedUid = authority.accountUid,
                    onFound = { detail ->
                        if (current()) {
                            collectionAlbumDetails = detail
                            collectionTracks = detail.tracks
                        }
                    }) { it.albumDetails(id) }
                if (!current()) return@launch
                if (res !is Lookup.Found) collectionNote = res.catalogDescription()
            } catch (_: TimeoutCancellationException) {
                if (current()) collectionNote = "Альбом не загрузился вовремя. Попробуйте ещё раз."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (current()) collectionNote = "Не удалось загрузить альбом."
            } finally {
                if (current()) collectionBusy = false
            }
        }
    }

    fun logout() {
        // Sign-out belongs to the player owner and survives leaving this panel.
        pending = null
        authNote = ""
        controller.requestLogout()
    }

    val waveActive = waveStarted && waveTracks.any {
        session.title.isNotBlank() && it.title == session.title && (it.artist == session.artist ||
            session.artist.startsWith(it.artist))
    }
    val wavePlaying = waveActive && session.status.playing

    // Collection page replaces the panel body (reference collection screen behaviour).
    val page = openPage?.takeUnless { it is YandexCollectionPage.Album && !currentAuthority(it.authority) }
    if (page != null) {
        val displayedAuthority = (page as? YandexCollectionPage.Album)?.authority ?: libraryAuthority
        val displayedTicket = collectionTicket
        fun currentPage() = currentAuthority(displayedAuthority) && openPage == page && collectionTicket == displayedTicket
        val title: String
        val subtitle: String
        val coverUrl: String?
        val tracks: List<Track>
        when (page) {
            YandexCollectionPage.Liked -> {
                title = "Мне нравится"
                subtitle = "${likedIds.size} треков"
                coverUrl = likedTracks.firstOrNull()?.artworkUrl
                tracks = if (likedTracks.isNotEmpty()) likedTracks else collectionTracks
            }
            is YandexCollectionPage.Playlist -> {
                title = page.playlist.title
                subtitle = listOfNotNull(
                    page.playlist.ownerName?.takeIf { it.isNotBlank() },
                    "${page.playlist.trackCount} треков",
                ).joinToString(" · ")
                coverUrl = page.playlist.artworkUrl
                tracks = collectionTracks
            }
            is YandexCollectionPage.Album -> {
                val detail = collectionAlbumDetails
                val album = detail?.album ?: page.seed
                title = album?.title ?: "Альбом"
                subtitle = listOfNotNull(
                    album?.artist?.takeIf { it.isNotBlank() }, album?.year?.toString(),
                    album?.trackCount?.let { "$it треков" }, detail?.genre?.takeIf { it.isNotBlank() },
                    detail?.labels?.joinToString(", ")?.takeIf { it.isNotBlank() },
                ).joinToString(" · ")
                coverUrl = album?.artworkUrl
                tracks = collectionTracks
            }
        }
        val albumPage = page as? YandexCollectionPage.Album
        val activeAlbumIndex = albumPage?.let {
            albumQueueBinding?.activeIndex(session, AlbumOccurrence(it, displayedTicket, tracks, 0))
        }
        fun playCollectionOccurrence(index: Int, track: Track): Boolean {
            val authority = displayedAuthority ?: return false
            val occurrence = albumPage?.let { AlbumOccurrence(it, displayedTicket, tracks, index) }
            return playTrack(track, tracks, authority, ::currentPage, occurrence) { collectionNote = it }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = { closeCollection() },
                    modifier = Modifier.testTag("yandexCollectionBack"),
                ) { Text(if (page is YandexCollectionPage.Album && page.fromSearch) "← К поиску" else "← К библиотеке",
                    color = p.accentInk, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { logout() }) { Text("Выйти", color = p.muted) }
            }
            ProviderWorkspaceCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    YandexCoverBox(coverUrl, Modifier.size(96.dp), corner = 18.dp, symbol = if (page is YandexCollectionPage.Album) "♫" else "♥", symbolSize = 32.sp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, style = MaterialTheme.typography.h6, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(subtitle, style = MaterialTheme.typography.caption, color = p.text.copy(alpha = 0.7f))
                        if (tracks.isNotEmpty() && session.streamSupported) {
                            Spacer(Modifier.height(4.dp))
                            Button(
                                onClick = { playCollectionOccurrence(0, tracks.first()) },
                                enabled = resolving == null && session.error.isBlank(),
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    backgroundColor = Color(0xffffcc00),
                                    contentColor = Color(0xff1a1610),
                                ),
                            ) { Text("Слушать", fontWeight = FontWeight.Bold) }
                        }
                    }
                }
            }
            if (collectionBusy) {
                Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = p.accentInk)
                    Text("Загружаем треки…", style = MaterialTheme.typography.body2, color = p.muted)
                }
            }
            if (collectionNote.isNotBlank()) Text(collectionNote, style = MaterialTheme.typography.body2, color = p.text)
            if (!collectionBusy && tracks.isEmpty() && collectionNote.isBlank()) {
                Text("В этом списке пока нет доступных треков.", style = MaterialTheme.typography.body2, color = p.muted)
            }
            if (tracks.isNotEmpty()) {
                YandexTrackListCard(
                    title = "Треки",
                    tracks = tracks,
                    likedIds = likedIds,
                    canPlay = session.streamSupported,
                    busy = session.busy || collectionBusy,
                    resolvingId = resolving,
                    likingId = likingId,
                    activeTrackId = activeYandexTrackId,
                    activePlaying = activeYandexPlaying,
                    onPlay = { track -> displayedAuthority?.let { playTrack(track,tracks,it,::currentPage) { collectionNote = it } } },
                    activeOccurrenceIndex = activeAlbumIndex,
                    onPlayOccurrence = if (albumPage != null) ::playCollectionOccurrence else null,
                    onLike = { track -> displayedAuthority?.let { toggleLike(track,it,::currentPage) } },
                )
            }
            if (!session.streamSupported) {
                Text("Воспроизведение потоков не поддерживается этим аудио-бэкендом.", style = MaterialTheme.typography.caption, color = p.muted)
            }
        }
        return
    }

    // Keep the existing debounced query, one immediate-submit path and result callbacks.
    // Compact displays search first; wide keeps the existing provider layout.
    val searchPanel: @Composable () -> Unit = {
        if (compact) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                CompactMusicSearch(
                    query = query,
                    setQuery = { query = it },
                    enabled = resolving == null,
                    submit = {
                        if (resolving == null && query.isNotBlank()) {
                            immediateSearch = true
                            searchNonce++
                        }
                    },
                    tag = "yandexSearchField",
                    onClear = { query = "" },
                    ignoreShiftEnter = true,
                )
                if (searchBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = p.accentInk)
                        Text("Ищем в Яндекс Музыке…", style = MaterialTheme.typography.caption, color = p.muted)
                    }
                }
                if (searchNote.isNotBlank()) Text(searchNote, style = MaterialTheme.typography.body2)
            }
        } else {
            // Search: debounced as you type, immediate by button.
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
                            enabled = resolving == null,
                            label = { Text("Исполнитель или трек") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = {
                                if (resolving == null && query.isNotBlank()) {
                                    immediateSearch = true
                                    searchNonce++
                                }
                            }),
                            shape = RoundedCornerShape(workspaceGeometry().buttonRadius),
                            modifier = Modifier
                                .weight(1f)
                                .testTag("yandexSearchField")
                                .onPreviewKeyEvent { event ->
                                    if (event.type == KeyEventType.KeyDown && event.key == Key.Enter && !event.isShiftPressed) {
                                        if (resolving == null && query.isNotBlank()) {
                                            immediateSearch = true
                                            searchNonce++
                                        }
                                        true
                                    } else false
                                },
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    TextButton(onClick = { query = "" }) {
                                        Text("✕", color = p.muted)
                                    }
                                }
                            } else null,
                        )
                        Button(
                            enabled = resolving == null && query.isNotBlank(),
                            onClick = {
                                immediateSearch = true
                                searchNonce++
                            },
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                backgroundColor = Color(0xffffcc00),
                                contentColor = Color(0xff1a1610),
                            ),
                        ) { Text(if (searchBusy) "Ищем…" else "Найти", fontWeight = FontWeight.Bold) }
                    }
                    if (searchBusy) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = p.accentInk)
                            Text("Ищем в Яндекс Музыке…", style = MaterialTheme.typography.caption, color = p.muted)
                        }
                    }
                    if (searchNote.isNotBlank()) Text(searchNote, style = MaterialTheme.typography.body2)
                }
            }
        }
    }
    val searchResults: @Composable () -> Unit = {
        val binding = searchAlbumBinding
        fun bindingCurrent() = binding != null && searchAlbumBinding === binding && currentAuthority(binding.authority) &&
            query.trim() == binding.query && searchNonce == binding.nonce && results == binding.tracks
        if (results.isNotEmpty()) {
            YandexTrackListCard(
                title = "Результаты поиска · ${results.size}",
                tracks = results,
                likedIds = likedIds,
                canPlay = session.streamSupported,
                busy = session.busy || searchBusy,
                resolvingId = resolving,
                likingId = likingId,
                activeTrackId = activeYandexTrackId,
                activePlaying = activeYandexPlaying,
                onPlay = { track -> playTrack(track, results) { note = it } },
                onLike = { track -> toggleLike(track) },
                onOpenAlbum = if (binding != null && bindingCurrent()) { track ->
                    val id = track.albumId
                    if (id != null && bindingCurrent() && track in binding.tracks) {
                        openAlbum(id, null, binding.authority, fromSearch = true, stillWanted = ::bindingCurrent)
                    }
                } else null,
            )
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (note.isNotBlank()) Text(note, style = MaterialTheme.typography.body2, color = p.text)
        if (compact) {
            searchPanel()
            searchResults()
        }
        if (waveSettingsOpen) {
            YandexWaveSettingsCard(
                initial = waveSettings,
                serverGroups = waveServerCatalog?.groups.orEmpty(),
                serverChoice = waveServerChoice,
                onDismiss = { waveSettingsOpen = false },
                onListen = { chosen, choice ->
                    waveSettings = chosen
                    waveServerChoice = choice
                    waveSettingsOpen = false
                    startWave(clearQueue = true)
                },
            )
        } else {
            val waveSubtitle = when {
                waveBusy && waveTracks.isEmpty() -> "Подбираем треки…"
                waveActive && wavePlaying -> "Волна играет · ${session.title}"
                waveActive -> "На паузе — нажмите, чтобы продолжить"
                waveNote.isNotBlank() -> waveNote
                else -> waveSummary(waveSettings, waveServerCatalog, waveServerChoice)
            }
            if (compact) {
                CompactYandexWaveHero(
                    starting = waveBusy && waveTracks.isEmpty(),
                    active = waveActive,
                    playing = wavePlaying,
                    subtitle = waveSubtitle,
                    accountName = accountName.ifBlank { "Яндекс Музыка" },
                    onPrimary = {
                        when {
                            waveActive -> session.toggle()
                            else -> startWave(clearQueue = true)
                        }
                    },
                    onSettings = { waveSettingsOpen = true },
                    onLogout = { logout() },
                )
            } else {
                YandexWaveHero(
                    starting = waveBusy && waveTracks.isEmpty(),
                    active = waveActive,
                    playing = wavePlaying,
                    subtitle = waveSubtitle,
                    accountName = accountName.ifBlank { "Яндекс Музыка" },
                    onPrimary = {
                        when {
                            waveActive -> session.toggle()
                            else -> startWave(clearQueue = true)
                        }
                    },
                    onSettings = { waveSettingsOpen = true },
                    onLogout = { logout() },
                )
            }
        }

        if (waveTracks.isNotEmpty()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "МОЯ ВОЛНА",
                    color = p.text.copy(alpha = 0.65f),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = { loadMoreWave() },
                    enabled = !waveBusy && resolving == null,
                    shape = CircleShape,
                    modifier = Modifier.testTag("yandexWaveMore"),
                ) { Text(if (waveBusy) "Загружаем…" else "Ещё треки", color = p.accentInk) }
            }
            if (waveNote.isNotBlank()) Text(waveNote, style = MaterialTheme.typography.body2, color = p.text)
            YandexTrackListCard(
                title = "Треки волны",
                tracks = waveTracks,
                likedIds = likedIds,
                canPlay = session.streamSupported,
                busy = session.busy || waveBusy,
                resolvingId = resolving,
                likingId = likingId,
                activeTrackId = activeYandexTrackId,
                activePlaying = activeYandexPlaying,
                onPlay = { track -> playTrack(track, waveTracks) { waveNote = it } },
                onLike = { track -> toggleLike(track) },
            )
        }

        // Library: «Мне нравится» + playlists
        ProviderWorkspaceCard(
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Моя музыка", style = MaterialTheme.typography.subtitle1, fontWeight = FontWeight.Bold)
                        Text(
                            if (accountName.isBlank()) "Яндекс Музыка" else accountName,
                            style = MaterialTheme.typography.caption,
                            color = p.text.copy(alpha = 0.7f),
                        )
                    }
                    TextButton(
                        onClick = { libraryReload++ },
                        enabled = !libraryBusy,
                        modifier = Modifier.testTag("yandexLibraryRefresh"),
                    ) { Text(if (libraryBusy) "Обновляем…" else "Обновить", color = p.accentInk) }
                }
                if (hasPlus == false) {
                    Text(
                        "Для полного воспроизведения нужна подписка Яндекс Плюс. Доступны превью.",
                        style = MaterialTheme.typography.caption,
                        color = p.text.copy(alpha = 0.78f),
                    )
                }
                if (libraryBusy) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = p.accentInk)
                        Text("Загружаем библиотеку…", style = MaterialTheme.typography.body2, color = p.muted)
                    }
                }
                if (libraryNote.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(libraryNote, style = MaterialTheme.typography.body2, color = p.text, modifier = Modifier.weight(1f))
                        TextButton(onClick = { libraryReload++ }) { Text("Повторить", color = p.accentInk) }
                    }
                }
                if (!libraryBusy && libraryNote.isBlank() || likedIds.isNotEmpty() || likedTracks.isNotEmpty() || playlists.isNotEmpty()) {
                    // Liked card
                    val displayedAuthority = libraryAuthority
                    val displayedTicket = collectionTicket
                    val displayedTracks = likedTracks
                    fun currentCard() = currentAuthority(displayedAuthority) && openPage == null && collectionTicket == displayedTicket
                    ProviderWorkspaceCard(
                        color = p.soft,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(workspaceGeometry().cardRadius))
                            .clickable(enabled = likedIds.isNotEmpty() || likedTracks.isNotEmpty()) {
                                if (currentCard()) {
                                    closeCollection()
                                    openPage = YandexCollectionPage.Liked
                                    collectionTracks = displayedTracks
                                    collectionNote = ""
                                }
                            }
                            .testTag("yandexLikedCard"),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            YandexCoverBox(
                                likedTracks.firstOrNull()?.artworkUrl,
                                Modifier.size(64.dp),
                                corner = 16.dp,
                                symbol = "♥",
                                symbolSize = 26.sp,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text("Мне нравится", style = MaterialTheme.typography.subtitle1, fontWeight = FontWeight.Bold)
                                Text("${likedIds.size} треков", style = MaterialTheme.typography.caption, color = p.text.copy(alpha = 0.7f))
                                if (likedTracks.isNotEmpty()) {
                                    Text(
                                        likedTracks.first().title + " · " + likedTracks.first().artist,
                                        style = MaterialTheme.typography.caption,
                                        color = p.muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (likedTracks.isNotEmpty() && session.streamSupported) {
                                TextButton(
                                    enabled = resolving == null && !session.busy,
                                    onClick = { displayedAuthority?.let { playTrack(displayedTracks.first(),displayedTracks,it,::currentCard) { libraryNote = it } } },
                                ) { Text(if (resolving == likedTracks.first().id.id) "…" else "▶", color = p.accentInk, fontWeight = FontWeight.Bold) }
                            }
                            Text("›", color = p.muted, fontSize = 22.sp, modifier = Modifier.padding(start = 4.dp))
                        }
                    }
                }
                // Playlists shelf
                if (playlists.isNotEmpty()) {
                    Text(
                        "ПЛЕЙЛИСТЫ",
                        color = p.text.copy(alpha = 0.65f),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 2.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        val displayedAuthority = libraryAuthority
                        playlists.forEachIndexed { index,playlist ->
                            key(playlist.address ?: "unknown:$index:${playlist.kind}") {
                                YandexPlaylistCard(playlist) { openPlaylist(playlist,displayedAuthority) }
                            }
                        }
                    }
                }
                val shelf = albumShelf?.takeIf { currentAuthority(it.authority) }
                if (shelf != null) {
                    if (shelf.busy || shelf.note.isNotBlank() || shelf.albums.isNotEmpty()) {
                        Text("АЛЬБОМЫ", color = p.text.copy(alpha = 0.65f), fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
                    }
                    if (shelf.busy) Text("Загружаем альбомы…", color = p.muted, style = MaterialTheme.typography.caption)
                    if (shelf.note.isNotBlank()) Text(shelf.note, color = p.text, style = MaterialTheme.typography.body2)
                    if (shelf.albums.isNotEmpty()) {
                        if (compact) {
                            shelf.albums.chunked(2).forEach { group ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    group.forEach { album ->
                                        key(album.id) {
                                            YandexAlbumCard(album, Modifier.weight(1f)) {
                                                openAlbum(album.id, album, shelf.authority, fromSearch = false) {
                                                    albumShelf === shelf && album in shelf.albums
                                                }
                                            }
                                        }
                                    }
                                    if (group.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        } else {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                shelf.albums.forEach { album ->
                                    key(album.id) {
                                        YandexAlbumCard(album, Modifier.width(144.dp)) {
                                            openAlbum(album.id, album, shelf.authority, fromSearch = false) {
                                                albumShelf === shelf && album in shelf.albums
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (!libraryBusy && libraryNote.isBlank() && likedIds.isEmpty() && likedTracks.isEmpty() &&
                    playlists.isEmpty() && shelf != null && !shelf.busy && shelf.note.isBlank() && shelf.albums.isEmpty()) {
                    Text(
                        "Библиотека пуста. Поставьте лайк треку или создайте плейлист в Яндекс Музыке.",
                        style = MaterialTheme.typography.body2,
                        color = p.muted,
                    )
                }
            }
        }

        if (!compact) {
            searchPanel()
            searchResults()
        }

        if (!session.streamSupported) {
            Text(
                "Воспроизведение потоков не поддерживается этим аудио-бэкендом.",
                style = MaterialTheme.typography.caption,
                color = p.muted,
            )
        }
    }
}

@Composable
private fun YandexWaveHero(
    starting: Boolean,
    active: Boolean,
    playing: Boolean,
    subtitle: String,
    accountName: String,
    onPrimary: () -> Unit,
    onSettings: () -> Unit,
    onLogout: () -> Unit,
) {
    ProviderWorkspaceCard(modifier = Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xff17121f), Color(0xff2c1d3f), Color(0xff5b2a47), Color(0xffa35a1f)),
                    ),
                )
                .padding(18.dp),
        ) {
            // Decorative aurora glow reminiscent of the reference acoustic stage.
            Box(
                Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = 12.dp, end = 8.dp)
                    .size(120.dp)
                    .clip(CircleShape)
                    .background(Color(0xffffcc00).copy(alpha = 0.14f)),
            )
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val badge = when {
                        active && playing -> "В ЭФИРЕ"
                        active -> "НА ПАУЗЕ"
                        starting -> "ЗАГРУЗКА"
                        else -> "ГОТОВА К ЭФИРУ"
                    }
                    Row(
                        Modifier
                            .clip(CircleShape)
                            .background(if (active && playing) Color(0xffffcc00).copy(alpha = 0.22f) else Color.White.copy(alpha = 0.1f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.2f), CircleShape)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (active) {
                            Box(
                                Modifier.size(6.dp).clip(CircleShape)
                                    .background(if (playing) Color(0xffffcc00) else Color.White.copy(alpha = 0.7f)),
                            )
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(
                            badge,
                            color = if (active && playing) Color(0xffffe082) else Color.White.copy(alpha = 0.82f),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    Text(accountName, color = Color.White.copy(alpha = 0.72f), fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(6.dp))
                    TextButton(onClick = onLogout, modifier = Modifier.testTag("yandexLogout")) {
                        Text("Выйти", color = Color.White.copy(alpha = 0.88f))
                    }
                }
                Text(
                    "Моя волна",
                    color = Color.White,
                    fontSize = 32.sp,
                    lineHeight = 36.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.6).sp,
                )
                Text(
                    subtitle,
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        Modifier
                            .height(44.dp)
                            .clip(CircleShape)
                            .background(Color(0xffffcc00))
                            .clickable(role = Role.Button, onClick = onPrimary)
                            .testTag("yandexWavePrimary")
                            .padding(horizontal = 20.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (starting) {
                            CircularProgressIndicator(Modifier.size(18.dp), color = Color(0xff1a1610), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        }
                        Text(
                            when {
                                starting -> "Загружаем…"
                                active && playing -> "⏸ Пауза"
                                else -> "▶ Слушать"
                            },
                            color = Color(0xff1a1610),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    Row(
                        Modifier
                            .height(44.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .border(0.75.dp, Color.White.copy(alpha = 0.22f), CircleShape)
                            .clickable(role = Role.Button, onClick = onSettings)
                            .semantics { contentDescription = "Настроить волну" }
                            .testTag("yandexWaveSettingsButton")
                            .padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("⚙ Настроить", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun YandexSettingChip(label: String, selected: Boolean, onClick: () -> Unit, tag: String? = null) {
    val shape = RoundedCornerShape(workspaceGeometry().buttonRadius)
    Box(
        Modifier
            .clip(shape)
            .background(if (selected) Color(0xffffcc00) else MaterialTheme.colors.surface)
            .border(1.dp, if (selected) Color.Transparent else MaterialTheme.colors.onSurface.copy(alpha = 0.12f), shape)
            .clickable(role = Role.Button, onClick = onClick)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .padding(horizontal = 13.dp, vertical = 8.dp),
    ) {
        Text(
            label,
            color = if (selected) Color(0xff1a1610) else MaterialTheme.colors.onSurface,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
        )
    }
}

@Composable
private fun WaveSettingGroup(title: String, content: @Composable () -> Unit) {
    val p = workspaceColors()
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, color = p.text.copy(alpha = 0.7f), fontSize = 13.sp, fontWeight = FontWeight.Medium)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) { content() }
    }
}

@Composable
private fun YandexWaveSettingsCard(
    initial: YandexWaveSettings,
    serverGroups: List<YandexWaveSettingGroup>,
    serverChoice: Map<String, String>,
    onDismiss: () -> Unit,
    onListen: (YandexWaveSettings, Map<String, String>) -> Unit,
) {
    val p = workspaceColors()
    var draft by remember(initial) { mutableStateOf(initial) }
    var choice by remember(serverChoice) { mutableStateOf(serverChoice) }
    val coveredIds = remember(serverGroups) { serverGroups.map { it.id }.toSet() }
    ProviderWorkspaceCard(
        modifier = Modifier.fillMaxWidth()
            .testTag("yandexWaveSettingsCard"),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Настройки волны",
                    color = p.text,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onDismiss) { Text("Назад", color = p.muted) }
            }
            if ("contexts" !in coveredIds && "activity" !in coveredIds) {
                WaveSettingGroup("Занятие") {
                    YandexWaveSettings.Activity.entries.forEach { value ->
                        YandexSettingChip(
                            value.label(),
                            selected = draft.activity == value,
                            onClick = { draft = draft.copy(activity = value) },
                            tag = "waveActivity-${value.name}",
                        )
                    }
                }
            }
            if ("moodEnergy" !in coveredIds && "mood" !in coveredIds) {
                WaveSettingGroup("Настроение") {
                    YandexWaveSettings.Mood.entries.forEach { value ->
                        YandexSettingChip(
                            value.label(),
                            selected = draft.mood == value,
                            onClick = { draft = draft.copy(mood = value) },
                            tag = "waveMood-${value.name}",
                        )
                    }
                }
            }
            if ("diversity" !in coveredIds && "character" !in coveredIds) {
                WaveSettingGroup("Характер") {
                    YandexWaveSettings.Character.entries.forEach { value ->
                        YandexSettingChip(
                            value.label(),
                            selected = draft.character == value,
                            onClick = { draft = draft.copy(character = value) },
                            tag = "waveCharacter-${value.name}",
                        )
                    }
                }
            }
            if ("language" !in coveredIds) {
                WaveSettingGroup("Язык") {
                    YandexWaveSettings.Language.entries.forEach { value ->
                        YandexSettingChip(
                            value.label(),
                            selected = draft.language == value,
                            onClick = { draft = draft.copy(language = value) },
                            tag = "waveLanguage-${value.name}",
                        )
                    }
                }
            }
            serverGroups.forEach { group ->
                val title = if (group.id == "contexts" && group.title == "contexts") "Настроение" else group.title
                WaveSettingGroup(title) {
                    val hasUnspecified = group.values.any { it.unspecified }
                    if (!hasUnspecified) {
                        YandexSettingChip(
                            "Любое",
                            selected = choice[group.id] == null,
                            onClick = { choice = choice - group.id },
                            tag = "waveServer-${group.id}-default",
                        )
                    }
                    group.values.forEach { value ->
                        val selected = choice[group.id] == value.id || (value.unspecified && choice[group.id] == null)
                        YandexSettingChip(
                            value.title,
                            selected = selected,
                            onClick = {
                                choice = if (value.unspecified || choice[group.id] == value.id) {
                                    choice - group.id
                                } else {
                                    choice + (group.id to value.id)
                                }
                            },
                            tag = "waveServer-${group.id}-${value.id}",
                        )
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = {
                        draft = YandexWaveSettings.DEFAULTS
                        choice = emptyMap()
                    },
                    modifier = Modifier.testTag("yandexWaveReset"),
                ) { Text("Сбросить", color = p.muted) }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = { onListen(draft, choice) },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        backgroundColor = Color(0xffffcc00),
                        contentColor = Color(0xff1a1610),
                    ),
                    modifier = Modifier.testTag("yandexWaveApply"),
                ) { Text("Слушать", fontWeight = FontWeight.Bold) }
            }
        }
    }
}

@Composable
internal fun YandexPlaylistCard(playlist: YandexPlaylist, onClick: () -> Unit) {
    val p = workspaceColors()
    // Cover clips itself; the text column is not clipped so long author names never lose their first glyphs.
    Column(
        Modifier
            .width(164.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("yandexPlaylist-${playlist.kind}"),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        YandexCoverBox(
            playlist.artworkUrl,
            Modifier.size(164.dp),
            corner = 18.dp,
            symbol = "♫",
            symbolSize = 28.sp,
        )
        Text(
            playlist.title,
            color = p.text,
            style = MaterialTheme.typography.subtitle2,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
        Text(
            listOfNotNull(
                playlist.ownerName?.takeIf { it.isNotBlank() },
                "${playlist.trackCount} треков",
            ).joinToString(" · "),
            color = p.text.copy(alpha = 0.62f),
            style = MaterialTheme.typography.caption,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
        )
    }
}

@Composable
private fun YandexAlbumCard(album: YandexAlbum, modifier: Modifier, onOpen: () -> Unit) {
    val p = workspaceColors()
    Column(modifier.clip(RoundedCornerShape(workspaceGeometry().cardRadius))
        .clickable(role = Role.Button, onClick = onOpen).testTag("yandexAlbum-${album.id}"),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        YandexCoverBox(album.artworkUrl, Modifier.fillMaxWidth().height(116.dp), corner = 14.dp,
            symbol = "♫", symbolSize = 24.sp)
        Text(album.title, color = p.text, style = MaterialTheme.typography.subtitle2,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(album.artist.takeIf { it.isNotBlank() }, album.year?.toString()).joinToString(" · "),
            color = p.muted, style = MaterialTheme.typography.caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun YandexTrackListCard(
    title: String,
    tracks: List<Track>,
    likedIds: Set<String>,
    canPlay: Boolean,
    busy: Boolean,
    resolvingId: String?,
    likingId: String?,
    activeTrackId: String? = null,
    activePlaying: Boolean = false,
    onPlay: (Track) -> Unit,
    onLike: (Track) -> Unit,
    onOpenAlbum: ((Track) -> Unit)? = null,
    activeOccurrenceIndex: Int? = null,
    onPlayOccurrence: ((Int, Track) -> Boolean)? = null,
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
            Column(Modifier.padding(vertical = 4.dp)) {
                tracks.forEachIndexed { index, track ->
                    key(track.id, index) {
                        if (index > 0) {
                            Divider(color = p.text.copy(alpha = 0.08f), modifier = Modifier.padding(start = 70.dp))
                        }
                        val isActive = if (onPlayOccurrence == null) activeTrackId == track.id.id else activeOccurrenceIndex == index
                        YandexTrackRow(
                            track = track,
                            liked = track.id.id in likedIds,
                            canPlay = canPlay,
                            busy = busy,
                            resolving = resolvingId == track.id.id,
                            liking = likingId == track.id.id,
                            isActive = isActive,
                            isPlaying = isActive && activePlaying,
                            occurrenceIndex = index.takeIf { onPlayOccurrence != null },
                            onPlay = { if (onPlayOccurrence != null) onPlayOccurrence(index, track) else { onPlay(track); true } },
                            onLike = { onLike(track) },
                            onOpenAlbum = if (onOpenAlbum != null && track.albumId?.let(::validYandexAlbumId) == true)
                                { { onOpenAlbum(track) } } else null,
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
    liked: Boolean,
    canPlay: Boolean,
    busy: Boolean,
    resolving: Boolean,
    liking: Boolean,
    isActive: Boolean = false,
    isPlaying: Boolean = false,
    onPlay: () -> Boolean,
    onLike: () -> Unit,
    onOpenAlbum: (() -> Unit)? = null,
    occurrenceIndex: Int? = null,
) {
    val p = workspaceColors()
    val enabled = canPlay && (!busy || isActive) && !resolving
    // Like the real chat-list menu action, both click surfaces and the direct
    // accessibility action dispatch the same enabled + page/owner guarded
    // callback. It remains safe when an accessibility client retains it after
    // the Compose clickable node (and its feedback sound local) is detached.
    val dispatchPlay: () -> Boolean = { enabled && onPlay() }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (isActive) Modifier.background(p.selection) else Modifier)
            .then(if (enabled) Modifier.clickable(onClick = { dispatchPlay() }) else Modifier)
            .then(if (enabled && occurrenceIndex != null) Modifier.semantics {
                customActions = listOf(CustomAccessibilityAction(if (isPlaying) "Пауза" else "Слушать", dispatchPlay))
            } else Modifier)
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag(if (occurrenceIndex != null) {
                if (isActive) "yandexActiveAlbumTrack-$occurrenceIndex" else "yandexAlbumTrack-$occurrenceIndex"
            } else if (isActive) "yandexActiveTrackRow-${track.id.id}" else "yandexTrackRow-${track.id.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        YandexCoverBox(
            track.artworkUrl,
            Modifier.size(46.dp),
            corner = 12.dp,
            symbol = "♫",
            symbolSize = 18.sp,
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                track.title,
                style = MaterialTheme.typography.subtitle1,
                color = if (isActive) p.accentInk else p.text,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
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
            if (onOpenAlbum != null) {
                TextButton(onClick = onOpenAlbum, modifier = Modifier.testTag("yandexOpenAlbum-${track.id.id}")) {
                    Text("Альбом", color = p.accentInk, style = MaterialTheme.typography.caption)
                }
            }
            val duration = formatDuration(track.durationMs)
            if (duration.isNotBlank()) {
                Text(duration, style = MaterialTheme.typography.caption, color = p.muted)
            }
        }
        Box(
            Modifier
                .size(38.dp)
                .clip(CircleShape)
                .clickable(enabled = !liking, role = Role.Button, onClick = onLike)
                .semantics { contentDescription = if (liked) "Убрать из «Мне нравится»" else "Мне нравится" }
                .testTag("yandexLike-${track.id.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (liked) "♥" else "♡",
                color = if (liked) Color(0xffff5c8a) else p.muted,
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        if (canPlay) {
            TextButton(enabled = enabled, onClick = { dispatchPlay() }) {
                Text(
                    when {
                        resolving -> "…"
                        isPlaying -> "Пауза"
                        else -> "Слушать"
                    },
                    color = if (enabled) p.accentInk else p.muted,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
