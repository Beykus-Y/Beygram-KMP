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

/**
 * Account-scoped private storage, separate from the resume queue. Only stable
 * origins and listen times go to disk; no title, artist, file ID, path or grant.
 * A malformed record is not silently treated as a fresh writable empty library.
 */
internal class TelegramRecentStore(private val storage: TelegramMusicStorage) {
    private val lock = Mutex()
    private val changed = MutableStateFlow(0L)
    val revision = changed.asStateFlow()

    suspend fun load(owner: Long, stillWanted: () -> Boolean): TelegramRecentRead = lock.withLock {
        readLocked(owner, stillWanted)
    }

    private suspend fun readLocked(owner: Long, stillWanted: () -> Boolean): TelegramRecentRead {
        if (owner <= 0L || !stillWanted()) return TelegramRecentRead.Unavailable
        return try {
            val raw = storage.read(owner)
            if (!stillWanted()) TelegramRecentRead.Unavailable
            else if (raw == null) TelegramRecentRead.Ready(emptyList())
            else {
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
                if (stillWanted()) TelegramRecentRead.Ready(entries) else TelegramRecentRead.Unavailable
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { TelegramRecentRead.Unavailable }
    }

    private suspend fun writeLocked(owner: Long, entries: List<TelegramRecentEntry>, stillWanted: () -> Boolean): Boolean {
        if (!stillWanted()) return false
        val raw = buildJsonObject {
            put("version",1); put("owner",owner)
            put("recent",buildJsonArray {
                for (entry in entries) add(buildJsonObject {
                    put("chat",entry.origin.chat); put("message",entry.origin.message); put("played_at",entry.playedAt)
                })
            })
        }.toString()
        return try {
            if (!stillWanted()) return false
            storage.write(owner,raw)
            changed.update { it + 1L }
            true
        } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
    }

    suspend fun record(origin: TelegramMusicOrigin, playedAt: Long, stillWanted: () -> Boolean): Boolean = lock.withLock {
        if (!origin.valid || playedAt <= 0L || !stillWanted()) return@withLock false
        val old = (readLocked(origin.owner,stillWanted) as? TelegramRecentRead.Ready)?.entries ?: return@withLock false
        val next = (listOf(TelegramRecentEntry(origin,playedAt)) + old.filterNot { it.origin == origin })
            .take(TELEGRAM_RECENT_LIMIT)
        // A commit can finish on the I/O dispatcher just as an account, probe or
        // grant retires. Preserve the exact prior owner record in that case, even
        // if the observer coroutine itself was cancelled during the atomic write.
        withContext(NonCancellable) {
            if (!writeLocked(origin.owner,next,stillWanted)) false
            else if (stillWanted()) true
            else {
                writeLocked(origin.owner,old) { true }
                false
            }
        }
    }

    suspend fun removeDenied(denial: TelegramMusicDenial, stillWanted: () -> Boolean): Boolean =
        removeDeniedScopes(denial.identity,setOf(denial),stillWanted)

    suspend fun removeDeniedScopes(identity: TelegramMusicIdentity, denials: Set<TelegramMusicDenial>, stillWanted: () -> Boolean): Boolean = lock.withLock {
        val scoped = denials.filter { it.identity == identity }
        if (scoped.isEmpty()) return@withLock true
        val owner = identity.owner
        val old = (readLocked(owner,stillWanted) as? TelegramRecentRead.Ready)?.entries ?: return@withLock false
        val kept = old.filterNot { entry -> scoped.any { it.matches(entry.origin) } }
        if (kept == old) return@withLock true
        writeLocked(owner,kept,stillWanted)
    }
}

@Composable
internal expect fun rememberTelegramRecentStorage(): TelegramMusicStorage?

/** Hook at workspace lifetime. Only this store is exposed; the UI must resolve
 * every origin through the verified metadata-only gateway before displaying it. */
internal val LocalTelegramRecentStore = staticCompositionLocalOf<TelegramRecentStore?> { null }

@OptIn(ExperimentalTime::class)
@Composable
internal fun rememberTelegramRecentHistory(
    session: MusicSession,
    gateway: TelegramMusicGateway?,
    storageOverride: TelegramMusicStorage? = null,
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
