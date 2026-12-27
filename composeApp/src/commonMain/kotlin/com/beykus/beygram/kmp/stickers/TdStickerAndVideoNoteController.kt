package com.beykus.beygram.kmp.stickers

import com.beykus.beygram.kmp.ChatMediaFile
import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaLedger
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.PriorityLaneSemaphore
import com.beykus.beygram.kmp.SharedMediaFileLocks
import com.beykus.beygram.kmp.TdDownloadPriority
import com.beykus.beygram.kmp.chatBody
import com.beykus.beygram.kmp.checkedChatMediaBytes
import com.beykus.beygram.kmp.mediaEvent
import com.beykus.beygram.kmp.supportsAppMedia
import io.xbot.tdlib.api.AuthorizationStateReady
import io.xbot.tdlib.api.CancelDownloadFile
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.DownloadFile
import io.xbot.tdlib.api.GetChat
import io.xbot.tdlib.api.GetChatHistory
import io.xbot.tdlib.api.Update
import io.xbot.tdlib.api.UpdateAuthorizationState
import io.xbot.tdlib.api.UpdateChatHasProtectedContent
import io.xbot.tdlib.api.UpdateDeleteMessages
import io.xbot.tdlib.api.UpdateFile
import io.xbot.tdlib.api.UpdateMessageContent
import io.xbot.tdlib.api.UpdateMessageEdited
import io.xbot.tdlib.client.TdClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_CONCURRENT_RAW_DOWNLOADS = 4
private const val RAW_DOWNLOAD_TIMEOUT_MS = 45_000L
private const val RAW_DOWNLOAD_RETRIES = 2
private const val RAW_RETRY_BASE_DELAY_MS = 300L
private const val MAX_IN_MEMORY_RAW_BYTES = 2 * 1024 * 1024

/**
 * Isolated TDLib controller for sticker and video note messages and bounded raw media transfers.
 * Keeps file paths validated inside [databaseDirectory] and revokes grants on edit/delete/protected content.
 * Shares the per-file native lock registry with [com.beykus.beygram.kmp.ChatMediaDownloads] so the two schedulers
 * can never cancel each other's active TDLib download for a common `fileId`.
 */
internal class TdStickerAndVideoNoteController(
    private val databaseDirectory: String,
    private val tdProvider: () -> TdClient,
    private val scope: CoroutineScope,
    private val onChatRemembered: (Chat) -> Unit,
    private val onThumbnailIssued: (ChatMediaRef?) -> ChatMediaRef?,
    fileLocks: SharedMediaFileLocks = SharedMediaFileLocks(),
    private val accessGate: StateFlow<Boolean> = MutableStateFlow(true),
    private val loadChat: suspend (TdClient, Long) -> Chat = { client, id -> client.send(GetChat(chatId = id)) },
) : StickerAndVideoNoteGateway {
    private val td: TdClient get() = tdProvider()

    private val revokedChats = MutableStateFlow<Set<Long>>(emptySet())
    private val allowedChats = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val issuedRefs = MutableStateFlow<Set<ChatMediaRef>>(emptySet())
    private val revisions = MutableStateFlow<Map<Long, Map<Long, Long>>>(emptyMap())
    private val deletedMessages = MutableStateFlow<Map<Long, Map<Long, Boolean>>>(emptyMap())
    private val revisionCounter = MutableStateFlow(0L)
    private val accountRevision = MutableStateFlow(0L)
    private val resettingAccount = MutableStateFlow(false)
    private val resetLock = Mutex()
    private fun currentAccount(generation: Long) =
        accessGate.value && !resettingAccount.value && accountRevision.value == generation

    private val downloads = RawMediaDownloads(
        scope = scope,
        fileLocks = fileLocks,
        permitted = ::isAllowed,
        canCancel = { ref -> accessGate.value && ref.revision >= accountRevision.value },
        accessGate = accessGate,
        request = { ref ->
            val priority = when {
                ref.kind == ChatMediaKind.Thumbnail -> TdDownloadPriority.THUMBNAIL
                (ref.sizeBytes ?: 0L) in 1..MAX_IN_MEMORY_RAW_BYTES.toLong() -> TdDownloadPriority.STICKER
                else -> TdDownloadPriority.VIDEO_NOTE
            }
            td.send(
                DownloadFile(
                    fileId = ref.fileId,
                    priority = priority,
                    limit = ref.byteLimit.toLong() + 1,
                    synchronous = false,
                )
            ).mediaEvent()
        },
        cancel = { id -> td.send(CancelDownloadFile(fileId = id, onlyIfPending = false)) },
        readResult = { ref, file ->
            val path = validatedAccountMediaPath(databaseDirectory, file.privatePath, ref.byteLimit)
                ?: error("Media path outside account root or exceeds limit")
            // Read small payloads (stickers/thumbnails <= 2 MiB) into bytes for cross-platform decoding;
            // larger files (e.g. video notes) keep validated privatePath without copying 32 MiB to RAM.
            // TDLib may report size/expectedSize as 0 for a small completed sticker; probe the real bytes then.
            val declared = file.bytes ?: 0L
            val bytes = if (declared == 0L || declared in 1..MAX_IN_MEMORY_RAW_BYTES.toLong()) {
                checkedChatMediaBytes(databaseDirectory, path, MAX_IN_MEMORY_RAW_BYTES, read = true)
            } else {
                null
            }
            RawMediaTransfer.Ready(bytes = bytes, privatePath = path)
        },
    )

    suspend fun handleUpdate(update: Update) {
        when (update) {
            is UpdateFile -> downloads.update(update.file.mediaEvent())
            is UpdateChatHasProtectedContent -> if (update.hasProtectedContent) {
                revokedChats.update { it + update.chatId }
                allowedChats.update { it + (update.chatId to false) }
                issuedRefs.update { refs -> refs.filterNot { it.chatId == update.chatId }.toSet() }
                downloads.invalidate { it.chatId == update.chatId }
            } else {
                revokedChats.update { it - update.chatId }
                allowedChats.update { it + (update.chatId to true) }
            }
            is UpdateMessageContent -> revoke(update.chatId, listOf(update.messageId), deleted = false)
            is UpdateMessageEdited -> revoke(update.chatId, listOf(update.messageId), deleted = false)
            is UpdateDeleteMessages -> if (!update.fromCache) {
                revoke(update.chatId, update.messageIds, deleted = true)
            }
            is UpdateAuthorizationState -> if (update.authorizationState !is AuthorizationStateReady) {
                resetAccountMedia()
            }
            else -> Unit
        }
    }

    internal suspend fun resetAccountMedia() = resetLock.withLock {
        resettingAccount.value = true
        try {
            accountRevision.value = revisionCounter.updateAndGet { it + 1L }
            revokedChats.value = emptySet()
            allowedChats.value = emptyMap()
            issuedRefs.value = emptySet()
            deletedMessages.value = emptyMap()
            revisions.value = emptyMap()
            downloads.invalidate { true }
        } finally {
            resettingAccount.value = false
        }
    }

    override suspend fun richMediaHistory(chatId: Long, limit: Int): List<RichMediaMessage> {
        val generation = accountRevision.value
        if (!currentAccount(generation)) return emptyList()
        val requestedAt = revisionCounter.value
        val messages = td.send(GetChatHistory(chatId = chatId, limit = limit)).messages.filterNotNull()
        if (!currentAccount(generation)) return emptyList()
        if (messages.any { it.isStickerOrVideoNote() }) {
            try {
                val chat = loadChat(td, chatId)
                if (!currentAccount(generation)) return emptyList()
                onChatRemembered(chat)
                allowedChats.update { it + (chat.id to chat.supportsAppMedia()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!currentAccount(generation)) return emptyList()
                allowedChats.update { it + (chatId to false) }
                downloads.invalidate { it.chatId == chatId }
            }
        }
        if (!currentAccount(generation)) return emptyList()
        val chatAllowed = allowedChats.value[chatId] == true && chatId !in revokedChats.value
        val rows = messages.map { msg ->
            val rev = maxOf(generation, revisions.value[chatId]?.get(msg.id) ?: 0L)
            val deleted = deletedMessages.value[chatId]?.containsKey(msg.id) == true
            val eligible = chatAllowed && !deleted && rev <= requestedAt
            val sticker = msg.extractStickerSummary(eligible, rev)?.let { s ->
                s.copy(
                    file = issueRaw(s.file, generation),
                    thumbnail = if (currentAccount(generation)) onThumbnailIssued(s.thumbnail) else null,
                )
            }
            val videoNote = msg.extractVideoNoteSummary(eligible, rev)?.let { v ->
                v.copy(
                    file = issueRaw(v.file, generation),
                    thumbnail = if (currentAccount(generation)) onThumbnailIssued(v.thumbnail) else null,
                )
            }
            RichMediaMessage(
                id = msg.id,
                chatId = chatId,
                outgoing = msg.isOutgoing,
                text = msg.chatBody(),
                sticker = sticker,
                videoNote = videoNote,
            )
        }.asReversed()
        return if (currentAccount(generation)) rows else emptyList()
    }

    override fun transferRawMedia(ref: ChatMediaRef): Flow<RawMediaTransfer> = downloads.observe(ref)

    suspend fun clearMemoryCache() {
        downloads.clearMemoryCache()
    }

    private fun issueRaw(ref: ChatMediaRef?, generation: Long): ChatMediaRef? {
        if (ref?.canDownload == true) {
            if (!currentAccount(generation)) return ref.copy(canDownload = false)
            issuedRefs.update { current ->
                if (!currentAccount(generation)) current
                else ChatMediaLedger.boundGrants(previous = current, added = ref) { live -> downloads.isObserved(live) }
            }
        }
        return ref
    }

    private fun isAllowed(ref: ChatMediaRef): Boolean =
        accessGate.value && !resettingAccount.value && ref.revision >= accountRevision.value &&
            td.authorizationState.value is AuthorizationStateReady &&
            allowedChats.value[ref.chatId] == true &&
            ref.chatId !in revokedChats.value &&
            ref in issuedRefs.value &&
            (ref.messageId == null ||
                (deletedMessages.value[ref.chatId]?.containsKey(ref.messageId) != true &&
                ref.revision == maxOf(accountRevision.value, revisions.value[ref.chatId]?.get(ref.messageId) ?: 0L)))

    private suspend fun revoke(chatId: Long, messageIds: Collection<Long>, deleted: Boolean) {
        if (messageIds.isEmpty()) return
        val nextRev = revisionCounter.updateAndGet { it + 1L }
        val values = messageIds.associateWith { nextRev }
        revisions.update { prev -> ChatMediaLedger.putPerChat(prev, chatId, values) }
        if (deleted) {
            deletedMessages.update { prev -> ChatMediaLedger.putPerChat(prev, chatId, messageIds.associateWith { true }) }
        }
        fun affected(ref: ChatMediaRef) = ref.chatId == chatId && ref.messageId?.let(messageIds::contains) == true
        issuedRefs.update { refs -> refs.filterNot(::affected).toSet() }
        downloads.invalidate(::affected)
    }
}

private class RawMediaDownloads(
    private val scope: CoroutineScope,
    private val fileLocks: SharedMediaFileLocks,
    private val permitted: (ChatMediaRef) -> Boolean,
    private val canCancel: (ChatMediaRef) -> Boolean,
    private val accessGate: StateFlow<Boolean>,
    private val request: suspend (ChatMediaRef) -> ChatMediaFile,
    private val cancel: suspend (Int) -> Unit,
    private val readResult: suspend (ChatMediaRef, ChatMediaFile) -> RawMediaTransfer.Ready,
) {
    private data class Key(val fileId: Int, val limit: Int)
    private class Entry(ref: ChatMediaRef, val lane: PriorityLaneSemaphore, val priority: Int) {
        val state = MutableStateFlow<RawMediaTransfer>(RawMediaTransfer.Downloading(0L, ref.sizeBytes))
        val update = MutableStateFlow<ChatMediaFile?>(null)
        val requesters = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
        var subscribers = 0
        lateinit var job: Job
    }

    private val lock = Mutex()
    private val entries = mutableMapOf<Key, Entry>()
    private val nativeOwners = MutableStateFlow<Map<Int, Entry>>(emptyMap())
    private val readyCache = linkedMapOf<ChatMediaRef, RawMediaTransfer.Ready>()
    private val observedRefs = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
    private val fastLane = PriorityLaneSemaphore(MAX_CONCURRENT_RAW_DOWNLOADS)
    private val bulkLane = PriorityLaneSemaphore(2)

    fun isObserved(ref: ChatMediaRef): Boolean = (observedRefs.value[ref] ?: 0) > 0

    fun observe(ref: ChatMediaRef): Flow<RawMediaTransfer> = flow {
        if (!ref.canDownload || !permitted(ref) || ref.fileId <= 0) {
            emit(RawMediaTransfer.Unavailable)
            return@flow
        }
        if (ref.sizeBytes?.let { it > ref.byteLimit } == true) {
            emit(RawMediaTransfer.TooLarge)
            return@flow
        }
        val key = Key(ref.fileId, ref.byteLimit)
        val isFast = ref.kind == ChatMediaKind.Thumbnail || (ref.sizeBytes ?: 0L) in 1..MAX_IN_MEMORY_RAW_BYTES.toLong()
        val priority = when {
            ref.kind == ChatMediaKind.Thumbnail -> TdDownloadPriority.THUMBNAIL
            isFast -> TdDownloadPriority.STICKER
            else -> TdDownloadPriority.VIDEO_NOTE
        }
        val entry = lock.withLock {
            if (!permitted(ref)) return@withLock null
            val cached = readyCache[ref]
            val current = entries[key]?.takeUnless {
                it.job.isCompleted && (it.state.value == RawMediaTransfer.Failed || it.state.value == RawMediaTransfer.Unavailable)
            }
            if (current == null && key !in entries && entries.size >= 256) return@withLock null
            val shared = current ?: Entry(
                ref,
                lane = if (isFast) fastLane else bulkLane,
                priority = priority,
            ).also { created ->
                entries[key] = created
                created.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) created.state.value = cached
                    else {
                        fileLocks.withLock(ref.fileId) {
                            created.lane.withPermit(created.priority) { download(created) }
                        }
                    }
                }
            }
            shared.requesters.update { it + (ref to ((it[ref] ?: 0) + 1)) }
            shared.subscribers++
            observedRefs.update { counts -> counts + (ref to ((counts[ref] ?: 0) + 1)) }
            shared.job.start()
            shared
        }
        if (entry == null) {
            emit(RawMediaTransfer.Unavailable)
            return@flow
        }
        try {
            combine(entry.state, entry.requesters, accessGate) { st, current, verified ->
                if (!verified || ref !in current || !permitted(ref)) RawMediaTransfer.Unavailable else st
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
                val job = jobToJoin
                job?.cancelAndJoin()
            }
        }
    }

    fun update(file: ChatMediaFile) {
        nativeOwners.value[file.id]?.update?.value = file
    }

    suspend fun invalidate(select: (ChatMediaRef) -> Boolean) {
        val jobsToCancel = mutableListOf<Job>()
        lock.withLock {
            entries.toList().forEach { (key, entry) ->
                entry.requesters.update { before -> before.filterKeys { !select(it) } }
                if (entry.requesters.value.keys.none(permitted)) {
                    entries.remove(key)
                    entry.state.value = RawMediaTransfer.Unavailable
                    jobsToCancel += entry.job
                }
            }
            readyCache.keys.removeAll(select)
        }
        jobsToCancel.forEach { it.cancel() }
    }

    suspend fun clearMemoryCache() {
        lock.withLock { readyCache.clear() }
    }

    private suspend fun cancelNative(ref: ChatMediaRef) {
        withContext(NonCancellable) {
            withTimeoutOrNull(3_000) {
                if (!canCancel(ref)) return@withTimeoutOrNull
                try { cancel(ref.fileId) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            }
        }
    }

    private suspend fun download(entry: Entry) {
        fun allowed() = entry.requesters.value.keys.filter(permitted)
        val driver = allowed().firstOrNull() ?: run {
            entry.state.value = RawMediaTransfer.Unavailable
            return
        }
        nativeOwners.update { it + (driver.fileId to entry) }
        var started = false
        var done = false
        try {
            var attempt = 0
            while (true) {
                if (allowed().isEmpty()) {
                    entry.state.value = RawMediaTransfer.Unavailable
                    return
                }
                entry.update.value = null
                try {
                    withTimeout(RAW_DOWNLOAD_TIMEOUT_MS) {
                        started = true
                        val initial = request(driver)
                        entry.update.compareAndSet(null, initial)
                        entry.update.filterNotNull().first { file ->
                            val tooLarge = file.bytes?.let { it > driver.byteLimit } == true || file.downloaded > driver.byteLimit
                            when {
                                allowed().isEmpty() -> {
                                    entry.state.value = RawMediaTransfer.Unavailable
                                    true
                                }
                                tooLarge -> {
                                    entry.state.value = RawMediaTransfer.TooLarge
                                    true
                                }
                                file.complete -> {
                                    val source = allowed().firstOrNull() ?: return@first true
                                    val ready = readResult(source, file)
                                    lock.withLock {
                                        for (active in allowed()) {
                                            readyCache.remove(active)
                                            readyCache[active] = ready
                                        }
                                        while (readyCache.size > 48 ||
                                            readyCache.values.sumOf { it.bytes?.size ?: 0 } > 8 * 1024 * 1024
                                        ) {
                                            readyCache.remove(readyCache.keys.first())
                                        }
                                    }
                                    entry.state.value = ready
                                    done = true
                                    true
                                }
                                !file.active -> throw RawInactiveException()
                                else -> {
                                    entry.state.value = RawMediaTransfer.Downloading(file.downloaded, file.bytes)
                                    false
                                }
                            }
                        }
                    }
                    return
                } catch (_: TimeoutCancellationException) {
                    if (attempt < RAW_DOWNLOAD_RETRIES && allowed().isNotEmpty()) {
                        if (started) { cancelNative(driver); started = false }
                        attempt++
                        delay(RAW_RETRY_BASE_DELAY_MS * attempt)
                        continue
                    }
                    entry.state.value = RawMediaTransfer.Failed
                    return
                } catch (_: RawInactiveException) {
                    if (attempt < RAW_DOWNLOAD_RETRIES && allowed().isNotEmpty()) {
                        if (started) { cancelNative(driver); started = false }
                        attempt++
                        delay(RAW_RETRY_BASE_DELAY_MS * attempt)
                        continue
                    }
                    entry.state.value = RawMediaTransfer.Failed
                    return
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    entry.state.value = RawMediaTransfer.Failed
                    return
                }
            }
        } finally {
            nativeOwners.update { if (it[driver.fileId] === entry) it - driver.fileId else it }
            if (started && !done) cancelNative(driver)
        }
    }
}

private class RawInactiveException : Exception()
