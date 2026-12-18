package com.beykus.beygram.kmp

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

internal data class ChatMediaFile(
    val id: Int, val bytes: Long?, val downloaded: Long,
    val active: Boolean, val complete: Boolean, val privatePath: String,
) {
    override fun toString() = "ChatMediaFile(redacted)"
}

/** Per-account downloads. Only one native request can own a file, even across incompatible limits. */
internal class ChatMediaDownloads(
    private val scope: CoroutineScope,
    private val permitted: (ChatMediaRef) -> Boolean,
    private val request: suspend (ChatMediaRef) -> ChatMediaFile,
    private val cancel: suspend (Int) -> Unit,
    private val bytes: suspend (ChatMediaRef, ChatMediaFile) -> ByteArray?,
) {
    private data class TransferKey(val file: Int, val limit: Int, val mediaClass: Int)
    private class Entry(ref: ChatMediaRef, val nativeLock: Mutex) {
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
    private val slots = Semaphore(4)

    fun observe(ref: ChatMediaRef): Flow<ChatMediaTransfer> = flow {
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
            if (current == null && key !in entries && entries.size >= 48) return@withLock null
            val shared = current ?: Entry(ref,fileLocks.getOrPut(ref.fileId) { Mutex() }).also {
                entries[key] = it
                it.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) it.progress.value = cached
                    else it.nativeLock.withLock { slots.withPermit { download(it) } }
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
        lock.withLock {
            entries.values.toList().forEach { entry ->
                entry.requesters.update { before -> before.filterKeys { !select(it) } }
                if (entry.requesters.value.keys.none(permitted)) {
                    entry.progress.value = ChatMediaTransfer.Unavailable
                    entry.job.cancelAndJoin()
                }
            }
            cacheLock.withLock { ready.keys.removeAll(select) }
        }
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
            withTimeout(45_000) {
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
                            while (ready.size > 64 || ready.values.sumOf { it.imageBytes?.size ?: 0 } > 8 * 1024 * 1024)
                                ready.remove(ready.keys.first())
                        }
                        entry.progress.value = result
                        true
                    } else {
                        entry.progress.value = ChatMediaTransfer.Downloading(file.downloaded, file.bytes)
                        false
                    }
                }
            }
        } catch (_: TimeoutCancellationException) { entry.progress.value = ChatMediaTransfer.Failed }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { entry.progress.value = ChatMediaTransfer.Failed }
        finally {
            nativeOwners.update { if (it[driver.fileId] === entry) it - driver.fileId else it }
            if (started && !done) withContext(NonCancellable) {
                withTimeoutOrNull(3_000) { try { cancel(driver.fileId) } catch (_: Exception) {} }
            }
        }
    }
}

internal expect val canReadChatMediaFiles: Boolean
internal expect suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray?
