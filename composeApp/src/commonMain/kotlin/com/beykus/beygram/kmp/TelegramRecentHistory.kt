package com.beykus.beygram.kmp

import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

internal const val TELEGRAM_RECENT_LIMIT = 200
private const val LISTEN_THRESHOLD_MS = 30_000L
private const val MAX_TICK_GAP_MS = 2_000L

internal fun telegramRecentThreshold(durationMs: Long): Long =
    if (durationMs > 0L) minOf(LISTEN_THRESHOLD_MS, (durationMs / 2L).coerceAtLeast(1L)) else LISTEN_THRESHOLD_MS

/** A real prepared native deck's observation; never a requested queue position. */
internal data class TelegramRecentSample(
    val track: TelegramMusicTrack,
    val generation: Long,
    val seekRevision: Long,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val seeking: Boolean,
)

/** Count observed sound, not a loaded item or a forward seek. Pause/resume within
 * one occurrence retains the count. New generation/repeat opens a fresh count. */
internal class TelegramRecentListenTracker {
    private var last: TelegramRecentSample? = null
    private var lastTick = 0L
    private var listened = 0L
    private var counted = false
    private var seeded = false

    fun observe(sample: TelegramRecentSample?, nowMs: Long): TelegramMusicTrack? {
        val previous = last
        val elapsed = (nowMs - lastTick).coerceIn(0L, MAX_TICK_GAP_MS)
        lastTick = nowMs
        last = sample
        if (!seeded) {
            seeded = true
            // Match original observer startup: an already-audible occurrence was
            // not started under this recorder. Do not retroactively count it.
            counted = sample?.playing == true
            return null
        }
        if (sample == null || !sample.track.allowed() || !sample.track.origin.valid) {
            last = null
            listened = 0L
            counted = false
            return null
        }
        if (previous == null || previous.generation != sample.generation || previous.track !== sample.track) {
            listened = 0L
            counted = false
            return null
        }
        if (!counted && previous.playing && !previous.seeking && !sample.seeking &&
            previous.seekRevision == sample.seekRevision && previous.positionMs >= 0L && sample.positionMs >= previous.positionMs) {
            // A monotonic native clock must really have advanced. At most the smaller
            // of observed elapsed time and forward playback time counts.
            listened += minOf(elapsed, sample.positionMs - previous.positionMs)
        }
        if (counted || listened < telegramRecentThreshold(sample.durationMs)) return null
        counted = true
        return sample.track.takeIf { it.allowed() }
    }
}

internal data class TelegramRecentEntry(val origin: TelegramMusicOrigin, val playedAt: Long)
internal sealed interface TelegramRecentRead {
    data class Ready(val entries: List<TelegramRecentEntry>) : TelegramRecentRead
    data object Unavailable : TelegramRecentRead
}

/** Journal and committed record are separate owner-scoped durable atomic values.
 * The journal contains only the previous committed origin list, never a new candidate.
 * A storage implementation must throw on unreadable/non-atomic operations. */
internal interface TelegramRecentStorage : TelegramMusicStorage {
    suspend fun readJournal(owner: Long): String?
    suspend fun writeJournal(owner: Long,value: String)
    suspend fun clearJournal(owner: Long)
}

// One process-wide disk fence, deliberately not keyed by storage object identity:
// a remounted Android preference store or Desktop directory may be a new instance
// referring to the same canonical record. No native identity lock is held for I/O.
private val telegramRecentDiskLock = Mutex()
private val telegramRecentDiskRevision = MutableStateFlow(0L)

/**
 * Account-scoped private storage, separate from the resume queue. Only stable
 * origins and listen times go to disk; no title, artist, file ID, path or grant.
 * A malformed record or unrecoverable pending transaction is unavailable, not empty.
 */
internal class TelegramRecentStore(private val storage: TelegramRecentStorage) {
    val revision = telegramRecentDiskRevision.asStateFlow()

    suspend fun load(owner: Long, stillWanted: () -> Boolean): TelegramRecentRead = telegramRecentDiskLock.withLock {
        readLocked(owner, stillWanted)
    }

    private fun decode(owner: Long, raw: String): List<TelegramRecentEntry> {
        require(raw.length <= 32 * 1024)
        val obj = Json.parseToJsonElement(raw).jsonObject
        require(obj.getValue("version").jsonPrimitive.int == 1 && obj.getValue("owner").jsonPrimitive.long == owner)
        val items = obj.getValue("recent").jsonArray
        require(items.size <= TELEGRAM_RECENT_LIMIT)
        val entries = items.map {
            val item = it.jsonObject
            val origin = TelegramMusicOrigin(owner,item.getValue("chat").jsonPrimitive.long,
                item.getValue("message").jsonPrimitive.long)
            val at = item.getValue("played_at").jsonPrimitive.long
            require(origin.valid && at > 0L)
            TelegramRecentEntry(origin,at)
        }
        require(entries.map { it.origin }.distinct().size == entries.size)
        return entries
    }

    private fun encode(owner: Long, entries: List<TelegramRecentEntry>): String = buildJsonObject {
        put("version",1); put("owner",owner)
        put("recent",buildJsonArray {
            for (entry in entries) add(buildJsonObject {
                put("chat",entry.origin.chat); put("message",entry.origin.message); put("played_at",entry.playedAt)
            })
        })
    }.toString()

    /** Recovery is idempotent. Never remove the journal until the previous
     * committed record has been atomically restored. On any failure leave the
     * marker authoritative, so a later process cannot mistake candidate data
     * for a committed listen. */
    private suspend fun recoverLocked(owner: Long, previous: String): Boolean {
        return try {
            decode(owner,previous)
            storage.write(owner,previous)
            storage.clearJournal(owner)
            true
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    private suspend fun readLocked(owner: Long, stillWanted: () -> Boolean): TelegramRecentRead {
        if (owner <= 0L || !stillWanted()) return TelegramRecentRead.Unavailable
        return try {
            val journal = storage.readJournal(owner)
            if (!stillWanted()) return TelegramRecentRead.Unavailable
            if (journal != null) {
                val previous = decode(owner,journal)
                // Cancellation between the data restore and journal removal only
                // leaves a recoverable marker. It never authorizes candidate data.
                if (!recoverLocked(owner,journal) || !stillWanted()) TelegramRecentRead.Unavailable
                else TelegramRecentRead.Ready(previous)
            } else {
                val raw = storage.read(owner)
                if (!stillWanted()) TelegramRecentRead.Unavailable
                else TelegramRecentRead.Ready(raw?.let { decode(owner,it) }.orEmpty())
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { TelegramRecentRead.Unavailable }
    }

    suspend fun record(origin: TelegramMusicOrigin, playedAt: Long, stillWanted: () -> Boolean): Boolean = telegramRecentDiskLock.withLock {
        if (!origin.valid || playedAt <= 0L || !stillWanted()) return@withLock false
        val owner = origin.owner
        val old = (readLocked(owner,stillWanted) as? TelegramRecentRead.Ready)?.entries ?: return@withLock false
        val next = (listOf(TelegramRecentEntry(origin,playedAt)) + old.filterNot { it.origin == origin })
            .take(TELEGRAM_RECENT_LIMIT)
        val previous = encode(owner,old)
        // The disk transaction is bounded and non-cancellable, but every authority
        // check is live. A prior-state journal precedes the candidate write. The
        // commit linearization is the live guard *after* candidate durability,
        // before clearing the marker. Retirement before that check aborts; if
        // rollback fails the marker remains and all reads recover or fail closed.
        withContext(NonCancellable) {
            if (!stillWanted()) return@withContext false
            try {
                storage.writeJournal(owner,previous)
                if (!stillWanted()) {
                    recoverLocked(owner,previous)
                    return@withContext false
                }
                try {
                    storage.write(owner,encode(owner,next))
                } catch (_: Exception) {
                    recoverLocked(owner,previous)
                    return@withContext false
                }
                if (!stillWanted()) {
                    recoverLocked(owner,previous)
                    return@withContext false
                }
                // A failed/uncertain finalization leaves the marker for reopen
                // recovery. If deletion actually completed, the prior guard was
                // valid at the commit point; it was not an aborted listen.
                storage.clearJournal(owner)
                true
            } catch (_: Exception) {
                false
            } finally {
                // Even an unresolved rollback must reload as unavailable, rather
                // than leave a currently visible snapshot pretending disk is OK.
                telegramRecentDiskRevision.update { it + 1L }
            }
        }
    }

    suspend fun removeDenied(denial: TelegramMusicDenial, stillWanted: () -> Boolean): Boolean =
        removeDeniedScopes(denial.identity,setOf(denial),stillWanted)

    suspend fun removeDeniedScopes(identity: TelegramMusicIdentity, denials: Set<TelegramMusicDenial>, stillWanted: () -> Boolean): Boolean = telegramRecentDiskLock.withLock {
        val scoped = denials.filter { it.identity == identity }
        if (scoped.isEmpty()) return@withLock true
        val owner = identity.owner
        val old = (readLocked(owner,stillWanted) as? TelegramRecentRead.Ready)?.entries ?: return@withLock false
        val kept = old.filterNot { entry -> scoped.any { it.matches(entry.origin) } }
        if (kept == old) return@withLock true
        if (!stillWanted()) return@withLock false
        // A denial only removes previously stored refs. No candidate addition,
        // so no rollback to a denied record is needed on authority retirement.
        try {
            storage.write(owner,encode(owner,kept))
            telegramRecentDiskRevision.update { it + 1L }
            true
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }
}

@Composable
internal expect fun rememberTelegramRecentStorage(): TelegramRecentStorage?

/** Hook at workspace lifetime. Only this store is exposed; the UI must resolve
 * every origin through the verified metadata-only gateway before displaying it. */
internal val LocalTelegramRecentStore = staticCompositionLocalOf<TelegramRecentStore?> { null }

@OptIn(ExperimentalTime::class)
@Composable
internal fun rememberTelegramRecentHistory(
    session: MusicSession,
    gateway: TelegramMusicGateway?,
    storageOverride: TelegramRecentStorage? = null,
    elapsedClockOverride: (() -> Long)? = null,
    onSampleObserved: ((TelegramRecentSample?) -> Unit)? = null,
): TelegramRecentStore? {
    if (gateway == null || !gateway.supported || !gateway.recentSupported || !session.available) return null
    val storage = storageOverride ?: rememberTelegramRecentStorage()
    val store = remember(storage) { storage?.let(::TelegramRecentStore) } ?: return null
    LaunchedEffect(session,gateway,store,elapsedClockOverride,onSampleObserved) {
        coroutineScope {
            val pending = Channel<Pair<TelegramMusicTrack,Long>>(capacity = 32, onBufferOverflow = BufferOverflow.DROP_OLDEST)
            launch {
                for ((track,playedAt) in pending) {
                    val identity = gateway.currentIdentity() ?: continue
                    if (track.origin.owner != identity.owner || !track.allowed()) continue
                    store.record(track.origin,playedAt) {
                        gateway.currentIdentity() == identity && track.allowed()
                    }
                }
            }
            launch {
                val receipts = gateway.denialReceipts
                if (receipts != null) gateway.identity.collectLatest { identity ->
                    identity ?: return@collectLatest
                    var cursor: Long? = null
                    receipts.collect { history ->
                        if (gateway.currentIdentity() != identity) return@collect
                        // Same ordered receipts as visible metadata. Process repeats even
                        // when the old persistence denial Set would not emit. On an
                        // overflow, available scopes still get removed; omitted refs
                        // cannot be displayed without the shared fresh validator.
                        val floor = history.sequence - history.events.size
                        val from = (cursor ?: floor).coerceAtLeast(floor)
                        val scopes = history.since(from,identity).orEmpty()
                        if (store.removeDeniedScopes(identity,scopes) { gateway.currentIdentity() == identity })
                            cursor = history.sequence
                    }
                } else gateway.denials.collect { denials ->
                    val identity = gateway.currentIdentity() ?: return@collect
                    store.removeDeniedScopes(identity,denials) { gateway.currentIdentity() == identity }
                }
            }
            val tracker = TelegramRecentListenTracker()
            val start = TimeSource.Monotonic.markNow()
            snapshotFlow { session.telegramRecentSample() }.collect { sample ->
                val qualified = tracker.observe(sample,elapsedClockOverride?.invoke() ?: start.elapsedNow().inWholeMilliseconds)
                onSampleObserved?.invoke(sample)
                qualified ?: return@collect
                if (qualified.allowed() && gateway.currentOwner() == qualified.origin.owner)
                    pending.trySend(qualified to Clock.System.now().toEpochMilliseconds())
            }
        }
    }
    return store
}
