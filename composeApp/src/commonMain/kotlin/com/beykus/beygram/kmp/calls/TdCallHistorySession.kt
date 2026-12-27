package com.beykus.beygram.kmp.calls

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlin.coroutines.coroutineContext

private const val CALL_PAGE_SIZE = 50
// Guard against malformed cyclic cursors and unbounded retention. A refresh
// starts a new session; no disk snapshot or call payload is persisted.
private const val MAX_CALL_PAGES = 200
private const val MAX_CALL_CURSOR_LENGTH = 4096

internal fun Message.canEnterCallHistory(): Boolean =
    id > 0 && chatId != 0L && date > 0 &&
        content is MessageCall && canBeSaved && receiverId == null &&
        selfDestructType == null && selfDestructIn == 0.0 && autoDeleteIn == 0.0 &&
        ephemeralContent == null && restrictionInfo == null &&
        schedulingState == null && sendingState == null

internal fun CallDiscardReason?.callHistoryStatus(duration: Int, outgoing: Boolean): CallHistoryStatus = when {
    duration > 0 -> CallHistoryStatus.Answered
    this is CallDiscardReasonDeclined -> CallHistoryStatus.Declined
    this is CallDiscardReasonMissed && !outgoing -> CallHistoryStatus.Missed
    else -> CallHistoryStatus.NoAnswer
}

internal class TdCallHistorySession(
    private val current: () -> Boolean,
    private val dispatch: suspend (TdFunction<out TdObject>, () -> Boolean) -> TdObject,
    private val trackCandidates: suspend (Set<Pair<Long, Long>>, () -> Boolean) -> Unit,
    private val chatAllowed: suspend (Chat) -> Boolean,
    private val rowAllowed: (Message, Long) -> Boolean,
    private val recordDenial: suspend (Long, Long?) -> Unit,
    private val mediaRevision: () -> Long,
    private val commit: suspend (() -> Set<Pair<Long, Long>>) -> Unit,
    private val onClose: () -> Unit,
) : CallHistorySession {
    private val closed = MutableStateFlow(false)
    private val lock = Mutex()
    private val _state = MutableStateFlow(CallHistoryState())
    override val state = _state.asStateFlow()
    private var next = ""
    private val usedOffsets = mutableSetOf<String>()
    private val deniedChats = mutableSetOf<Long>()
    private val deniedRows = mutableSetOf<Pair<Long, Long>>()
    override fun isCurrent() = !closed.value && current()
    override fun close() {
        if (closed.compareAndSet(false, true)) onClose()
        _state.value = CallHistoryState()
    }

    private suspend fun publish(action: () -> Unit) {
        coroutineContext.ensureActive()
        commit {
            if (!isCurrent()) throw CallHistoryChanged()
            action()
            _state.value.rows.map { it.chatId to it.messageId }.toSet()
        }
    }

    private suspend fun <T : TdObject> request(function: TdFunction<T>): T {
        @Suppress("UNCHECKED_CAST")
        return dispatch(function, ::isCurrent) as T
    }

    override suspend fun loadMore() {
        if (!isCurrent() || !lock.tryLock()) return
        suspend fun denyRow(row: Pair<Long, Long>) {
            deniedRows += row
            recordDenial(row.first, row.second)
        }
        suspend fun denyChat(chat: Long) {
            deniedChats += chat
            recordDenial(chat, null)
        }
        fun safePrevious() = _state.value.rows.filterNot {
            it.chatId in deniedChats || (it.chatId to it.messageId) in deniedRows
        }
        try {
            if (_state.value.loadedOnce && !_state.value.canLoadMore) return
            val offset = next
            val floor = mediaRevision()
            publish { _state.value = _state.value.copy(loading = true, failed = false) }
            val found = request(SearchCallMessages(offset, CALL_PAGE_SIZE, false))
            // A search response is only a set of candidate ids. It may be
            // stale or contain another content type. Never publish its metadata.
            val rawCandidates = found.messages.asSequence().take(CALL_PAGE_SIZE).filterNotNull()
                .filter { it.id > 0 && it.chatId != 0L && it.content is MessageCall }.toList()
            // Install the exact candidate watch under the native receipt lock
            // before any GetChat/GetMessage or publication. A receipt before
            // registration is covered by the shared sticky privacy facts.
            trackCandidates(rawCandidates.filter { it.canEnterCallHistory() }
                .map { it.chatId to it.id }.toSet(), ::isCurrent)
            val candidates = rawCandidates.groupBy { it.chatId to it.id }.values.mapNotNull { copies ->
                    if (copies.any { !it.canEnterCallHistory() || !rowAllowed(it, floor) }) {
                        denyRow(copies.first().chatId to copies.first().id)
                        null
                    } else copies.first()
                }
            val chats = mutableMapOf<Long, Chat?>()
            val rows = mutableListOf<CallHistoryRow>()
            for (candidate in candidates) {
                val key = candidate.chatId to candidate.id
                if (candidate.chatId in deniedChats || key in deniedRows || !rowAllowed(candidate, floor)) {
                    denyRow(key)
                    continue
                }
                val chat = if (candidate.chatId in chats) chats[candidate.chatId] else {
                    val fetched = try { request(GetChat(chatId = candidate.chatId)) }
                    catch (e: TdException) { if (e.code == 404) null else throw e }
                    if (fetched != null && fetched.id != candidate.chatId) {
                        denyChat(candidate.chatId)
                        throw CallHistoryChanged()
                    }
                    val admitted = fetched?.takeIf { it.type is ChatTypePrivate && it.canEnterGhostArchive() }
                    val allowed = admitted?.let { if (chatAllowed(it)) it else null }
                    chats[candidate.chatId] = allowed
                    if (allowed == null) denyChat(candidate.chatId)
                    allowed
                } ?: continue
                val message = try { request(GetMessage(chatId = candidate.chatId, messageId = candidate.id)) }
                catch (e: TdException) { if (e.code == 404) null else throw e }
                if (message != null && (message.chatId != key.first || message.id != key.second)) {
                    denyRow(key)
                    throw CallHistoryChanged()
                }
                if (message == null || !message.canEnterCallHistory() || !rowAllowed(message, floor)) {
                    denyRow(key)
                    continue
                }
                val call = message.content as MessageCall
                if (call.duration < 0) { denyRow(key); continue }
                rows += CallHistoryRow(
                    chat.id, message.id, chat.title.take(128).trimEnd { it.isHighSurrogate() }, message.isOutgoing, call.isVideo,
                    call.discardReason.callHistoryStatus(call.duration, message.isOutgoing),
                    call.duration, message.date.toLong(),
                )
            }
            val continuation = found.nextOffset
            val malformed = continuation.length > MAX_CALL_CURSOR_LENGTH ||
                (continuation.isNotEmpty() && (continuation == offset || continuation in usedOffsets))
            if (deniedChats.size + deniedRows.size > CALL_PAGE_SIZE * MAX_CALL_PAGES) {
                publish { _state.value = CallHistoryState(loadedOnce = true, failed = true, limitReached = true) }
                return
            }
            if (malformed) error("Некорректный курсор истории")
            publish {
                // Commit against the same owner/probe/receipt version. Any
                // matching privacy update while fetching makes this page stale.
                usedOffsets += offset
                next = continuation
                val limit = usedOffsets.size >= MAX_CALL_PAGES && next.isNotEmpty()
                _state.value = CallHistoryState(
                    rows = (safePrevious() + rows.filterNot { it.chatId in deniedChats ||
                        (it.chatId to it.messageId) in deniedRows }).distinctBy { it.chatId to it.messageId },
                    loadedOnce = true,
                    canLoadMore = next.isNotEmpty() && !limit,
                    limitReached = limit,
                )
            }
        } catch (e: CancellationException) {
            // Cancelled host no longer has a publishable in-flight page.
            close()
            throw e
        } catch (_: Exception) {
            // A transient error retains completed, still-authorized pages and
            // the failed cursor; any fresh denial already observed wins.
            if (isCurrent()) try {
                publish {
                    _state.value = if (deniedChats.size + deniedRows.size > CALL_PAGE_SIZE * MAX_CALL_PAGES)
                        CallHistoryState(loadedOnce = true, failed = true, limitReached = true)
                    else _state.value.copy(rows = safePrevious(), loading = false, failed = true)
                }
            } catch (_: CallHistoryChanged) { /* revoked before commit */ }
        } finally {
            if (!isCurrent()) _state.value = CallHistoryState()
            lock.unlock()
        }
    }
}
