package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*

internal const val TELEGRAM_PLAYLIST_TITLE_LIMIT = 80
private const val MAX_PLAYLISTS = 24
private const val MAX_PLAYLIST_TRACKS = 80
private const val MAX_PLAYLIST_ORIGINS = 320
private const val MAX_RECORD_BYTES = 32 * 1024

/** Common Kotlin implementation of the original code-point limit. Reject invalid
 * surrogate sequences rather than persisting replacement characters after encoding.
 * Scan even the discarded suffix so malformed input never becomes a valid title. */
internal fun localPlaylistTitleInput(raw: String): String? {
    var offset = 0
    var count = 0
    var end = 0
    while (offset < raw.length) {
        val code = raw[offset++].code
        if (code in 0xD800..0xDBFF) {
            if (offset >= raw.length || raw[offset].code !in 0xDC00..0xDFFF) return null
            offset++
        } else if (code in 0xDC00..0xDFFF) return null
        if (count < TELEGRAM_PLAYLIST_TITLE_LIMIT) end = offset
        count++
    }
    return raw.substring(0, end)
}

internal fun localPlaylistTitle(raw: String): String? {
    val value = raw.trim()
    if (value.any { it.code in 0..31 || it.code in 127..159 }) return null
    return localPlaylistTitleInput(value)?.trim()?.takeIf { it.isNotEmpty() }
}

internal data class TelegramLocalPlaylist(val id: Long, val title: String, val origins: List<TelegramMusicOrigin> = emptyList())
internal data class TelegramLocalPlaylistState(val nextId: Long = 1L, val playlists: List<TelegramLocalPlaylist> = emptyList())

internal sealed interface TelegramPlaylistWrite {
    data class Applied(val id: Long) : TelegramPlaylistWrite
    enum class Refused : TelegramPlaylistWrite { InvalidTitle, Limit, Unavailable }
}

// UI remounts may refer to the same atomic record through a different object.
private val playlistDiskLock = Mutex()
private val playlistDiskRevision = MutableStateFlow(0L)

// A Compose surface can disappear while local I/O is suspended. Acquire and
// release the process-wide fence on a dispatcher which outlives that surface;
// otherwise cancellation/teardown can strand the lock on its retired dispatcher.
// This does not detach the caller Job or relax any live owner/row guards.
private suspend fun <T> withPlaylistDiskLock(action: suspend () -> T): T = withContext(Dispatchers.Default) {
    playlistDiskLock.withLock { action() }
}

/** Reuses the recent library's private atomic data and prior-state journal contract,
 * in a separate platform namespace. Only user-entered names and stable origins
 * are durable. No cached Telegram metadata, grants, file IDs, paths or URLs. */
internal class TelegramLocalPlaylistStore(private val disk: TelegramRecentStorage) {
    val revision = playlistDiskRevision.asStateFlow()

    private fun encode(owner: Long, state: TelegramLocalPlaylistState): String = buildJsonObject {
        put("version", 1)
        put("owner", owner)
        put("next_id", state.nextId)
        put("playlists", buildJsonArray {
            for (list in state.playlists) add(buildJsonObject {
                put("id", list.id)
                put("title", list.title)
                put("origins", buildJsonArray {
                    for (origin in list.origins) add(buildJsonObject {
                        put("chat", origin.chat)
                        put("message", origin.message)
                    })
                })
            })
        })
    }.toString().also { require(it.encodeToByteArray().size <= MAX_RECORD_BYTES) }

    private fun decode(owner: Long, raw: String): TelegramLocalPlaylistState {
        require(raw.length <= MAX_RECORD_BYTES && raw.encodeToByteArray().size <= MAX_RECORD_BYTES)
        val root = Json.parseToJsonElement(raw).jsonObject
        require(root.keys == setOf("version", "owner", "next_id", "playlists"))
        require(root.getValue("version").jsonPrimitive.int == 1 && root.getValue("owner").jsonPrimitive.long == owner)
        val nextId = root.getValue("next_id").jsonPrimitive.long
        require(nextId > 0L)
        val lists = root.getValue("playlists").jsonArray
        require(lists.size <= MAX_PLAYLISTS)
        val playlists = lists.map { record ->
            val list = record.jsonObject
            require(list.keys == setOf("id", "title", "origins"))
            val id = list.getValue("id").jsonPrimitive.long
            val title = list.getValue("title").jsonPrimitive.also { require(it.isString) }.content
            require(id in 1L until nextId && localPlaylistTitle(title) == title)
            val rows = list.getValue("origins").jsonArray
            require(rows.size <= MAX_PLAYLIST_TRACKS)
            val origins = rows.map { row ->
                val origin = row.jsonObject
                require(origin.keys == setOf("chat", "message"))
                TelegramMusicOrigin(owner, origin.getValue("chat").jsonPrimitive.long, origin.getValue("message").jsonPrimitive.long)
                    .also { require(it.valid) }
            }
            require(origins.distinct().size == origins.size)
            TelegramLocalPlaylist(id, title, origins)
        }
        require(playlists.map { it.id }.distinct().size == playlists.size)
        require(playlists.sumOf { it.origins.size } <= MAX_PLAYLIST_ORIGINS)
        return TelegramLocalPlaylistState(nextId, playlists)
    }

    private suspend fun restore(owner: Long, raw: String) {
        disk.write(owner, raw)
        disk.clearJournal(owner)
    }

    private suspend fun readLocked(owner: Long, current: () -> Boolean): TelegramLocalPlaylistState? {
        if (owner <= 0L || !current()) return null
        return try {
            val journal = disk.readJournal(owner)
            if (!current()) return null
            val raw = journal ?: disk.read(owner)
            if (!current()) return null
            val state = raw?.let { decode(owner, it) } ?: TelegramLocalPlaylistState()
            if (journal != null) restore(owner, journal)
            state.takeIf { current() }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    }

    suspend fun load(owner: Long, current: () -> Boolean): TelegramLocalPlaylistState? =
        withPlaylistDiskLock { readLocked(owner, current) }

    private suspend fun commit(
        owner: Long, before: TelegramLocalPlaylistState, after: TelegramLocalPlaylistState, current: () -> Boolean,
    ): Boolean {
        val caller = currentCoroutineContext()[Job]
        fun wanted() = caller?.isActive != false && current()
        return withContext(NonCancellable) {
            if (!wanted()) return@withContext false
            if (before == after) return@withContext true
            val old = encode(owner, before)
            val candidate = encode(owner, after)
            try {
                disk.writeJournal(owner, old)
                if (!wanted()) {
                    restore(owner, old)
                    return@withContext false
                }
                try { disk.write(owner, candidate) }
                catch (_: Exception) {
                    restore(owner, old)
                    return@withContext false
                }
                if (!wanted()) {
                    restore(owner, old)
                    return@withContext false
                }
                // The final live guard is the commit point. Failed rollback leaves
                // the prior-state journal authoritative through process restart.
                disk.clearJournal(owner)
                true
            } catch (_: Exception) { false }
            finally { playlistDiskRevision.update { it + 1L } }
        }
    }

    private suspend fun mutate(
        owner: Long, current: () -> Boolean,
        edit: (TelegramLocalPlaylistState) -> Pair<TelegramLocalPlaylistState, TelegramPlaylistWrite>,
    ): TelegramPlaylistWrite = withPlaylistDiskLock {
        val before = readLocked(owner, current) ?: return@withPlaylistDiskLock TelegramPlaylistWrite.Refused.Unavailable
        val (after, result) = edit(before)
        if (result is TelegramPlaylistWrite.Refused) return@withPlaylistDiskLock result
        if (commit(owner, before, after, current)) result else TelegramPlaylistWrite.Refused.Unavailable
    }

    suspend fun create(owner: Long, title: String, current: () -> Boolean): TelegramPlaylistWrite =
        createWithOrigin(owner, title, null, current)

    /** The Add dialog's create+append is one durable transaction, never an empty
     * orphan list on failure or retirement. As with add, an issued row remains
     * mandatory through the final commit guard. */
    suspend fun createFromRow(
        identity: TelegramMusicIdentity, title: String, source: TelegramMusicLibrarySearch,
        row: TelegramMusicLibraryRow, current: () -> Boolean,
    ): TelegramPlaylistWrite {
        val origin = row.origin
        fun wanted() = current() && source.identity == identity && origin.valid && origin.owner == identity.owner &&
            source.validRow(row)
        return createWithOrigin(identity.owner, title, origin, ::wanted)
    }

    private suspend fun createWithOrigin(
        owner: Long, title: String, origin: TelegramMusicOrigin?, current: () -> Boolean,
    ): TelegramPlaylistWrite {
        val name = localPlaylistTitle(title) ?: return TelegramPlaylistWrite.Refused.InvalidTitle
        return mutate(owner, current) { state ->
            if (state.playlists.size >= MAX_PLAYLISTS || state.nextId == Long.MAX_VALUE ||
                (origin != null && state.playlists.sumOf { it.origins.size } >= MAX_PLAYLIST_ORIGINS))
                state to TelegramPlaylistWrite.Refused.Limit
            else {
                val id = state.nextId
                state.copy(nextId = id + 1, playlists = state.playlists + TelegramLocalPlaylist(id, name, listOfNotNull(origin))) to
                    TelegramPlaylistWrite.Applied(id)
            }
        }
    }

    private suspend fun editList(
        owner: Long, id: Long, current: () -> Boolean,
        edit: (TelegramLocalPlaylistState, TelegramLocalPlaylist) -> Pair<TelegramLocalPlaylist?, TelegramPlaylistWrite>,
    ): TelegramPlaylistWrite = mutate(owner, current) { state ->
        val list = state.playlists.firstOrNull { it.id == id } ?: return@mutate state to TelegramPlaylistWrite.Refused.Unavailable
        val (next, result) = edit(state, list)
        if (result is TelegramPlaylistWrite.Refused) state to result
        else state.copy(playlists = state.playlists.mapNotNull { if (it.id == id) next else it }) to result
    }

    suspend fun rename(owner: Long, id: Long, title: String, current: () -> Boolean): TelegramPlaylistWrite {
        val name = localPlaylistTitle(title) ?: return TelegramPlaylistWrite.Refused.InvalidTitle
        return editList(owner, id, current) { _, list -> list.copy(title = name) to TelegramPlaylistWrite.Applied(id) }
    }

    suspend fun delete(owner: Long, id: Long, current: () -> Boolean): TelegramPlaylistWrite =
        editList(owner, id, current) { _, _ -> null to TelegramPlaylistWrite.Applied(id) }

    /** The caller cannot save an arbitrary native origin: it needs an issued
     * row from the exact still-live verified library session. No file grant. */
    suspend fun add(
        identity: TelegramMusicIdentity, id: Long, source: TelegramMusicLibrarySearch, row: TelegramMusicLibraryRow,
        current: () -> Boolean,
    ): TelegramPlaylistWrite {
        val origin = row.origin
        fun wanted() = current() && source.identity == identity && origin.valid && origin.owner == identity.owner &&
            source.validRow(row)
        return editList(identity.owner, id, ::wanted) { state, list ->
            when {
                origin in list.origins -> list to TelegramPlaylistWrite.Applied(id)
                list.origins.size >= MAX_PLAYLIST_TRACKS || state.playlists.sumOf { it.origins.size } >= MAX_PLAYLIST_ORIGINS ->
                    list to TelegramPlaylistWrite.Refused.Limit
                else -> list.copy(origins = list.origins + origin) to TelegramPlaylistWrite.Applied(id)
            }
        }
    }

    suspend fun remove(owner: Long, id: Long, origin: TelegramMusicOrigin, current: () -> Boolean): TelegramPlaylistWrite =
        editList(owner, id, current) { _, list ->
            if (!origin.valid || origin.owner != owner || origin !in list.origins) list to TelegramPlaylistWrite.Refused.Unavailable
            else list.copy(origins = list.origins - origin) to TelegramPlaylistWrite.Applied(id)
        }

    suspend fun removeDenied(identity: TelegramMusicIdentity, denials: Set<TelegramMusicDenial>, current: () -> Boolean): Boolean {
        val scoped = denials.filter { it.identity == identity }
        if (scoped.isEmpty()) return true
        return withPlaylistDiskLock {
            val owner = identity.owner
            val before = readLocked(owner, current) ?: return@withPlaylistDiskLock false
            val after = before.copy(playlists = before.playlists.map { list ->
                list.copy(origins = list.origins.filterNot { origin -> scoped.any { it.matches(origin) } })
            })
            if (before == after) return@withPlaylistDiskLock current()
            if (!current()) return@withPlaylistDiskLock false
            // Removal of known-denied origins is safe even if authority retires
            // during the atomic write. Reopen still independently verifies each origin.
            withContext(NonCancellable) {
                try { disk.write(owner, encode(owner, after)); true }
                catch (_: Exception) { false }
                finally { playlistDiskRevision.update { it + 1L } }
            }
        }
    }
}

@Composable
internal expect fun rememberTelegramPlaylistStorage(): TelegramRecentStorage?

internal val LocalTelegramPlaylistStore = staticCompositionLocalOf<TelegramLocalPlaylistStore?> { null }

@Composable
internal fun rememberTelegramLocalPlaylists(gateway: TelegramMusicGateway?): TelegramLocalPlaylistStore? {
    if (gateway == null || !gateway.librarySupported || !gateway.recentSupported) return null
    val storage = rememberTelegramPlaylistStorage()
    val store = remember(storage) { storage?.let(::TelegramLocalPlaylistStore) } ?: return null
    LaunchedEffect(gateway, store) {
        val receipts = gateway.denialReceipts
        if (receipts != null) gateway.identity.collectLatest { identity ->
            identity ?: return@collectLatest
            var cursor: Long? = null
            receipts.collect { history ->
                if (gateway.currentIdentity() != identity) return@collect
                val floor = history.sequence - history.events.size
                val scopes = history.since((cursor ?: floor).coerceAtLeast(floor), identity).orEmpty()
                if (store.removeDenied(identity, scopes) { gateway.currentIdentity() == identity }) cursor = history.sequence
            }
        } else gateway.denials.collect { denials ->
            val identity = gateway.currentIdentity() ?: return@collect
            store.removeDenied(identity, denials) { gateway.currentIdentity() == identity }
        }
    }
    return store
}
