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

/** Per-gateway owner. A shared request never outlives all its collectors. */
internal class ChatMediaDownloads(
    private val scope: CoroutineScope,
    private val permitted: (ChatMediaRef) -> Boolean,
    private val request: suspend (ChatMediaRef) -> ChatMediaFile,
    private val cancel: suspend (Int) -> Unit,
    private val bytes: suspend (ChatMediaRef, ChatMediaFile) -> ByteArray?,
) {
    private class Entry(val ref: ChatMediaRef) {
        val progress = MutableStateFlow<ChatMediaTransfer>(ChatMediaTransfer.Downloading(0, ref.sizeBytes))
        val update = MutableStateFlow<ChatMediaFile?>(null)
        val chats = mutableSetOf(ref.chatId)
        var subscribers = 0
        lateinit var job: Job
    }
    private val lock = Mutex()
    private val cacheLock = Mutex()
    private val entries = mutableMapOf<Int, Entry>()
    private val ready = linkedMapOf<Pair<Long, Int>, ChatMediaTransfer.Cached>()
    private val slots = Semaphore(4)

    fun observe(ref: ChatMediaRef): Flow<ChatMediaTransfer> = flow {
        if (!ref.canDownload || !permitted(ref) || ref.fileId <= 0) {
            emit(ChatMediaTransfer.Unavailable); return@flow
        }
        if (ref.sizeBytes?.let { it > ref.byteLimit } == true) {
            emit(ChatMediaTransfer.TooLarge); return@flow
        }
        val entry = lock.withLock {
            val cached = cacheLock.withLock { ready[ref.chatId to ref.fileId] }
            if (!permitted(ref)) return@withLock null
            val current = entries[ref.fileId]?.takeUnless {
                it.job.isCompleted && (it.progress.value == ChatMediaTransfer.Failed || it.progress.value == ChatMediaTransfer.Unavailable)
            }
            val active = current ?: Entry(ref).also {
                if (entries.size >= 48) return@withLock null
                entries[ref.fileId] = it
                it.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) it.progress.value = cached
                    else download(it)
                }
            }
            active.chats += ref.chatId
            active.subscribers++
            active.job.start()
            active
        }
        if (entry == null) { emit(ChatMediaTransfer.Unavailable); return@flow }
        try {
            entry.progress.collect { state ->
                if (!permitted(ref)) emit(ChatMediaTransfer.Unavailable)
                else if (state is ChatMediaTransfer.Cached &&
                    (state.imageBytes?.size ?: 0) > ref.byteLimit) emit(ChatMediaTransfer.TooLarge)
                else emit(state)
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    entry.subscribers--
                    if (entry.subscribers == 0) {
                        // The native cancel runs before a replacement request for this file can begin.
                        entry.job.cancelAndJoin()
                        if (entries[ref.fileId] === entry) entries.remove(ref.fileId)
                    }
                }
            }
        }
    }

    suspend fun update(file: ChatMediaFile) {
        lock.withLock { entries[file.id]?.update?.value = file }
    }

    suspend fun disallow(chatId: Long, files: Set<Int>? = null) {
        lock.withLock {
            val affected = entries.values.toList().filter { chatId in it.chats && (files == null || it.ref.fileId in files) }
            affected.forEach { it.progress.value = ChatMediaTransfer.Unavailable; it.job.cancelAndJoin() }
            cacheLock.withLock { ready.keys.removeAll { it.first == chatId && (files == null || it.second in files) } }
        }
    }

    suspend fun reset() {
        lock.withLock {
            entries.values.toList().forEach { it.progress.value = ChatMediaTransfer.Unavailable; it.job.cancelAndJoin() }
            cacheLock.withLock { ready.clear() }
        }
    }

    private suspend fun download(entry: Entry) = slots.withPermit {
        val ref = entry.ref
        var started = false
        var done = false
        try {
            withTimeout(45_000) {
                if (!permitted(ref)) {
                    entry.progress.value = ChatMediaTransfer.Unavailable
                    return@withTimeout
                }
                started = true
                val initial = request(ref)
                entry.update.compareAndSet(null, initial)
                entry.update.filterNotNull().first { file ->
                    val tooLarge = file.bytes?.let { it > ref.byteLimit } == true || file.downloaded > ref.byteLimit
                    if (!permitted(ref)) {
                        entry.progress.value = ChatMediaTransfer.Unavailable; true
                    } else if (tooLarge) {
                        entry.progress.value = ChatMediaTransfer.TooLarge; true
                    } else if (file.complete) {
                        done = true
                        val content = bytes(ref, file)
                        val result = ChatMediaTransfer.Cached(content)
                        if (!permitted(ref)) {
                            entry.progress.value = ChatMediaTransfer.Unavailable
                        } else {
                            cacheLock.withLock {
                                ready.remove(ref.chatId to ref.fileId)
                                ready[ref.chatId to ref.fileId] = result
                                while (ready.size > 64 || ready.values.sumOf { it.imageBytes?.size ?: 0 } > 8 * 1024 * 1024)
                                    ready.remove(ready.keys.first())
                            }
                            entry.progress.value = result
                        }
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
            if (started && !done) withContext(NonCancellable) {
                withTimeoutOrNull(3_000) { try { cancel(ref.fileId) } catch (_: Exception) {} }
            }
        }
    }
}

internal expect val canReadChatMediaFiles: Boolean
internal expect suspend fun checkedChatMediaBytes(accountRoot: String, path: String, limit: Int, read: Boolean): ByteArray?
