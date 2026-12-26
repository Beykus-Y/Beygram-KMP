package com.beykus.beygram.kmp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.random.Random

internal data class ChatMediaFile(
    val id: Int, val bytes: Long?, val downloaded: Long,
    val active: Boolean, val complete: Boolean, val privatePath: String,
) {
    override fun toString() = "ChatMediaFile(redacted)"
}

private class InactiveDownloadException : Exception()

/**
 * Process-wide per-file lock registry shared by [ChatMediaDownloads] and the sticker/video-note raw downloader.
 * Serializes native ownership per TDLib `fileId` so two schedulers can never request or cancel the same file
 * concurrently (`CancelDownloadFile(onlyIfPending = false)` from one must not abort the other's active transfer).
 */
internal class SharedMediaFileLocks(private val lock: Mutex = Mutex()) {
    private class Slot {
        val mutex = Mutex()
        var users = 0
    }

    private val slots = mutableMapOf<Int, Slot>()

    internal suspend fun activeSlotCount(): Int = lock.withLock { slots.size }

    suspend fun <T> withLock(fileId: Int, block: suspend () -> T): T {
        val slot = lock.withLock {
            val existing = slots.getOrPut(fileId) { Slot() }
            existing.users++
            existing
        }
        try {
            return slot.mutex.withLock { block() }
        } finally {
            // Cancellation while the registry lock is contended must not leak a reference.
            withContext(NonCancellable) {
                lock.withLock {
                    slot.users--
                    if (slot.users == 0 && slots[fileId] === slot) slots.remove(fileId)
                }
            }
        }
    }
}

/**
 * Per-account priority-aware parallel file download scheduler.
 * - Separates small latency-sensitive assets (avatars, thumbnails, voice notes) into a dedicated fast lane
 *   so they never stall behind large photos/audio/documents.
 * - Orders waiting downloads within each lane by [TdDownloadPriority] (higher priority first, FIFO ties) and
 *   promotes an existing queued entry when an interactive observer joins a prefetch.
 * - Deduplicates concurrent requests for the same `fileId` and keeps exclusive native ownership per `fileId`.
 * - Streams progress reactively from TDLib `UpdateFile` events (no polling).
 * - Cancels native downloads when the last observer leaves or access is revoked, without blocking the caller
 *   on a slow `CancelDownloadFile` RPC.
 * - Retries transient failures (timeouts / FLOOD_WAIT / 5xx) with exponential backoff, jitter and server
 *   retry-after; an inactive incomplete file is treated as a transient stop instead of waiting forever.
 */
internal class ChatMediaDownloads(
    private val scope: CoroutineScope,
    private val permitted: (ChatMediaRef) -> Boolean,
    private val request: suspend (ChatMediaRef) -> ChatMediaFile,
    private val cancel: suspend (Int) -> Unit,
    private val bytes: suspend (ChatMediaRef, ChatMediaFile) -> ByteArray?,
    fastConcurrency: Int = DEFAULT_FAST_CONCURRENCY,
    bulkConcurrency: Int = DEFAULT_BULK_CONCURRENCY,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
    private val retryBaseDelayMs: Long = DEFAULT_RETRY_BASE_DELAY_MS,
    private val isTransientError: (Throwable) -> Boolean = TdErrorClassification::isTransientDownloadError,
    private val downloadTimeoutMs: Long = DOWNLOAD_TIMEOUT_MS,
    private val cancelTimeoutMs: Long = CANCEL_TIMEOUT_MS,
    private val jitter: (Long) -> Long = { span ->
        if (span <= 0L) 0L else Random.nextLong(0L, span + 1L)
    },
    private val fileLocks: SharedMediaFileLocks = SharedMediaFileLocks(),
    private val canCancel: (ChatMediaRef) -> Boolean = { true },
    private val accessGate: StateFlow<Boolean> = MutableStateFlow(true),
) {
    private data class TransferKey(val file: Int, val limit: Int, val mediaClass: Int)
    private class Entry(
        ref: ChatMediaRef,
        val lane: PriorityLaneSemaphore,
        var priority: Int,
    ) {
        val token = PriorityLaneSemaphore.Token()
        val progress = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(0, ref.sizeBytes))
        val update = MutableStateFlow<ChatMediaFile?>(null)
        val requesters = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
        var subscribers = 0
        lateinit var job: Job
    }

    private val lock = Mutex()
    private val cacheLock = Mutex()
    private val entries = mutableMapOf<TransferKey, Entry>()
    private val nativeOwners = MutableStateFlow<Map<Int, Entry>>(emptyMap())
    private val ready = linkedMapOf<ChatMediaRef, ChatMediaTransfer.Cached>()
    private val observedRefs = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
    private val prefetchJobs = mutableMapOf<Int, Job>()
    private val fastLane = PriorityLaneSemaphore(fastConcurrency)
    private val bulkLane = PriorityLaneSemaphore(bulkConcurrency)

    fun observe(ref: ChatMediaRef): Flow<ChatMediaTransfer> = observeInternal(ref, prefetch = false)

    /** True while at least one flow observer (UI or prefetch) is actively collecting [ref]. */
    fun isObserved(ref: ChatMediaRef): Boolean = (observedRefs.value[ref] ?: 0) > 0

    /**
     * Low-priority background warm-up for chat-list avatars or visible message thumbnails.
     * Never blocks interactive UI requests and skips files already cached or queued.
     */
    fun prefetch(refs: Collection<ChatMediaRef>, maxItems: Int = DEFAULT_PREFETCH_LIMIT) {
        val eligible = refs.asSequence()
            .filter { it.canDownload && it.fileId > 0 && (it.kind == ChatMediaKind.Avatar || it.kind == ChatMediaKind.Thumbnail) }
            .filter { it.sizeBytes == null || it.sizeBytes <= it.byteLimit }
            .filter(permitted)
            .distinctBy { it.fileId }
            .take(maxItems)
            .toList()
        if (eligible.isEmpty()) return
        scope.launch {
            for (ref in eligible) {
                var jobRef: Job? = null
                val shouldStart = lock.withLock {
                    if (!permitted(ref)) return@withLock false
                    val alreadyCached = cacheLock.withLock { ref in ready }
                    if (alreadyCached) return@withLock false
                    if (prefetchJobs[ref.fileId]?.isActive == true) return@withLock false
                    if (entries.values.any { entry -> entry.requesters.value.keys.any { it.fileId == ref.fileId } }) {
                        return@withLock false
                    }
                    if (prefetchJobs.size >= maxItems) return@withLock false
                    val lazyJob = scope.launch(start = CoroutineStart.LAZY) {
                        try {
                            observeInternal(ref, prefetch = true).first {
                                it is ChatMediaTransfer.Cached ||
                                    it == ChatMediaTransfer.Unavailable ||
                                    it == ChatMediaTransfer.TooLarge ||
                                    it == ChatMediaTransfer.Failed
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        } finally {
                            val self = jobRef
                            withContext(NonCancellable) {
                                lock.withLock {
                                    if (self == null || prefetchJobs[ref.fileId] === self) prefetchJobs.remove(ref.fileId)
                                }
                            }
                        }
                    }
                    jobRef = lazyJob
                    prefetchJobs[ref.fileId] = lazyJob
                    true
                }
                if (shouldStart) jobRef?.start()
            }
        }
    }

    private fun observeInternal(ref: ChatMediaRef, prefetch: Boolean): Flow<ChatMediaTransfer> = flow {
        if (!ref.canDownload || !permitted(ref) || ref.fileId <= 0) {
            emit(ChatMediaTransfer.Unavailable); return@flow
        }
        if (ref.sizeBytes?.let { it > ref.byteLimit } == true) {
            emit(ChatMediaTransfer.TooLarge); return@flow
        }
        val key = TransferKey(ref.fileId, ref.byteLimit, if (ref.isImage) 1 else if (ref.isVoice) 2 else 0)
        val entry = lock.withLock {
            if (!permitted(ref)) return@withLock null
            val cached = cacheLock.withLock { ready[ref] }
            val current = entries[key]?.takeUnless {
                it.job.isCompleted && (it.progress.value == ChatMediaTransfer.Failed || it.progress.value == ChatMediaTransfer.Unavailable)
            }
            if (current == null && key !in entries && entries.size >= MAX_ACTIVE_ENTRIES) return@withLock null
            val requestedPriority = TdDownloadPriority.forKind(ref.kind, prefetch)
            val shared = current ?: Entry(
                ref = ref,
                lane = if (TdDownloadPriority.isFastLane(ref.kind)) fastLane else bulkLane,
                priority = requestedPriority,
            ).also { created ->
                entries[key] = created
                created.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) {
                        created.progress.value = cached
                    } else {
                        fileLocks.withLock(ref.fileId) {
                            created.lane.withPermit(created.priority, created.token) {
                                download(created)
                            }
                        }
                    }
                }
            }
            if (current != null && requestedPriority > shared.priority) {
                shared.priority = requestedPriority
                shared.lane.promote(shared.token, requestedPriority)
            }
            shared.requesters.update { it + (ref to ((it[ref] ?: 0) + 1)) }
            shared.subscribers++
            observedRefs.update { counts -> counts + (ref to ((counts[ref] ?: 0) + 1)) }
            shared.job.start()
            shared
        }
        if (entry == null) { emit(ChatMediaTransfer.Unavailable); return@flow }
        try {
            combine(entry.progress, entry.requesters, accessGate) { state, current, verified ->
                if (!verified || ref !in current || !permitted(ref)) ChatMediaTransfer.Unavailable else state
            }.distinctUntilChanged().collect { emit(it) }
        } finally {
            withContext(NonCancellable) {
                var jobToJoin: Job? = null
                lock.withLock {
                    entry.subscribers--
                    entry.requesters.update { current ->
                        val count = current[ref] ?: 0
                        if (count > 1) current + (ref to (count - 1)) else current - ref
                    }
                    observedRefs.update { counts ->
                        val count = counts[ref] ?: 0
                        if (count > 1) counts + (ref to (count - 1)) else counts - ref
                    }
                    if (entry.subscribers == 0) {
                        jobToJoin = entry.job
                        if (entries[key] === entry) entries.remove(key)
                    }
                }
                // Never hold the scheduler lock while a slow CancelDownloadFile (up to 3s) finishes.
                val job = jobToJoin
                job?.cancelAndJoin()
            }
        }
    }

    fun update(file: ChatMediaFile) {
        nativeOwners.value[file.id]?.update?.value = file
    }

    suspend fun invalidate(select: (ChatMediaRef) -> Boolean) = invalidateNow(select)

    private suspend fun invalidateNow(select: (ChatMediaRef) -> Boolean) {
        val jobsToCancel = mutableListOf<Job>()
        lock.withLock {
            val prefetches = prefetchJobs.values.toList()
            prefetchJobs.clear()
            jobsToCancel += prefetches
            entries.toList().forEach { (key, entry) ->
                entry.requesters.update { before -> before.filterKeys { !select(it) } }
                if (entry.requesters.value.keys.none(permitted)) {
                    entries.remove(key)
                    entry.progress.value = ChatMediaTransfer.Unavailable
                    jobsToCancel += entry.job
                }
            }
            cacheLock.withLock { ready.keys.removeAll(select) }
        }
        // Cancellation runs outside the scheduler lock and never joins, so UpdateFile/collector paths stay live.
        jobsToCancel.forEach { it.cancel() }
    }

    suspend fun disallow(chatId: Long) = invalidateNow { it.chatId == chatId }
    suspend fun reset() = invalidateNow { true }

    /** Drops cached decoded-ready bytes (e.g. after the user clears the app cache). */
    suspend fun clearMemoryCache() {
        cacheLock.withLock { ready.clear() }
    }

    private suspend fun retryDelay(attempt: Int, error: Throwable?): Long {
        val retryAfterSeconds = error?.let(TdErrorClassification::floodRetryAfterSeconds)
        if (retryAfterSeconds != null) return retryAfterSeconds * 1000L
        val shift = (attempt - 1).coerceIn(0, 16)
        val exponential = retryBaseDelayMs.coerceAtLeast(0L) * (1L shl shift)
        val capped = exponential.coerceAtMost(MAX_RETRY_DELAY_MS)
        val span = capped / 4L
        return capped + jitter(span).coerceIn(0L, span)
    }

    private suspend fun cancelNative(ref: ChatMediaRef) {
        withContext(NonCancellable) {
            withTimeoutOrNull(cancelTimeoutMs) {
                if (!canCancel(ref)) return@withTimeoutOrNull
                try { cancel(ref.fileId) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }
    }

    private suspend fun download(entry: Entry) {
        fun allowed() = entry.requesters.value.keys.filter(permitted)
        val driver = allowed().firstOrNull() ?: run {
            entry.progress.value = ChatMediaTransfer.Unavailable; return
        }
        nativeOwners.update { it + (driver.fileId to entry) }
        var started = false
        var done = false
        try {
            var attempt = 0
            while (true) {
                if (allowed().isEmpty()) {
                    entry.progress.value = ChatMediaTransfer.Unavailable
                    return
                }
                entry.update.value = null
                try {
                    withTimeout(downloadTimeoutMs) {
                        started = true
                        val initial = request(driver)
                        entry.update.compareAndSet(null, initial)
                        entry.update.filterNotNull().first { file ->
                            val tooLarge = file.bytes?.let { it > driver.byteLimit } == true || file.downloaded > driver.byteLimit
                            when {
                                allowed().isEmpty() -> {
                                    entry.progress.value = ChatMediaTransfer.Unavailable
                                    true
                                }
                                tooLarge -> {
                                    entry.progress.value = ChatMediaTransfer.TooLarge
                                    true
                                }
                                file.complete -> {
                                    val source = allowed().firstOrNull() ?: return@first true
                                    val content = bytes(source, file)
                                    val result = if (source.isVoice) ChatMediaTransfer.Cached(null, content) else ChatMediaTransfer.Cached(content)
                                    cacheLock.withLock {
                                        for (active in allowed().filterNot { it.isVoice }) {
                                            ready.remove(active)
                                            ready[active] = result
                                        }
                                        while (ready.size > MAX_READY_CACHE_ENTRIES ||
                                            ready.values.sumOf { it.imageBytes?.size ?: 0 } > MAX_READY_CACHE_BYTES
                                        ) {
                                            ready.remove(ready.keys.first())
                                        }
                                    }
                                    entry.progress.value = result
                                    done = true
                                    true
                                }
                                !file.active -> throw InactiveDownloadException()
                                else -> {
                                    entry.progress.value = ChatMediaTransfer.Downloading(file.downloaded, file.bytes)
                                    false
                                }
                            }
                        }
                    }
                    return
                } catch (e: TimeoutCancellationException) {
                    if (attempt < maxRetries && allowed().isNotEmpty()) {
                        if (started) { cancelNative(driver); started = false }
                        attempt++
                        delay(retryDelay(attempt, null))
                        continue
                    }
                    entry.progress.value = ChatMediaTransfer.Failed
                    return
                } catch (e: InactiveDownloadException) {
                    if (attempt < maxRetries && allowed().isNotEmpty()) {
                        if (started) { cancelNative(driver); started = false }
                        attempt++
                        delay(retryDelay(attempt, null))
                        continue
                    }
                    entry.progress.value = ChatMediaTransfer.Failed
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val transient = isTransientError(e) || TdErrorClassification.isFloodWait(e)
                    if (transient && attempt < maxRetries && allowed().isNotEmpty()) {
                        if (started) { cancelNative(driver); started = false }
                        attempt++
                        delay(retryDelay(attempt, e))
                        continue
                    }
                    entry.progress.value = ChatMediaTransfer.Failed
                    return
                }
            }
        } finally {
            nativeOwners.update { if (it[driver.fileId] === entry) it - driver.fileId else it }
            if (started && !done) cancelNative(driver)
        }
    }

    private companion object {
        const val DEFAULT_FAST_CONCURRENCY = 4
        const val DEFAULT_BULK_CONCURRENCY = 3
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_RETRY_BASE_DELAY_MS = 400L
        const val MAX_RETRY_DELAY_MS = 30_000L
        const val DEFAULT_PREFETCH_LIMIT = 16
        const val MAX_ACTIVE_ENTRIES = 512
        const val MAX_READY_CACHE_ENTRIES = 96
        const val MAX_READY_CACHE_BYTES = 12 * 1024 * 1024
        const val DOWNLOAD_TIMEOUT_MS = 45_000L
        const val CANCEL_TIMEOUT_MS = 3_000L
    }
}

internal expect val canReadChatMediaFiles: Boolean
internal expect suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray?
