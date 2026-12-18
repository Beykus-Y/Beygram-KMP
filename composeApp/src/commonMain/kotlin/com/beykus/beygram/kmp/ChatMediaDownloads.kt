package com.beykus.beygram.kmp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class ChatMediaFile(
    val id: Int, val bytes: Long?, val downloaded: Long,
    val active: Boolean, val complete: Boolean, val privatePath: String,
) {
    override fun toString() = "ChatMediaFile(redacted)"
}

/**
 * Per-account priority-aware parallel file download scheduler.
 * - Separates small latency-sensitive assets (avatars, thumbnails, voice notes) into a dedicated fast lane
 *   so they never stall behind large photos/audio/documents.
 * - Orders waiting downloads within each lane by [TdDownloadPriority] (higher priority first, FIFO ties).
 * - Deduplicates concurrent requests for the same `fileId` and keeps exclusive native ownership per `fileId`.
 * - Streams progress reactively from TDLib `UpdateFile` events (no polling).
 * - Cancels native downloads when the last observer leaves or access is revoked.
 * - Retries transient failures (timeouts / 429 / 5xx) with bounded backoff without retrying permanent errors.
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
) {
    private data class TransferKey(val file: Int, val limit: Int, val mediaClass: Int)
    private class Entry(
        ref: ChatMediaRef,
        val nativeLock: Mutex,
        val fastLane: Boolean,
        val priority: Int,
    ) {
        val progress = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(0, ref.sizeBytes))
        val update = MutableStateFlow<ChatMediaFile?>(null)
        val requesters = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
        var subscribers = 0
        lateinit var job: Job
    }

    private val lock = Mutex()
    private val cacheLock = Mutex()
    private val entries = mutableMapOf<TransferKey, Entry>()
    private val fileLocks = mutableMapOf<Int, Mutex>()
    private val nativeOwners = MutableStateFlow<Map<Int, Entry>>(emptyMap())
    private val ready = linkedMapOf<ChatMediaRef, ChatMediaTransfer.Cached>()
    private val fastLane = PriorityLaneSemaphore(fastConcurrency)
    private val bulkLane = PriorityLaneSemaphore(bulkConcurrency)
    private val prefetchJobs = mutableMapOf<Int, Job>()

    fun observe(ref: ChatMediaRef): Flow<ChatMediaTransfer> = observeInternal(ref, prefetch = false)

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
                val shouldStart = lock.withLock {
                    if (!permitted(ref)) return@withLock false
                    val alreadyCached = cacheLock.withLock { ref in ready }
                    if (alreadyCached) return@withLock false
                    if (prefetchJobs[ref.fileId]?.isActive == true) return@withLock false
                    if (prefetchJobs.size >= maxItems) return@withLock false
                    true
                }
                if (!shouldStart) continue
                val job = scope.launch {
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
                        withContext(NonCancellable) {
                            lock.withLock { prefetchJobs.remove(ref.fileId) }
                        }
                    }
                }
                lock.withLock { prefetchJobs[ref.fileId] = job }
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
            val shared = current ?: Entry(
                ref = ref,
                nativeLock = fileLocks.getOrPut(ref.fileId) { Mutex() },
                fastLane = TdDownloadPriority.isFastLane(ref.kind),
                priority = TdDownloadPriority.forKind(ref.kind, prefetch),
            ).also { created ->
                entries[key] = created
                created.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) {
                        created.progress.value = cached
                    } else {
                        val lane = if (created.fastLane) fastLane else bulkLane
                        created.nativeLock.withLock {
                            lane.withPermit(created.priority) {
                                download(created)
                            }
                        }
                    }
                }
            }
            shared.requesters.update { it + (ref to ((it[ref] ?: 0) + 1)) }
            shared.subscribers++
            shared.job.start()
            shared
        }
        if (entry == null) { emit(ChatMediaTransfer.Unavailable); return@flow }
        try {
            combine(entry.progress, entry.requesters) { state, current ->
                if (ref !in current || !permitted(ref)) ChatMediaTransfer.Unavailable else state
            }.distinctUntilChanged().collect { emit(it) }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    entry.subscribers--
                    entry.requesters.update { current ->
                        val count = current[ref] ?: 0
                        if (count > 1) current + (ref to (count - 1)) else current - ref
                    }
                    if (entry.subscribers == 0) {
                        entry.job.cancelAndJoin()
                        if (entries[key] === entry) entries.remove(key)
                        if (entries.keys.none { it.file == ref.fileId }) fileLocks.remove(ref.fileId)
                    }
                }
            }
        }
    }

    fun update(file: ChatMediaFile) {
        nativeOwners.value[file.id]?.update?.value = file
    }

    suspend fun invalidate(select: (ChatMediaRef) -> Boolean) {
        val cancelledPrefetches = lock.withLock {
            val prefetches = prefetchJobs.values.toList()
            prefetchJobs.clear()
            entries.values.toList().forEach { entry ->
                entry.requesters.update { before -> before.filterKeys { !select(it) } }
                if (entry.requesters.value.keys.none(permitted)) {
                    entry.progress.value = ChatMediaTransfer.Unavailable
                    entry.job.cancelAndJoin()
                }
            }
            cacheLock.withLock { ready.keys.removeAll(select) }
            prefetches
        }
        cancelledPrefetches.forEach { it.cancel() }
    }

    suspend fun disallow(chatId: Long) = invalidate { it.chatId == chatId }
    suspend fun reset() = invalidate { true }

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
                    withTimeout(DOWNLOAD_TIMEOUT_MS) {
                        started = true
                        val initial = request(driver)
                        entry.update.compareAndSet(null, initial)
                        entry.update.filterNotNull().first { file ->
                            val tooLarge = file.bytes?.let { it > driver.byteLimit } == true || file.downloaded > driver.byteLimit
                            if (allowed().isEmpty()) {
                                entry.progress.value = ChatMediaTransfer.Unavailable; true
                            } else if (tooLarge) {
                                entry.progress.value = ChatMediaTransfer.TooLarge; true
                            } else if (file.complete) {
                                done = true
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
                                true
                            } else {
                                entry.progress.value = ChatMediaTransfer.Downloading(file.downloaded, file.bytes)
                                false
                            }
                        }
                    }
                    return
                } catch (e: CancellationException) {
                    if (e is TimeoutCancellationException && attempt < maxRetries && allowed().isNotEmpty()) {
                        if (started) {
                            withContext(NonCancellable) {
                                withTimeoutOrNull(CANCEL_TIMEOUT_MS) { try { cancel(driver.fileId) } catch (_: Exception) {} }
                            }
                            started = false
                        }
                        attempt++
                        delay(retryBaseDelayMs * attempt)
                        continue
                    }
                    if (e is TimeoutCancellationException) {
                        entry.progress.value = ChatMediaTransfer.Failed
                        return
                    }
                    throw e
                } catch (e: Exception) {
                    if (isTransientError(e) && attempt < maxRetries && allowed().isNotEmpty()) {
                        if (started) {
                            withContext(NonCancellable) {
                                withTimeoutOrNull(CANCEL_TIMEOUT_MS) { try { cancel(driver.fileId) } catch (_: Exception) {} }
                            }
                            started = false
                        }
                        attempt++
                        delay(retryBaseDelayMs * attempt)
                        continue
                    }
                    entry.progress.value = ChatMediaTransfer.Failed
                    return
                }
            }
        } finally {
            nativeOwners.update { if (it[driver.fileId] === entry) it - driver.fileId else it }
            if (started && !done) withContext(NonCancellable) {
                withTimeoutOrNull(CANCEL_TIMEOUT_MS) { try { cancel(driver.fileId) } catch (_: Exception) {} }
            }
        }
    }

    private companion object {
        const val DEFAULT_FAST_CONCURRENCY = 4
        const val DEFAULT_BULK_CONCURRENCY = 3
        const val DEFAULT_MAX_RETRIES = 2
        const val DEFAULT_RETRY_BASE_DELAY_MS = 400L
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
