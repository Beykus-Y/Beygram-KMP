package com.beykus.beygram.kmp.stickers

import com.beykus.beygram.kmp.ChatMediaFile
import com.beykus.beygram.kmp.ChatMediaKind
import com.beykus.beygram.kmp.ChatMediaRef
import com.beykus.beygram.kmp.PriorityLaneSemaphore
import com.beykus.beygram.kmp.TdDownloadPriority
import com.beykus.beygram.kmp.TdErrorClassification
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

private const val MAX_CONCURRENT_RAW_DOWNLOADS = 4
private const val RAW_DOWNLOAD_TIMEOUT_MS = 45_000L
private const val MAX_IN_MEMORY_RAW_BYTES = 2 * 1024 * 1024

/**
 * Isolated TDLib controller for sticker and video note messages and bounded raw media transfers.
 * Keeps file paths validated inside [databaseDirectory] and revokes grants on edit/delete/protected content.
 */
internal class TdStickerAndVideoNoteController(
    private val databaseDirectory: String,
    private val td: TdClient,
    private val scope: CoroutineScope,
    private val onChatRemembered: (Chat) -> Unit,
    private val onThumbnailIssued: (ChatMediaRef?) -> ChatMediaRef?,
) : StickerAndVideoNoteGateway {

    private val revokedChats = MutableStateFlow<Set<Long>>(emptySet())
    private val allowedChats = MutableStateFlow<Map<Long, Boolean>>(emptyMap())
    private val issuedRefs = MutableStateFlow<Set<ChatMediaRef>>(emptySet())
    private val revisions = MutableStateFlow<Map<Pair<Long, Long>, Long>>(emptyMap())
    private val deletedMessages = MutableStateFlow<Set<Pair<Long, Long>>>(emptySet())
    private val revisionCounter = MutableStateFlow(0L)

    private val downloads = RawMediaDownloads(
        scope = scope,
        permitted = ::isAllowed,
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
            val size = file.bytes ?: 0L
            val bytes = if (size in 1..MAX_IN_MEMORY_RAW_BYTES.toLong()) {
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
            }
            is UpdateMessageContent -> revoke(update.chatId, listOf(update.messageId), deleted = false)
            is UpdateMessageEdited -> revoke(update.chatId, listOf(update.messageId), deleted = false)
            is UpdateDeleteMessages -> if (!update.fromCache) {
                revoke(update.chatId, update.messageIds, deleted = true)
            }
            is UpdateAuthorizationState -> if (update.authorizationState !is AuthorizationStateReady) {
                revokedChats.value = emptySet()
                allowedChats.value = emptyMap()
                issuedRefs.value = emptySet()
                deletedMessages.value = emptySet()
                revisions.value = emptyMap()
                downloads.invalidate { true }
            }
            else -> Unit
        }
    }

    override suspend fun richMediaHistory(chatId: Long, limit: Int): List<RichMediaMessage> {
        val requestedAt = revisionCounter.value
        val messages = td.send(GetChatHistory(chatId = chatId, limit = limit)).messages.filterNotNull()
        if (messages.any { it.isStickerOrVideoNote() }) {
            try {
                val chat = td.send(GetChat(chatId = chatId))
                onChatRemembered(chat)
                allowedChats.update { it + (chat.id to chat.supportsAppMedia()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                allowedChats.update { it + (chatId to false) }
                downloads.invalidate { it.chatId == chatId }
            }
        }
        val chatAllowed = allowedChats.value[chatId] == true && chatId !in revokedChats.value
        return messages.map { msg ->
            val key = chatId to msg.id
            val rev = revisions.value[key] ?: 0L
            val eligible = chatAllowed && key !in deletedMessages.value && rev <= requestedAt
            val sticker = msg.extractStickerSummary(eligible, rev)?.let { s ->
                s.copy(
                    file = issueRaw(s.file),
                    thumbnail = onThumbnailIssued(s.thumbnail),
                )
            }
            val videoNote = msg.extractVideoNoteSummary(eligible, rev)?.let { v ->
                v.copy(
                    file = issueRaw(v.file),
                    thumbnail = onThumbnailIssued(v.thumbnail),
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
    }

    override fun transferRawMedia(ref: ChatMediaRef): Flow<RawMediaTransfer> = downloads.observe(ref)

    private fun issueRaw(ref: ChatMediaRef?): ChatMediaRef? {
        if (ref?.canDownload == true) {
            issuedRefs.update { current ->
                val next = current + ref
                if (next.size <= 1500) next else next.toList().takeLast(1500).toSet()
            }
        }
        return ref
    }

    private fun isAllowed(ref: ChatMediaRef): Boolean =
        td.authorizationState.value is AuthorizationStateReady &&
            allowedChats.value[ref.chatId] == true &&
            ref.chatId !in revokedChats.value &&
            ref in issuedRefs.value &&
            (ref.messageId == null ||
                (ref.chatId to ref.messageId) !in deletedMessages.value &&
                ref.revision == (revisions.value[ref.chatId to ref.messageId] ?: 0L))

    private suspend fun revoke(chatId: Long, messageIds: Collection<Long>, deleted: Boolean) {
        val keys = messageIds.map { chatId to it }.toSet()
        if (keys.isEmpty()) return
        val nextRev = revisionCounter.updateAndGet { it + 1L }
        revisions.update { prev ->
            (prev + keys.associateWith { nextRev }).entries.toList().takeLast(4096).associate { it.toPair() }
        }
        if (deleted) {
            deletedMessages.update { (it + keys).toList().takeLast(4096).toSet() }
        }
        fun affected(ref: ChatMediaRef) = ref.chatId == chatId && ref.messageId?.let(messageIds::contains) == true
        issuedRefs.update { refs -> refs.filterNot(::affected).toSet() }
        downloads.invalidate(::affected)
    }
}

private class RawMediaDownloads(
    private val scope: CoroutineScope,
    private val permitted: (ChatMediaRef) -> Boolean,
    private val request: suspend (ChatMediaRef) -> ChatMediaFile,
    private val cancel: suspend (Int) -> Unit,
    private val readResult: suspend (ChatMediaRef, ChatMediaFile) -> RawMediaTransfer.Ready,
) {
    private data class Key(val fileId: Int, val limit: Int)
    private class Entry(ref: ChatMediaRef, val fileMutex: Mutex) {
        val state = MutableStateFlow<RawMediaTransfer>(RawMediaTransfer.Downloading(0L, ref.sizeBytes))
        val update = MutableStateFlow<ChatMediaFile?>(null)
        val requesters = MutableStateFlow<Map<ChatMediaRef, Int>>(emptyMap())
        var subscribers = 0
        lateinit var job: Job
    }

    private val lock = Mutex()
    private val entries = mutableMapOf<Key, Entry>()
    private val fileLocks = mutableMapOf<Int, Mutex>()
    private val nativeOwners = MutableStateFlow<Map<Int, Entry>>(emptyMap())
    private val readyCache = linkedMapOf<ChatMediaRef, RawMediaTransfer.Ready>()
    private val fastLane = PriorityLaneSemaphore(MAX_CONCURRENT_RAW_DOWNLOADS)
    private val bulkLane = PriorityLaneSemaphore(2)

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
            val shared = current ?: Entry(ref, fileLocks.getOrPut(ref.fileId) { Mutex() }).also { created ->
                entries[key] = created
                created.job = scope.launch(start = CoroutineStart.LAZY) {
                    if (cached != null) created.state.value = cached
                    else {
                        val lane = if (isFast) fastLane else bulkLane
                        created.fileMutex.withLock { lane.withPermit(priority) { download(created) } }
                    }
                }
            }
            shared.requesters.update { it + (ref to ((it[ref] ?: 0) + 1)) }
            shared.subscribers++
            shared.job.start()
            shared
        }
        if (entry == null) {
            emit(RawMediaTransfer.Unavailable)
            return@flow
        }
        try {
            combine(entry.state, entry.requesters) { st, current ->
                if (ref !in current || !permitted(ref)) RawMediaTransfer.Unavailable else st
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
                        if (entries.keys.none { it.fileId == ref.fileId }) fileLocks.remove(ref.fileId)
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
                    entry.state.value = RawMediaTransfer.Unavailable
                    entry.job.cancelAndJoin()
                }
            }
            readyCache.keys.removeAll(select)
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
            withTimeout(RAW_DOWNLOAD_TIMEOUT_MS) {
                started = true
                val initial = request(driver)
                entry.update.compareAndSet(null, initial)
                entry.update.filterNotNull().first { file ->
                    val tooLarge = file.bytes?.let { it > driver.byteLimit } == true || file.downloaded > driver.byteLimit
                    if (allowed().isEmpty()) {
                        entry.state.value = RawMediaTransfer.Unavailable
                        true
                    } else if (tooLarge) {
                        entry.state.value = RawMediaTransfer.TooLarge
                        true
                    } else if (file.complete) {
                        done = true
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
                        true
                    } else {
                        entry.state.value = RawMediaTransfer.Downloading(file.downloaded, file.bytes)
                        false
                    }
                }
            }
        } catch (_: TimeoutCancellationException) {
            entry.state.value = RawMediaTransfer.Failed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            entry.state.value = RawMediaTransfer.Failed
        } finally {
            nativeOwners.update { if (it[driver.fileId] === entry) it - driver.fileId else it }
            if (started && !done) {
                withContext(NonCancellable) {
                    withTimeoutOrNull(3_000) { runCatching { cancel(driver.fileId) } }
                }
            }
        }
    }
}
