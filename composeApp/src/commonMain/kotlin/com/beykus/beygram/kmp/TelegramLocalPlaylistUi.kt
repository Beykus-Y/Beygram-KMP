package com.beykus.beygram.kmp

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.beykus.beygram.kmp.ui.workspaceColors
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

private fun TelegramPlaylistWrite.Refused.hint() = when (this) {
    TelegramPlaylistWrite.Refused.InvalidTitle -> "Введите название плейлиста."
    TelegramPlaylistWrite.Refused.Limit -> "Достигнут лимит плейлистов или треков."
    TelegramPlaylistWrite.Refused.Unavailable -> "Не удалось сохранить плейлист. Повторите."
}

private data class PlaylistDiskView(val revision: Long, val state: TelegramLocalPlaylistState?)
private data class PlaylistEdit(val id: Long?, val title: String)

@Composable
internal fun TelegramLocalPlaylistPane(
    binding: TelegramMusicLibraryBinding,
    store: TelegramLocalPlaylistStore,
    identity: TelegramMusicIdentity,
    onBack: () -> Unit,
) {
    val gateway = binding.gateway
    val currentBinding by rememberUpdatedState(binding)
    val scope = rememberCoroutineScope()
    val p = workspaceColors()
    val revision by store.revision.collectAsState()
    val mounted = remember(gateway, identity, store) { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun current() = mounted.value && currentBinding.visible && gateway.currentIdentity() == identity

    var disk by remember(gateway, identity, store) { mutableStateOf<PlaylistDiskView?>(null) }
    var retry by remember(gateway, identity, store) { mutableIntStateOf(0) }
    var selected by remember(gateway, identity, store) { mutableStateOf<Long?>(null) }
    var edit by remember(gateway, identity, store) { mutableStateOf<PlaylistEdit?>(null) }
    var deleting by remember(gateway, identity, store) { mutableStateOf<TelegramLocalPlaylist?>(null) }
    var busy by remember(gateway, identity, store) { mutableStateOf(false) }
    var note by remember(gateway, identity, store) { mutableStateOf<String?>(null) }
    val observed = disk?.takeIf { it.revision == revision && current() }
    val lists = observed?.state?.playlists
    val list = lists?.firstOrNull { it.id == selected }

    LaunchedEffect(gateway, identity, store, revision, retry, binding.visible) {
        if (!current()) return@LaunchedEffect
        val expected = revision
        val value = store.load(identity.owner) { current() && store.revision.value == expected }
        if (current() && store.revision.value == expected) disk = PlaylistDiskView(expected, value)
    }
    fun submitEdit(request: PlaylistEdit, title: String) {
        if (busy || edit !== request || !current() || selected != request.id) return
        busy = true
        note = null
        scope.launch {
            fun wanted() = current() && edit === request && selected == request.id
            val result = if (request.id == null) store.create(identity.owner, title, ::wanted)
                else store.rename(identity.owner, request.id, title, ::wanted)
            busy = false
            if (!wanted()) return@launch
            when (result) {
                is TelegramPlaylistWrite.Applied -> {
                    edit = null
                    selected = result.id
                }
                is TelegramPlaylistWrite.Refused -> note = result.hint()
            }
        }
    }

    Column(Modifier.fillMaxWidth().testTag("telegramPlaylistPane"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = {
                    if (current() && !busy) {
                        note = null
                        if (selected == null) onBack() else selected = null
                    }
                },
                enabled = current() && !busy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistBack"),
            ) { Text("Назад", color = p.accentInk) }
            Text(list?.title ?: "Плейлисты", color = p.text, fontSize = 21.sp,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            !current() -> Unit
            observed == null -> Text("Читаем плейлисты…", color = p.muted)
            lists == null -> {
                Text("Не удалось прочитать плейлисты.", color = p.muted)
                TextButton(onClick = { disk = null; retry++ }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("Повторить", color = p.accentInk)
                }
            }
            selected == null -> {
                TextButton(onClick = { if (current() && !busy) { note = null; edit = PlaylistEdit(null, "") } },
                    enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistCreate")) {
                    Text("Создать плейлист", color = p.accentInk)
                }
                if (lists.isEmpty()) Text("Здесь будут ваши плейлисты из аудио Telegram.", color = p.muted)
                for (entry in lists) Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(12.dp)).background(p.soft)
                        .clickable(enabled = !busy, role = Role.Button) {
                            if (current() && !busy && store.revision.value == revision) { note = null; selected = entry.id }
                        }.testTag("telegramPlaylistOpen-${entry.id}").padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(entry.title, color = p.text, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            list == null -> Text("Плейлист больше недоступен.", color = p.muted)
            else -> {
                // Compact uses two short actions on separate lines when the
                // viewport or scaled text cannot fit them side by side.
                val rename: @Composable (Modifier) -> Unit = { modifier ->
                    TextButton(onClick = { if (current() && !busy) { note = null; edit = PlaylistEdit(list.id, list.title) } },
                        enabled = !busy, modifier = modifier.heightIn(min = 48.dp).testTag("telegramPlaylistRename")) {
                        Text("Переименовать", color = p.accentInk)
                    }
                }
                val remove: @Composable (Modifier) -> Unit = { modifier ->
                    TextButton(onClick = { if (current() && !busy) { note = null; deleting = list } },
                        enabled = !busy, modifier = modifier.heightIn(min = 48.dp).testTag("telegramPlaylistDelete")) {
                        Text("Удалить плейлист", color = p.accentInk)
                    }
                }
                if (LocalCompactMusicLayout.current) Column { rename(Modifier); remove(Modifier) }
                else Row { rename(Modifier); remove(Modifier) }
                TelegramLocalPlaylistTracks(binding, store, identity, list, revision) {
                    current() && selected == list.id && store.revision.value == revision
                }
            }
        }
    }
    val requested = edit
    if (requested != null && current()) key(requested) {
        var title by remember { mutableStateOf(requested.title) }
        AlertDialog(
            onDismissRequest = { if (!busy) { edit = null; note = null } },
            title = { Text(if (requested.id == null) "Создать плейлист" else "Переименовать плейлист") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(value = title, onValueChange = { localPlaylistTitleInput(it)?.let { accepted -> title = accepted } },
                        enabled = !busy, singleLine = true, label = { Text("Название") },
                        modifier = Modifier.fillMaxWidth().testTag("telegramPlaylistTitle"))
                    note?.let { Text(it, color = MaterialTheme.colors.error) }
                }
            },
            confirmButton = {
                TextButton(onClick = { submitEdit(requested, title) }, enabled = !busy && localPlaylistTitle(title) != null,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistSave")) { Text("Сохранить") }
            },
            dismissButton = { TextButton(onClick = { edit = null; note = null }, enabled = !busy) { Text("Отмена") } },
        )
    }
    val victim = deleting
    if (victim != null && current()) AlertDialog(
        onDismissRequest = { if (!busy) { deleting = null; note = null } },
        title = { Text("Удалить плейлист?") },
        text = { Text(note ?: "Аудиозаписи в Telegram останутся на месте.") },
        confirmButton = {
            TextButton(
                onClick = {
                    if (!current() || busy || selected != victim.id || deleting !== victim) return@TextButton
                    busy = true
                    scope.launch {
                        fun wanted() = current() && selected == victim.id && deleting === victim
                        val result = store.delete(identity.owner, victim.id, ::wanted)
                        busy = false
                        if (wanted()) when (result) {
                            is TelegramPlaylistWrite.Applied -> { selected = null; deleting = null }
                            is TelegramPlaylistWrite.Refused -> note = result.hint()
                        }
                    }
                },
                enabled = !busy,
                modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistConfirmDelete"),
            ) { Text("Удалить") }
        },
        dismissButton = { TextButton(onClick = { deleting = null; note = null }, enabled = !busy) { Text("Отмена") } },
    )
}

@Composable
private fun TelegramLocalPlaylistTracks(
    binding: TelegramMusicLibraryBinding,
    store: TelegramLocalPlaylistStore,
    identity: TelegramMusicIdentity,
    list: TelegramLocalPlaylist,
    revision: Long,
    routeCurrent: () -> Boolean,
) {
    val gateway = binding.gateway
    val currentBinding by rememberUpdatedState(binding)
    val currentRoute by rememberUpdatedState(routeCurrent)
    val connected by gateway.connected.collectAsState(initial = false)
    val mounted = remember(gateway, identity, list.id, revision) { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    val p = workspaceColors()
    val scope = rememberCoroutineScope()
    fun current() = mounted.value && currentRoute() && currentBinding.visible && gateway.currentIdentity() == identity
    var source by remember(mounted) { mutableStateOf<TelegramMusicLibrarySearch?>(null) }
    var retry by remember(mounted) { mutableIntStateOf(0) }
    var rows by remember(mounted) { mutableStateOf(emptyList<TelegramMusicLibraryRow>()) }
    var loading by remember(mounted) { mutableStateOf(false) }
    var more by remember(mounted) { mutableStateOf(false) }
    var failed by remember(mounted) { mutableStateOf(false) }
    var busy by remember(mounted) { mutableStateOf<TelegramMusicLibraryRow?>(null) }
    var notice by remember(mounted) { mutableStateOf<String?>(null) }

    fun accept(active: TelegramMusicLibrarySearch, result: TelegramMusicLibraryResult) {
        if (!current() || source !== active) return
        loading = false
        if (!active.isCurrent() || result == TelegramMusicLibraryResult.Invalidated) {
            active.close()
            source = null
            rows = emptyList()
            failed = true
            return
        }
        when (result) {
            is TelegramMusicLibraryResult.Page -> {
                rows = rows + result.rows.filter { it.origin in list.origins && active.validRow(it) }
                more = result.hasMore
                failed = false
            }
            TelegramMusicLibraryResult.Unavailable -> { failed = true; more = true }
            TelegramMusicLibraryResult.Invalidated -> Unit
        }
    }

    LaunchedEffect(mounted, connected, retry, binding.visible) {
        source?.close()
        source = null
        rows = emptyList()
        more = false
        failed = false
        notice = null
        busy = null
        loading = false
        if (!current() || !connected || list.origins.isEmpty()) return@LaunchedEffect
        loading = true
        val active = gateway.openRecentLibrary(list.origins, identity)
        if (!current()) { active?.close(); return@LaunchedEffect }
        if (active == null || !active.isCurrent()) {
            active?.close()
            loading = false
            failed = true
            return@LaunchedEffect
        }
        source = active
        accept(active, active.loadNext())
    }
    val active = source
    DisposableEffect(active) { onDispose { active?.close() } }
    LaunchedEffect(active) {
        val watched = active ?: return@LaunchedEffect
        watched.validity.collect { valid ->
            if (!valid && source === watched) {
                watched.close()
                rows = emptyList()
                loading = false
                failed = true
                source = null
            }
        }
    }
    when {
        list.origins.isEmpty() -> Text("Нет треков. Добавьте аудио из поиска или недавних.", color = p.muted)
        !connected -> Text("Подключитесь к Telegram, чтобы проверить аудиозаписи.", color = p.muted)
        failed -> Text("Не удалось проверить некоторые аудиозаписи.", color = p.muted)
        loading && rows.isEmpty() -> Text("Проверяем доступ к трекам…", color = p.muted)
        rows.isEmpty() && !more -> Text("Нет доступных аудиозаписей.", color = p.muted)
    }
    if (active != null && current() && connected && active.isCurrent()) for ((index, row) in rows.withIndex()) {
        if (!active.validRow(row)) continue
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.soft),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val available = busy == null && binding.play != null
            fun wanted() = current() && source === active && active.validRow(row)
            Column(
                Modifier.weight(1f).heightIn(min = 52.dp).clickable(enabled = available, role = Role.Button) {
                    if (!wanted() || busy != null) return@clickable
                    val play = currentBinding.play ?: return@clickable
                    busy = row
                    notice = null
                    play(active, row, { wanted() && busy === row }) { result ->
                        if (busy === row) {
                            busy = null
                            if (wanted() && result != TelegramMusicLibraryPlayResult.Started)
                                notice = "Не удалось открыть аудиозапись."
                        }
                    }
                }.testTag("telegramPlaylistTrack-$index").padding(horizontal = 12.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(row.metadata.title, color = p.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.metadata.artist.isNotBlank())
                    Text(row.metadata.artist, color = p.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            TextButton(
                onClick = {
                    if (!wanted() || busy != null) return@TextButton
                    busy = row
                    notice = null
                    scope.launch {
                        val removed = store.remove(identity.owner, list.id, row.origin) { wanted() && busy === row }
                        if (busy === row) busy = null
                        if (wanted() && removed is TelegramPlaylistWrite.Refused) notice = removed.hint()
                    }
                },
                enabled = busy == null,
                modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistRemove-$index"),
            ) { Text("Убрать", color = p.accentInk) }
        }
    }
    if (connected && !loading && (failed || more)) TextButton(
        onClick = {
            if (!current() || loading) return@TextButton
            val page = source
            if (page == null || !page.isCurrent()) retry++ else {
                loading = true
                scope.launch { accept(page, page.loadNext()) }
            }
        }, modifier = Modifier.heightIn(min = 48.dp),
    ) { Text(if (failed) "Повторить" else "Показать ещё", color = p.accentInk) }
    notice?.let { Text(it, color = p.muted) }
}

@Composable
internal fun TelegramPlaylistAddDialog(
    store: TelegramLocalPlaylistStore,
    identity: TelegramMusicIdentity,
    source: TelegramMusicLibrarySearch,
    row: TelegramMusicLibraryRow,
    current: () -> Boolean,
    onDismiss: () -> Unit,
    onAdded: () -> Unit,
) {
    val live by rememberUpdatedState(current)
    val dismiss by rememberUpdatedState(onDismiss)
    val added by rememberUpdatedState(onAdded)
    val scope = rememberCoroutineScope()
    val revision by store.revision.collectAsState()
    val mounted = remember(store, identity, source, row) { mutableStateOf(true) }
    DisposableEffect(mounted) { onDispose { mounted.value = false } }
    fun wanted() = mounted.value && live() && source.validRow(row)
    var disk by remember(mounted) { mutableStateOf<PlaylistDiskView?>(null) }
    var busy by remember(mounted) { mutableStateOf(false) }
    var note by remember(mounted) { mutableStateOf<String?>(null) }
    var creating by remember(mounted) { mutableStateOf(false) }
    var title by remember(mounted) { mutableStateOf("") }
    LaunchedEffect(mounted, revision) {
        val expected = revision
        val value = store.load(identity.owner) { wanted() && store.revision.value == expected }
        if (wanted() && store.revision.value == expected) disk = PlaylistDiskView(expected, value)
    }
    if (!wanted()) return
    val observed = disk?.takeIf { it.revision == revision }
    AlertDialog(
        onDismissRequest = { if (!busy) dismiss() },
        title = { Text("Добавить в плейлист") },
        text = {
            Column(Modifier.heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                when {
                    observed == null -> Text("Читаем плейлисты…")
                    observed.state == null -> Text("Не удалось прочитать плейлисты.")
                    else -> {
                        if (creating) {
                            TextField(value = title,
                                onValueChange = { localPlaylistTitleInput(it)?.let { accepted -> title = accepted } },
                                enabled = !busy, singleLine = true, label = { Text("Название") },
                                modifier = Modifier.fillMaxWidth().testTag("telegramPlaylistAddTitle"))
                        } else TextButton(
                            onClick = {
                                if (wanted() && !busy && store.revision.value == revision) {
                                    note = null
                                    title = ""
                                    creating = true
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("telegramPlaylistAddCreate"),
                        ) { Text("Создать плейлист") }
                        if (!creating) for (list in observed.state.playlists) {
                            val contains = row.origin in list.origins
                            TextButton(
                                onClick = {
                                    if (busy || !wanted() || store.revision.value != revision) return@TextButton
                                    busy = true
                                    note = null
                                    scope.launch {
                                        val result = store.add(identity, list.id, source, row, ::wanted)
                                        busy = false
                                        if (wanted()) when (result) {
                                            is TelegramPlaylistWrite.Applied -> added()
                                            is TelegramPlaylistWrite.Refused -> note = result.hint()
                                        }
                                    }
                                },
                                enabled = !busy && !contains,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("telegramPlaylistAddTo-${list.id}"),
                            ) { Text(if (contains) "${list.title} · уже добавлен" else list.title, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                        }
                    }
                }
                note?.let { Text(it, color = MaterialTheme.colors.error) }
            }
        },
        confirmButton = {
            if (creating) TextButton(
                onClick = {
                    if (busy || !creating || !wanted() || observed?.state == null ||
                        store.revision.value != revision || localPlaylistTitle(title) == null) return@TextButton
                    busy = true
                    note = null
                    scope.launch {
                        val result = store.createFromRow(identity, title, source, row) { wanted() && creating }
                        busy = false
                        if (wanted() && creating) when (result) {
                            is TelegramPlaylistWrite.Applied -> added()
                            is TelegramPlaylistWrite.Refused -> note = result.hint()
                        }
                    }
                },
                enabled = !busy && observed?.state != null && localPlaylistTitle(title) != null,
                modifier = Modifier.heightIn(min = 48.dp).testTag("telegramPlaylistAddSave"),
            ) { Text("Создать и добавить") }
            else TextButton(onClick = { dismiss() }, enabled = !busy) { Text("Закрыть") }
        },
        dismissButton = {
            if (creating) TextButton(onClick = { creating = false; title = ""; note = null }, enabled = !busy) { Text("Назад") }
        },
    )
}
