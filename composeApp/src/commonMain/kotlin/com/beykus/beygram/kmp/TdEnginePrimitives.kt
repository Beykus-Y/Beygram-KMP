package com.beykus.beygram.kmp

import io.xbot.tdlib.api.ConnectionState
import io.xbot.tdlib.api.ConnectionStateConnecting
import io.xbot.tdlib.api.ConnectionStateConnectingToProxy
import io.xbot.tdlib.api.ConnectionStateReady
import io.xbot.tdlib.api.ConnectionStateUpdating
import io.xbot.tdlib.api.ConnectionStateWaitingForNetwork
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile

/**
 * KMP port of BeyGram Android's `CoalescedPublisher`: runs [publish] at most once per burst window.
 * The first [request] schedules a run after [delayMs]; subsequent requests before that run join it.
 * [flushNow] runs [publish] immediately (serialized with any scheduled run) for imperative operations
 * such as explicit pagination or folder selection. A scheduled run that was superseded by [flushNow]
 * does not publish a second time.
 */
internal class CoalescedPublisher(
    private val scope: CoroutineScope,
    private val delayMs: Long,
    private val publish: suspend () -> Unit,
) {
    private val stateLock = Mutex()
    private val publishLock = Mutex()
    private var queued = false
    private var generation = 0L

    suspend fun request() {
        val ticket = stateLock.withLock {
            if (queued) return
            queued = true
            ++generation
        }
        scope.launch {
            if (delayMs > 0L) delay(delayMs)
            publishLock.withLock {
                val stillPending = stateLock.withLock {
                    if (!queued || generation != ticket) {
                        false
                    } else {
                        queued = false
                        true
                    }
                }
                if (stillPending) publish()
            }
        }
    }

    /** Executes [publish] immediately, clearing any pending coalesced trigger. */
    suspend fun flushNow() {
        publishLock.withLock {
            stateLock.withLock {
                queued = false
                generation++
            }
            publish()
        }
    }
}

/**
 * Priority-ordered coroutine semaphore.
 *
 * When a permit is released, the waiter with the highest effective priority (ties broken by FIFO arrival order)
 * receives the permit next. Every time a waiter is passed over by another waiter, its effective priority grows by
 * [agingStep], so low-priority lanes cannot starve under continuous high-priority pressure.
 * Acquisition never busy-spins: all bookkeeping happens under [lock] with [Mutex.withLock] outside suspension.
 */
internal class PriorityLaneSemaphore(
    private val maxPermits: Int,
    private val agingStep: Int = DEFAULT_AGING_STEP,
) {
    init {
        require(maxPermits > 0) { "maxPermits must be positive" }
        require(agingStep >= 0) { "agingStep must not be negative" }
    }

    /** Handle that lets a caller promote the priority of a waiter queued for a permit. */
    class Token internal constructor() {
        @Volatile internal var pendingPriority: Int = Int.MIN_VALUE
        @Volatile internal var waiter: Waiter? = null
    }

    internal class Waiter(
        val priority: Int,
        val sequence: Long,
    ) {
        val ready = CompletableDeferred<Unit>()
        @Volatile var promotedPriority: Int = Int.MIN_VALUE
        var token: Token? = null
        var passedOver: Int = 0
        var granted: Boolean = false
        val basePriority: Int get() = maxOf(priority, promotedPriority)
    }

    private val lock = Mutex()
    private var available = maxPermits
    private var nextSequence = 0L
    private val waiters = mutableListOf<Waiter>()

    private fun effectivePriority(waiter: Waiter): Int {
        val bonus = (waiter.passedOver.toLong() * agingStep).coerceAtMost(MAX_AGING_BONUS)
        return waiter.basePriority + bonus.toInt()
    }

    /** Raises the priority of a queued caller holding [token]; safe to call while it is waiting. */
    fun promote(token: Token, priority: Int) {
        if (priority > token.pendingPriority) token.pendingPriority = priority
        token.waiter?.let { waiter ->
            if (priority > waiter.promotedPriority) waiter.promotedPriority = priority
        }
    }

    suspend fun <T> withPermit(priority: Int, token: Token? = null, block: suspend () -> T): T {
        acquire(priority, token)
        return try {
            block()
        } finally {
            withContext(NonCancellable) { release() }
        }
    }

    suspend fun acquire(priority: Int, token: Token? = null) {
        val waiter = lock.withLock {
            if (available > 0) {
                available--
                return
            }
            Waiter(priority, nextSequence++).also { created ->
                if (token != null) {
                    if (token.pendingPriority > created.promotedPriority) {
                        created.promotedPriority = token.pendingPriority
                    }
                    created.token = token
                    token.waiter = created
                }
                waiters.add(created)
            }
        }
        try {
            waiter.ready.await()
        } catch (cancelled: CancellationException) {
            val wasGranted = lock.withLock {
                waiters.remove(waiter)
                if (waiter.token?.waiter === waiter) waiter.token?.waiter = null
                waiter.granted
            }
            if (wasGranted) withContext(NonCancellable) { release() }
            throw cancelled
        }
    }

    suspend fun release() {
        val next: Waiter = lock.withLock {
            if (waiters.isEmpty()) {
                if (available < maxPermits) available++
                return
            }
            var bestIndex = 0
            for (index in 1 until waiters.size) {
                val candidate = waiters[index]
                val best = waiters[bestIndex]
                val candidatePriority = effectivePriority(candidate)
                val bestPriority = effectivePriority(best)
                if (candidatePriority > bestPriority ||
                    (candidatePriority == bestPriority && candidate.sequence < best.sequence)
                ) {
                    bestIndex = index
                }
            }
            for (index in waiters.indices) {
                if (index != bestIndex) waiters[index].passedOver++
            }
            waiters.removeAt(bestIndex).also { chosen ->
                chosen.granted = true
                if (chosen.token?.waiter === chosen) chosen.token?.waiter = null
            }
        }
        next.ready.complete(Unit)
    }

    private companion object {
        const val DEFAULT_AGING_STEP = 4
        const val MAX_AGING_BONUS = 1_000_000L
    }
}

/**
 * TDLib download priority mapping (1..32, where higher number = higher priority in TDLib)
 * and lane routing so small latency-sensitive UI assets never stall behind large media.
 */
internal object TdDownloadPriority {
    const val AVATAR = 32
    const val THUMBNAIL = 32
    const val STICKER = 28
    const val VOICE = 28
    const val PHOTO = 24
    const val VIDEO_NOTE = 20
    const val AUDIO = 12
    const val DOCUMENT = 12
    const val PREFETCH = 4

    fun forKind(kind: ChatMediaKind, prefetch: Boolean = false): Int {
        if (prefetch) return PREFETCH
        return when (kind) {
            ChatMediaKind.Avatar -> AVATAR
            ChatMediaKind.Thumbnail -> THUMBNAIL
            ChatMediaKind.Voice -> VOICE
            ChatMediaKind.Photo -> PHOTO
            ChatMediaKind.Audio -> AUDIO
            ChatMediaKind.Document -> DOCUMENT
        }
    }

    /** Small, latency-sensitive media that gets its own fast lane independent of large files. */
    fun isFastLane(kind: ChatMediaKind): Boolean = when (kind) {
        ChatMediaKind.Avatar, ChatMediaKind.Thumbnail, ChatMediaKind.Voice -> true
        ChatMediaKind.Photo, ChatMediaKind.Audio, ChatMediaKind.Document -> false
    }
}

internal object TdErrorClassification {
    private val FLOOD_WAIT_RETRY = Regex("FLOOD_WAIT_(\\d+)", RegexOption.IGNORE_CASE)

    fun isNotFound(error: Throwable): Boolean = (error as? TdException)?.code == 404

    fun isFloodWait(error: Throwable): Boolean {
        val td = error as? TdException ?: return false
        return td.code == 429 || isFloodWaitMessage(td.message)
    }

    /** Server-specified retry delay from a `FLOOD_WAIT_<seconds>` error message, when present. */
    fun floodRetryAfterSeconds(error: Throwable): Long? {
        val td = error as? TdException ?: return null
        val match = FLOOD_WAIT_RETRY.find(td.message.orEmpty()) ?: return null
        return match.groupValues[1].toLongOrNull()?.takeIf { it > 0L }
    }

    private fun isFloodWaitMessage(message: String?): Boolean =
        message != null && (message.contains("FLOOD_WAIT", ignoreCase = true) ||
            message.contains("Too Many Requests", ignoreCase = true))

    /**
     * Transient errors worth retrying with backoff (network hiccups, timeouts, 429/FLOOD_WAIT, 5xx).
     * Permanent errors (400/401/403/404) and cancellations are never retried.
     */
    fun isTransientDownloadError(error: Throwable): Boolean {
        if (error is CancellationException && error !is TimeoutCancellationException) return false
        if (error is TimeoutCancellationException) return true
        val td = error as? TdException ?: return false
        return td.code == 408 || td.code == 429 || td.code in 500..599 || isFloodWaitMessage(td.message)
    }
}

/**
 * Bounded media grant and per-chat blacklist bookkeeping.
 *
 * Grants are trimmed to [DEFAULT_GRANT_LIMIT] but refs with live observers (or otherwise protected by [isLive])
 * are never evicted. Deletion/edit blacklists are bounded per chat instead of globally, so a busy chat cannot
 * flush another chat's revoked message ids out of memory.
 */
internal object ChatMediaLedger {
    const val DEFAULT_GRANT_LIMIT = 1500
    const val DEFAULT_PER_CHAT_BLACKLIST = 4096

    fun boundGrants(
        previous: Set<ChatMediaRef>,
        added: ChatMediaRef?,
        limit: Int = DEFAULT_GRANT_LIMIT,
        isLive: (ChatMediaRef) -> Boolean,
    ): Set<ChatMediaRef> {
        val next = if (added != null) previous + added else previous
        if (next.size <= limit) return next
        val protected = LinkedHashSet<ChatMediaRef>()
        for (ref in next) if (isLive(ref)) protected += ref
        val keep = (limit - protected.size).coerceAtLeast(0)
        if (keep == 0) return protected
        val rest = next.filterTo(ArrayList()) { it !in protected }
        val result = LinkedHashSet<ChatMediaRef>(protected.size + keep)
        result += protected
        result += rest.takeLast(keep)
        return result
    }

    fun <V> putPerChat(
        previous: Map<Long, Map<Long, V>>,
        chat: Long,
        entries: Map<Long, V>,
        limit: Int = DEFAULT_PER_CHAT_BLACKLIST,
    ): Map<Long, Map<Long, V>> {
        if (entries.isEmpty()) return previous
        val merged = LinkedHashMap<Long, V>(previous[chat].orEmpty())
        for ((message, value) in entries) {
            merged.remove(message)
            merged[message] = value
        }
        while (merged.size > limit) {
            val oldest = merged.keys.first()
            merged.remove(oldest)
        }
        return previous + (chat to merged)
    }
}

/** High-level TDLib connection state mapped from `UpdateConnectionState`. */
enum class TdConnectionStatus {
    WaitingForNetwork,
    ConnectingToProxy,
    Connecting,
    Updating,
    Ready,
    Unknown,
}

internal fun ConnectionState.toConnectionStatus(): TdConnectionStatus = when (this) {
    is ConnectionStateWaitingForNetwork -> TdConnectionStatus.WaitingForNetwork
    is ConnectionStateConnectingToProxy -> TdConnectionStatus.ConnectingToProxy
    is ConnectionStateConnecting -> TdConnectionStatus.Connecting
    is ConnectionStateUpdating -> TdConnectionStatus.Updating
    is ConnectionStateReady -> TdConnectionStatus.Ready
    else -> TdConnectionStatus.Unknown
}
