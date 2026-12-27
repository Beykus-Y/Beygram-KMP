package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import com.beykus.beygram.kmp.music.PlaybackRepeatMode
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import com.beykus.beygram.kmp.ui.UiMediaKind
import com.beykus.beygram.kmp.ui.UiMediaRef
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

/** Only stable owner/message identities may cross the process boundary, never the temporary file grant. */
internal data class TelegramMusicOrigin(val owner: Long,val chat: Long,val message: Long) {
    val valid get() = owner > 0L && chat != 0L && message > 0L
}

/** Live metadata/authority scoped to a verified TDLib account. Not serializable. */
internal class TelegramMusicTrack(
    val origin: TelegramMusicOrigin,
    val fileId: Int,
    val title: String,
    val artist: String,
    val durationMs: Long?,
    val allowed: () -> Boolean,
    val prepare: suspend () -> MusicMedia.Local?,
) {
    fun queueTrack() = QueueTrack(
        key = "telegram-audio:${origin.owner}:${origin.chat}:${origin.message}",
        title = title,artist = artist,durationMs = durationMs,
        resolve = { if (allowed()) prepare() else null },
        bgMixEligible = false,telegramMusic = this,
    )
}

internal data class TelegramMusicIdentity(val owner: Long,val epoch: Long,val probe: Long)
internal data class TelegramMusicDenial(val identity: TelegramMusicIdentity,val chat: Long,val message: Long? = null) {
    fun matches(origin: TelegramMusicOrigin) = origin.owner == identity.owner &&
        origin.chat == chat && (message == null || origin.message == message)
}
internal sealed interface TelegramMusicLookup {
    data class Found(val track: TelegramMusicTrack) : TelegramMusicLookup
    data object Denied : TelegramMusicLookup
    data object Unavailable : TelegramMusicLookup
}
internal interface TelegramMusicGateway {
    val supported: Boolean
    val librarySupported: Boolean get() = false
    val recentSupported: Boolean get() = false
    val denialReceipts: Flow<TelegramMusicDenialHistory>? get() = null
    suspend fun openRecentLibrary(origins: List<TelegramMusicOrigin>, identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? = null
    suspend fun openLibrarySearch(query: String, identity: TelegramMusicIdentity): TelegramMusicLibrarySearch? = null
    val identity: Flow<TelegramMusicIdentity?>
    val owner: Flow<Long?> get() = identity.map { it?.owner }.distinctUntilChanged()
    val denials: Flow<Set<TelegramMusicDenial>>
    val connected: Flow<Boolean>
    val authorityChanges: Flow<Unit>
    fun currentIdentity(): TelegramMusicIdentity?
    fun currentOwner(): Long? = currentIdentity()?.owner
    fun validClick(identity: TelegramMusicIdentity,ref: UiMediaRef): Boolean
    fun connectedNow(): Boolean
    /** Resolve fresh metadata/permissions only. Must never download or play. */
    suspend fun inspect(origin: TelegramMusicOrigin,identity: TelegramMusicIdentity): TelegramMusicLookup
    suspend fun resolve(origin: TelegramMusicOrigin): TelegramMusicTrack? =
        currentIdentity()?.let { (inspect(origin,it) as? TelegramMusicLookup.Found)?.track }
}

internal const val MAX_TELEGRAM_MUSIC_ITEMS = 80
private const val MAX_POSITION_MS = 86_400_000L
internal const val MUSIC_RESUME_AGE_MS = 7L * 24L * 60L * 60L * 1_000L

internal data class SavedTelegramMusicSession(
    val owner: Long,
    val origins: List<TelegramMusicOrigin>,
    val currentIndex: Int,
    val positionMs: Long,
    val shuffle: Boolean,
    val repeat: PlaybackRepeatMode,
) {
    fun valid(): Boolean = owner > 0L && origins.size in 1..MAX_TELEGRAM_MUSIC_ITEMS &&
        currentIndex in origins.indices && origins.all { it.valid && it.owner == owner } &&
        origins.distinct().size == origins.size && positionMs in 0L..MAX_POSITION_MS
}

internal fun MusicSession.savedTelegramMusic(owner: Long): SavedTelegramMusicSession? {
    val selected = currentTrack?.telegramMusic ?: return null
    if (selected.origin.owner != owner || !selected.allowed() || queueIndex !in queue.indices) return null
    val from = (queueIndex-MAX_TELEGRAM_MUSIC_ITEMS/2).coerceAtLeast(0)
        .coerceAtMost((queue.size-MAX_TELEGRAM_MUSIC_ITEMS).coerceAtLeast(0))
    val entries = queue.drop(from).take(MAX_TELEGRAM_MUSIC_ITEMS).map { track ->
        val telegram = track.telegramMusic ?: return null
        if (telegram.origin.owner != owner || !telegram.allowed()) return null
        telegram.origin
    }
    return SavedTelegramMusicSession(owner,entries,queueIndex-from,
        status.positionMs.coerceIn(0L,MAX_POSITION_MS),shuffleEnabled,repeatMode).takeIf { it.valid() }
}

internal interface TelegramMusicStorage {
    suspend fun read(owner: Long): String?
    suspend fun write(owner: Long,value: String)
    suspend fun clear(owner: Long)
}

internal expect val supportsTelegramMusicFiles: Boolean
internal expect suspend fun checkedTelegramMusicPath(root: String,path: String,limit: Int): String?
@Composable internal expect fun rememberTelegramMusicStorage(): TelegramMusicStorage?

@OptIn(ExperimentalTime::class)
internal class TelegramMusicSessionStore(
    private val storage: TelegramMusicStorage,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val lock = kotlinx.coroutines.sync.Mutex()
    suspend fun save(session: SavedTelegramMusicSession,stillWanted: () -> Boolean = { true }) = lock.withLock {
        if (!stillWanted()) return@withLock
        if (!session.valid()) return@withLock
        val raw = buildJsonObject {
            put("version",1)
            put("owner",session.owner)
            put("saved_at",now())
            put("index",session.currentIndex)
            put("position",session.positionMs)
            put("shuffle",session.shuffle)
            put("repeat",session.repeat.name)
            put("origins",buildJsonArray {
                for (origin in session.origins) add(buildJsonObject {
                    put("chat",origin.chat); put("message",origin.message)
                })
            })
        }.toString()
        if (stillWanted()) attempt { storage.write(session.owner,raw) }
        Unit
    }

    suspend fun load(owner: Long,stillWanted: () -> Boolean = { true }): SavedTelegramMusicSession? = lock.withLock { loadLocked(owner,stillWanted) }

    private suspend fun loadLocked(owner: Long,stillWanted: () -> Boolean = { true }): SavedTelegramMusicSession? {
        if (owner <= 0L || !stillWanted()) return null
        val raw = attempt { storage.read(owner) } ?: return null
        if (raw.length > 32*1024 || !stillWanted()) return null
        val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return null
        val age = runCatching {
            require(obj.getValue("version").jsonPrimitive.int == 1 && obj.getValue("owner").jsonPrimitive.long == owner)
            val savedAt = obj.getValue("saved_at").jsonPrimitive.long
            val current = now()
            require(savedAt > 0L && current >= savedAt)
            current-savedAt
        }.getOrNull() ?: return null
        if (age > MUSIC_RESUME_AGE_MS) {
            if (stillWanted()) attempt { storage.clear(owner) }
            return null
        }
        val parsed = runCatching {
            val origins = obj.getValue("origins").jsonArray
            require(origins.size in 1..MAX_TELEGRAM_MUSIC_ITEMS)
            SavedTelegramMusicSession(
                owner,origins.map { row ->
                    TelegramMusicOrigin(owner,row.jsonObject.getValue("chat").jsonPrimitive.long,
                        row.jsonObject.getValue("message").jsonPrimitive.long)
                },
                obj.getValue("index").jsonPrimitive.int,
                obj.getValue("position").jsonPrimitive.long.coerceIn(0L,MAX_POSITION_MS),
                obj.getValue("shuffle").jsonPrimitive.boolean,
                PlaybackRepeatMode.valueOf(obj.getValue("repeat").jsonPrimitive.content),
            ).takeIf { it.valid() }
        }.getOrNull()
        return parsed
    }

    suspend fun clear(owner: Long,stillWanted: () -> Boolean = { true }) = lock.withLock { if (owner > 0L && stillWanted()) attempt { storage.clear(owner) }; Unit }
    suspend fun clearDenied(denial: TelegramMusicDenial,stillWanted: () -> Boolean = { true }) = lock.withLock {
        if (stillWanted() && loadLocked(denial.identity.owner,stillWanted)?.origins?.any(denial::matches) == true && stillWanted())
            attempt { storage.clear(denial.identity.owner) }
        Unit
    }
    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try { block() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
}

/** Resolve the same positions and never substitute another track for a missing selected origin. */
internal suspend fun restoreTelegramMusic(
    saved: SavedTelegramMusicSession,
    session: MusicSession,
    gateway: TelegramMusicGateway,
    onDenied: suspend (TelegramMusicDenial) -> Unit = {},
    stillWanted: () -> Boolean,
): Boolean {
    val identity = gateway.currentIdentity() ?: return false
    if (!saved.valid() || identity.owner != saved.owner || !gateway.connectedNow() || !stillWanted()) return false
    val limit = Semaphore(6)
    val resolved = withTimeoutOrNull(30_000) {
        coroutineScope {
            saved.origins.map { origin ->
                async { limit.withPermit {
                    if (gateway.currentIdentity() != identity || !gateway.connectedNow() || !stillWanted()) null
                    else try {
                        when (val result = gateway.inspect(origin,identity)) {
                            is TelegramMusicLookup.Found -> result.track.takeIf { it.origin == origin && it.allowed() }
                            TelegramMusicLookup.Denied -> {
                                if (gateway.currentIdentity() == identity) onDenied(TelegramMusicDenial(identity,origin.chat,origin.message))
                                null
                            }
                            TelegramMusicLookup.Unavailable -> null
                        }
                    }
                         catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                } }
            }.awaitAll()
        }
    } ?: return false
    val selected = resolved.getOrNull(saved.currentIndex) ?: return false
    val queue = resolved.filterNotNull().filter { it.allowed() }
    val index = queue.indexOfFirst { it.origin == selected.origin }
    if (index < 0 || !stillWanted() || !gateway.connectedNow() || gateway.currentIdentity() != identity) return false
    return session.restoreTelegramQueuePaused(queue.map { it.queueTrack() },index,
        saved.positionMs,saved.shuffle,saved.repeat)
}

internal data class TelegramMusicPersistenceStamp(val generation: Long,val queueRevision: Long,
    val index: Int,val key: String?,val origin: TelegramMusicOrigin?)

private data class ResumeWrite(
    val queue: List<QueueTrack>,val index: Int,val shuffle: Boolean,val repeat: PlaybackRepeatMode,
    val playing: Boolean,val positionBucket: Long,
)

/**
 * Actual workspace owner: an explicit user click resolves one audio message, while startup
 * revalidates saved message identities without preparing/downloading or playing anything.
 */
internal enum class TelegramMusicLibraryPlayResult { Started, Denied, Unavailable }
internal class TelegramMusicActions(
    val playChat: (UiMediaRef) -> Unit,
    val playLibrary: (TelegramMusicLibrarySearch, TelegramMusicLibraryRow, () -> Boolean, (TelegramMusicLibraryPlayResult) -> Unit) -> Unit,
)

@Composable
internal fun rememberTelegramMusicAction(
    session: MusicSession,
    gateway: TelegramMusicGateway?,
    storageOverride: TelegramMusicStorage? = null,
): ((UiMediaRef) -> Unit)? = rememberTelegramMusicActions(session,gateway,storageOverride)?.playChat

@Composable
internal fun rememberTelegramMusicActions(
    session: MusicSession,
    gateway: TelegramMusicGateway?,
    storageOverride: TelegramMusicStorage? = null,
): TelegramMusicActions? {
    if (gateway == null || !gateway.supported || !session.available) return null
    val storage = storageOverride ?: rememberTelegramMusicStorage()
    val store = remember(storage) { storage?.let { TelegramMusicSessionStore(it) } }
    val identity by gateway.identity.collectAsState(initial = null)
    val connected by gateway.connected.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    val attempted = remember(gateway) { mutableSetOf<Long>() }
    val intent = remember(gateway,session) { MutableStateFlow(0L) }
    var selecting by remember(gateway,session) { mutableStateOf<Job?>(null) }

    LaunchedEffect(gateway,session) {
        gateway.authorityChanges.collect { session.enforceTelegramMusicAuthority() }
    }
    LaunchedEffect(identity,connected,store,session) {
        val captured = identity ?: return@LaunchedEffect
        val account = captured.owner
        if (!connected || store == null || account in attempted || gateway.currentIdentity() != captured) return@LaunchedEffect
        val selectedIntent = intent.value
        val generation = session.playbackGeneration
        fun wanted() = gateway.currentIdentity() == captured && gateway.connectedNow() && intent.value == selectedIntent &&
            session.playbackGeneration == generation && session.title.isBlank()
        if (wanted()) store.load(account,::wanted)?.let { restoreTelegramMusic(it,session,gateway,onDenied = { denial -> store.clearDenied(denial) { gateway.currentIdentity() == captured } },stillWanted = ::wanted) }
        if (gateway.currentIdentity() == captured && gateway.connectedNow()) attempted.add(account)
    }
    LaunchedEffect(identity,store,session) {
        val captured = identity ?: return@LaunchedEffect
        val account = captured.owner
        if (store == null) return@LaunchedEffect
        snapshotFlow {
            if (session.title.isBlank() || !session.telegramResumeWritable) null // A dormant reopen must not renew the record.
            else ResumeWrite(session.queue,session.queueIndex,session.shuffleEnabled,session.repeatMode,
                session.status.playing,if (session.status.playing) session.status.positionMs/12_000L else session.status.positionMs)
        }.collect { change ->
            if (change == null || gateway.currentIdentity() != captured) return@collect
            val stamp = session.telegramPersistenceStamp()
            val saved = session.savedTelegramMusic(account)
            if (saved != null) store.save(saved) {
                gateway.currentIdentity() == captured && session.telegramPersistenceStamp() == stamp &&
                    session.currentTrack?.telegramMusic?.allowed() == true
            }
            else if (session.title.isNotBlank()) {
                val selected = session.currentTrack?.telegramMusic
                // Do not delete another account's record or clear on transient authority loss.
                if (selected == null || (selected.origin.owner == account && selected.allowed())) store.clear(account) {
                    val active = session.currentTrack?.telegramMusic
                    gateway.currentIdentity() == captured && session.telegramPersistenceStamp() == stamp && session.title.isNotBlank() &&
                        session.savedTelegramMusic(account) == null && (active == null || (active.origin.owner == account && active.allowed()))
                }
            }
        }
    }
    LaunchedEffect(gateway,store) {
        if (store != null) gateway.denials.collect { denied ->
            for (item in denied) if (gateway.currentIdentity() == item.identity) store.clearDenied(item) { gateway.currentIdentity() == item.identity }
        }
    }
    DisposableEffect(gateway,session) {
        onDispose { selecting?.cancel() }
    }

    val captured = identity ?: return null
    fun select(origin: TelegramMusicOrigin, fileId: Int, valid: () -> Boolean, onFreshDenial: () -> Unit = {}, completed: (TelegramMusicLibraryPlayResult) -> Unit) {
        if (!valid()) { completed(TelegramMusicLibraryPlayResult.Unavailable); return }
        val ticket = intent.updateAndGet { it+1 }
        val generation = session.playbackGeneration
        selecting?.cancel()
        selecting = scope.launch {
            val result = withTimeoutOrNull(12_000) {
                try { gateway.inspect(origin,captured) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            if (result == TelegramMusicLookup.Denied && gateway.currentIdentity() == captured) {
                onFreshDenial()
                store?.clearDenied(TelegramMusicDenial(captured,origin.chat,origin.message)) { gateway.currentIdentity() == captured }
            }
            if (!valid() || ticket != intent.value || session.playbackGeneration != generation) {
                completed(TelegramMusicLibraryPlayResult.Unavailable)
                return@launch
            }
            val playable = (result as? TelegramMusicLookup.Found)?.track
            if (playable != null && playable.origin == origin && playable.fileId == fileId && playable.allowed()) {
                session.playQueue(listOf(playable.queueTrack()))
                completed(TelegramMusicLibraryPlayResult.Started)
            } else completed(if (result == TelegramMusicLookup.Denied) TelegramMusicLibraryPlayResult.Denied else TelegramMusicLibraryPlayResult.Unavailable)
        }
    }
    return TelegramMusicActions(
        playChat = { ref ->
            val message = ref.message
            if (gateway.validClick(captured,ref) && ref.kind == UiMediaKind.Audio && ref.allowed && message != null && message > 0L)
                select(TelegramMusicOrigin(captured.owner,ref.chat,message),ref.file,{ gateway.validClick(captured,ref) },completed = {})
        },
        playLibrary = { source,row,wanted,completed ->
            select(row.origin,row.metadata.fileId,{
                source.identity == captured && row.origin.owner == captured.owner && gateway.currentIdentity() == captured &&
                    gateway.connectedNow() && source.validRow(row) && wanted()
            },onFreshDenial = source::close, completed = completed)
        },
    )
}
