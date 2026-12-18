package com.beykus.beygram.kmp

import io.xbot.tdlib.api.ConnectionState
import io.xbot.tdlib.api.ConnectionStateConnecting
import io.xbot.tdlib.api.ConnectionStateConnectingToProxy
import io.xbot.tdlib.api.ConnectionStateReady
import io.xbot.tdlib.api.ConnectionStateUpdating
import io.xbot.tdlib.api.ConnectionStateWaitingForNetwork
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

/**
 * KMP port of BeyGram Android's `CoalescedPublisher`: runs [publish] at most once per burst window.
 * The first [request] schedules a run after [delayMs]; subsequent requests before that run join it.
 * [flushNow] runs [publish] immediately (serialized with any scheduled run) for imperative operations
 * such as explicit pagination or folder selection.
 */
internal class CoalescedPublisher(
    private val scope: CoroutineScope,
    private val delayMs: Long,
    private val publish: suspend () -> Unit,
) {
    private val stateLock = Mutex()
    private val publishLock = Mutex()
    private var queued = false

    suspend fun request() {
        val shouldSchedule = stateLock.withLock {
            if (queued) false else {
                queued = true
                true
            }
        }
        if (!shouldSchedule) return
        scope.launch {
            if (delayMs > 0L) delay(delayMs)
            publishLock.withLock {
                stateLock.withLock { queued = false }
                publish()
            }
        }
    }

    /** Executes [publish] immediately, clearing any pending coalesced trigger. */
    suspend fun flushNow() {
        publishLock.withLock {
            stateLock.withLock { queued = false }
            publish()
        }
    }
}

/**
 * Priority-ordered coroutine semaphore.
 * When a permit is released, the waiter with the highest [priority] (ties broken by FIFO arrival order)
 * receives the permit next. Supports dynamic priority promotion for an active waiter and clean cancellation.
 */
internal class PriorityLaneSemaphore(private val maxPermits: Int) {
    init {
        require(maxPermits > 0) { "maxPermits must be positive" }
    }

    private class Waiter(
        var priority: Int,
        val sequence: Long,
        val continuation: CancellableContinuation<Unit>,
        var granted: Boolean = false,
    )

    private val lock = Mutex()
    private var available = maxPermits
    private var nextSequence = 0L
    private val waiters = mutableListOf<Waiter>()

    suspend fun <T> withPermit(priority: Int, block: suspend () -> T): T {
        acquire(priority)
        return try {
            block()
        } finally {
            withContext(NonCancellable) { release() }
        }
    }

    suspend fun acquire(priority: Int) {
        val acquiredImmediately = lock.withLock {
            if (available > 0) {
                available--
                true
            } else {
                false
            }
        }
        if (acquiredImmediately) return
        acquireSlow(priority)
    }

    private suspend fun acquireSlow(priority: Int) {
        while (true) {
            var waiter: Waiter? = null
            var acquired = false
            try {
                suspendCancellableCoroutine<Unit> { cont ->
                    if (!lock.tryLock()) {
                        cont.resume(Unit)
                        return@suspendCancellableCoroutine
                    }
                    try {
                        if (available > 0) {
                            available--
                            acquired = true
                            cont.resume(Unit)
                        } else {
                            val w = Waiter(priority, nextSequence++, cont)
                            waiter = w
                            waiters.add(w)
                            cont.invokeOnCancellation {
                                if (lock.tryLock()) {
                                    try {
                                        waiters.remove(w)
                                    } finally {
                                        lock.unlock()
                                    }
                                }
                            }
                        }
                    } finally {
                        lock.unlock()
                    }
                }
            } catch (e: CancellationException) {
                if (waiter?.granted == true) {
                    withContext(NonCancellable) { release() }
                }
                throw e
            }
            if (acquired || waiter != null) return
            val gotPermit = lock.withLock {
                if (available > 0) {
                    available--
                    true
                } else {
                    false
                }
            }
            if (gotPermit) return
        }
    }

    @OptIn(InternalCoroutinesApi::class)
    suspend fun release() {
        while (true) {
            val next: Waiter? = lock.withLock {
                waiters.removeAll { !it.continuation.isActive }
                if (waiters.isEmpty()) {
                    if (available < maxPermits) available++
                    null
                } else {
                    var bestIndex = 0
                    var best = waiters[0]
                    for (i in 1 until waiters.size) {
                        val candidate = waiters[i]
                        if (candidate.priority > best.priority ||
                            (candidate.priority == best.priority && candidate.sequence < best.sequence)
                        ) {
                            best = candidate
                            bestIndex = i
                        }
                    }
                    waiters.removeAt(bestIndex)
                }
            }
            if (next == null) return
            val token = next.continuation.tryResume(Unit)
            if (token != null) {
                next.granted = true
                next.continuation.completeResume(token)
                return
            }
            // Waiter was cancelled before resume: loop to hand permit to next waiter or return to pool.
        }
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
    fun isNotFound(error: Throwable): Boolean = (error as? TdException)?.code == 404

    fun isFloodWait(error: Throwable): Boolean {
        val td = error as? TdException ?: return false
        return td.code == 429 || td.message?.contains("FLOOD_WAIT", ignoreCase = true) == true
    }

    /**
     * Transient errors worth retrying with backoff (network hiccups, timeouts, 429, 5xx).
     * Permanent errors (400/401/403/404) and cancellations are never retried.
     */
    fun isTransientDownloadError(error: Throwable): Boolean {
        if (error is CancellationException && error !is TimeoutCancellationException) return false
        if (error is TimeoutCancellationException) return true
        val td = error as? TdException ?: return false
        return td.code == 408 || td.code == 429 || td.code in 500..599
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
