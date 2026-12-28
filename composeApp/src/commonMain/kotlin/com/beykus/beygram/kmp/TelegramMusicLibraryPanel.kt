package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class TelegramMusicLibraryBinding(
    val gateway: TelegramMusicGateway,
    val play: ((TelegramMusicLibrarySearch, TelegramMusicLibraryRow, () -> Boolean, (TelegramMusicLibraryPlayResult) -> Unit) -> Unit)?,
    val visible: Boolean = true,
)

internal val LocalTelegramMusicLibrary = staticCompositionLocalOf<TelegramMusicLibraryBinding?> { null }

@Composable
internal fun TelegramMusicLibraryPanel(binding: TelegramMusicLibraryBinding) {
    val gateway = binding.gateway
    val owner by gateway.identity.collectAsState(initial = null)
    val store = LocalTelegramPlaylistStore.current
    val currentBinding by rememberUpdatedState(binding)
    var playlists by remember(gateway, owner, store) { mutableStateOf(false) }
    val identity = owner
    if (store != null && identity != null && gateway.currentIdentity() == identity) {
        if (playlists) {
            TelegramLocalPlaylistPane(binding, store, identity) { playlists = false }
            return
        }
        TextButton(
            onClick = { if (gateway.currentIdentity() == identity && currentBinding.visible) playlists = true },
            enabled = binding.visible,
            modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistBrowse"),
        ) { Text("Плейлисты", color = workspaceColors().accentInk) }
    }
    TelegramMusicSearchPane(binding, store)
}

@Composable
private fun TelegramMusicSearchPane(binding: TelegramMusicLibraryBinding, playlistStore: TelegramLocalPlaylistStore?) {
    val gateway = binding.gateway
    val identity by gateway.identity.collectAsState(initial = null)
    val connected by gateway.connected.collectAsState(initial = false)
    val currentBinding by rememberUpdatedState(binding)
    val recentStore = LocalTelegramRecentStore.current?.takeIf { gateway.recentSupported }
    val recentRevision by (recentStore?.revision?.collectAsState() ?: remember { mutableStateOf(0L) })
    val p = workspaceColors()
    val scope = rememberCoroutineScope()
    var query by remember(gateway, identity) { mutableStateOf("") }
    var submission by remember(gateway, identity) { mutableStateOf(0) }
    val showingRecent = query.isBlank() && recentStore != null
    // Recent store updates must not reset an unrelated active search query.
    val activeRevision = if (showingRecent) recentRevision else 0L
    var active by remember(gateway, identity) { mutableStateOf<TelegramMusicLibrarySearch?>(null) }
    var rows by remember(gateway, identity) { mutableStateOf(emptyList<TelegramMusicLibraryRow>()) }
    var loading by remember(gateway, identity) { mutableStateOf(false) }
    var error by remember(gateway, identity) { mutableStateOf<String?>(null) }
    var more by remember(gateway, identity) { mutableStateOf(false) }
    var searched by remember(gateway, identity) { mutableStateOf(false) }
    var selecting by remember(gateway, identity) { mutableStateOf<TelegramMusicLibraryRow?>(null) }
    var playbackNote by remember(gateway, identity) { mutableStateOf<String?>(null) }
    var adding by remember(gateway, identity, playlistStore) { mutableStateOf<TelegramMusicLibraryRow?>(null) }

    fun reset() {
        active?.close()
        active = null
        rows = emptyList()
        more = false
        loading = false
        searched = false
        error = null
        selecting = null
        adding = null
        playbackNote = null
    }
    fun apply(source: TelegramMusicLibrarySearch, result: TelegramMusicLibraryResult) {
        if (active !== source) return
        loading = false
        searched = true
        if (!source.isCurrent() || result == TelegramMusicLibraryResult.Invalidated) {
            reset()
            error = "Данные Telegram изменились. Повторите запрос."
            return
        }
        when (result) {
            is TelegramMusicLibraryResult.Page -> {
                rows = rows + result.rows
                more = result.hasMore
                error = null
            }
            TelegramMusicLibraryResult.Unavailable -> {
                error = "Не удалось проверить результаты Telegram. Повторите запрос."
                more = true
            }
            TelegramMusicLibraryResult.Invalidated -> Unit
        }
    }

    DisposableEffect(gateway, identity) {
        onDispose { active?.close() }
    }
    LaunchedEffect(gateway, identity, connected, query, submission, recentStore, activeRevision) {
        reset()
        val needle = query.trim()
        val owner = identity ?: return@LaunchedEffect
        if (!connected || (needle.isBlank() && recentStore == null)) return@LaunchedEffect
        loading = true
        if (needle.isNotBlank()) delay(350)
        fun wanted() = gateway.currentIdentity() == owner && gateway.connectedNow() && query.trim() == needle &&
            (needle.isNotBlank() || recentStore?.revision?.value == activeRevision)
        if (!wanted()) { loading = false; return@LaunchedEffect }
        val source = if (needle.isBlank() && recentStore != null) {
            when (val saved = recentStore.load(owner.owner,::wanted)) {
                TelegramRecentRead.Unavailable -> {
                    loading = false
                    searched = true
                    error = "Не удалось прочитать недавние аудиозаписи. Повторите запрос."
                    return@LaunchedEffect
                }
                is TelegramRecentRead.Ready -> {
                    if (!wanted()) { loading = false; return@LaunchedEffect }
                    if (saved.entries.isEmpty()) {
                        loading = false
                        searched = true
                        return@LaunchedEffect
                    }
                    gateway.openRecentLibrary(saved.entries.map { it.origin },owner)
                }
            }
        } else gateway.openLibrarySearch(needle,owner)
        if (source == null) {
            loading = false
            searched = true
            error = if (needle.isBlank()) "Недавние аудиозаписи недоступны. Повторите запрос." else "Поиск Telegram недоступен. Повторите запрос."
            return@LaunchedEffect
        }
        if (!wanted() || !source.isCurrent()) {
            source.close()
            loading = false
            return@LaunchedEffect
        }
        active = source
        apply(source, source.loadNext())
    }
    LaunchedEffect(active) {
        val source = active ?: return@LaunchedEffect
        source.validity.collect { valid ->
            if (!valid && active === source) {
                reset()
                error = "Данные Telegram изменились. Повторите поиск."
            }
        }
    }
    fun submit() {
        if (!currentBinding.visible || (query.isBlank() && recentStore == null) || !connected) return
        reset()
        submission++
    }
    val source = active
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Музыка из Telegram", color = p.text, fontSize = 21.sp)
        TextField(
            value = query,
            onValueChange = { if (currentBinding.visible) { reset(); query = it.take(TELEGRAM_LIBRARY_QUERY_LIMIT) } },
            modifier = Modifier.fillMaxWidth().testTag("telegramMusicQuery"),
            enabled = binding.visible && identity != null && connected,
            placeholder = { Text("Название трека или исполнитель", color = p.muted) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }),
            trailingIcon = {
                TextButton(onClick = { submit() },
                    enabled = binding.visible && connected && identity != null && query.isNotBlank(),
                    modifier = Modifier.testTag("telegramMusicSearch")) { Text("Найти", color = p.accentInk) }
            },
            colors = TextFieldDefaults.textFieldColors(backgroundColor = p.soft, textColor = p.text, cursorColor = p.accentInk),
            shape = RoundedCornerShape(16.dp),
        )
        if (showingRecent) Text("Недавние", color = p.text, fontSize = 19.sp, modifier = Modifier.testTag("telegramRecentHeading"))
        when {
            identity == null || !connected -> Text("Подключитесь к Telegram для поиска аудио.", color = p.muted)
            loading -> Text(if (showingRecent) "Проверяем доступ к недавним аудиозаписям…" else "Поиск и проверка доступа…", color = p.muted, modifier = Modifier.testTag(if (showingRecent) "telegramRecentLoading" else "telegramMusicLoading"))
            error != null -> Text(error.orEmpty(), color = p.muted, modifier = Modifier.testTag(if (showingRecent) "telegramRecentError" else "telegramMusicError"))
            showingRecent && searched && rows.isEmpty() -> Text("Нет доступных недавних аудиозаписей. Здесь появятся прослушанные треки.", color = p.muted, modifier = Modifier.testTag("telegramRecentEmpty"))
            !showingRecent && query.isBlank() -> Text("Поиск по аудиосообщениям вашего аккаунта Telegram.", color = p.muted)
            searched && rows.isEmpty() -> Text("Доступных аудиозаписей не найдено.", color = p.muted, modifier = Modifier.testTag("telegramMusicEmpty"))
        }
        if (source != null && source.isCurrent() && identity == source.identity && connected) {
            rows.forEachIndexed { index, row ->
                val playable = binding.visible && binding.play != null && selecting == null && adding == null && source.validRow(row)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.soft)
                        .clickable(enabled = playable, role = Role.Button) {
                            if (!currentBinding.visible || active !== source || !source.validRow(row)) return@clickable
                            selecting = row
                            playbackNote = null
                            currentBinding.play?.invoke(source,row,{
                                currentBinding.visible && active === source && selecting === row && source.validRow(row)
                            }) { outcome ->
                                if (active === source && selecting === row) {
                                    selecting = null
                                    playbackNote = when (outcome) {
                                        TelegramMusicLibraryPlayResult.Started -> null
                                        TelegramMusicLibraryPlayResult.Denied -> "Аудиозапись больше недоступна."
                                        TelegramMusicLibraryPlayResult.Unavailable -> "Не удалось открыть аудиозапись. Повторите."
                                    }
                                }
                            }
                        }.testTag(if (showingRecent) "telegramRecentRow-$index" else "telegramMusicRow-$index").padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("♫", color = p.accentInk, fontSize = 24.sp)
                    Column(Modifier.weight(1f)) {
                        Text(row.metadata.title, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (row.metadata.artist.isNotBlank()) Text(row.metadata.artist, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    val seconds = row.metadata.durationMs?.div(1000)
                    if (seconds != null) Text("${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}", color = p.muted)
                    if (selecting === row) CircularProgressIndicator(Modifier.size(20.dp), color = p.accentInk, strokeWidth = 2.dp)
                    else Text("▶", color = p.accentInk)
                    if (playlistStore != null) TextButton(
                        onClick = {
                            if (currentBinding.visible && active === source && selecting == null && source.validRow(row)) {
                                playbackNote = null
                                adding = row
                            }
                        },
                        enabled = binding.visible && selecting == null && adding == null && source.validRow(row),
                        modifier = Modifier.size(48.dp).testTag("telegramPlaylistAdd-$index")
                            .semantics { contentDescription = "Добавить в плейлист" },
                        contentPadding = PaddingValues(0.dp),
                    ) { Text("+", color = p.accentInk, fontSize = 21.sp) }
                }
            }
            if (more) TextButton(
                enabled = binding.visible && !loading,
                modifier = Modifier.testTag(if (showingRecent) "telegramRecentMore" else "telegramMusicMore"),
                onClick = {
                    if (loading || !currentBinding.visible || active !== source || !source.isCurrent()) return@TextButton
                    loading = true
                    scope.launch { apply(source,source.loadNext()) }
                },
            ) { Text(if (error != null) "Повторить" else "Показать ещё", color = p.accentInk) }
        } else if (error != null && (query.isNotBlank() || showingRecent)) {
            TextButton(onClick = { submit() }, enabled = binding.visible && connected) { Text("Повторить", color = p.accentInk) }
        }
        playbackNote?.let { Text(it, color = p.muted) }
    }
    val picked = adding
    val owner = identity
    if (playlistStore != null && picked != null && source != null && owner != null &&
        binding.visible && source.identity == owner && source.validRow(picked)) {
        TelegramPlaylistAddDialog(
            playlistStore, owner, source, picked,
            current = {
                currentBinding.visible && gateway.currentIdentity() == owner &&
                    active === source && adding === picked && source.validRow(picked)
            },
            onDismiss = { if (adding === picked) adding = null },
            onAdded = {
                if (adding === picked) {
                    adding = null
                    playbackNote = "Добавлено в плейлист."
                }
            },
        )
    }
}
