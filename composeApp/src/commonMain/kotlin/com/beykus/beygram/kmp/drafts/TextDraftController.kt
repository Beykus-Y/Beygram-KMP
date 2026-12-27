package com.beykus.beygram.kmp.drafts

import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class DraftOwner(val id: Long, val epoch: Long)
internal sealed interface RemoteTextDraft {
    data class Plain(val text: String, val date: Int = 0) : RemoteTextDraft {
        override fun toString() = "Plain draft"
    }
    data object Unsupported : RemoteTextDraft
    data object Secret : RemoteTextDraft
}

/** The gateway serializes commit and native dispatch on the same identity lock. */
internal class DraftAccess(
    val owner: DraftOwner,
    val probe: Long,
    val current: () -> Boolean,
    val commit: suspend (() -> Unit) -> Boolean,
    val nowSeconds: () -> Int,
    val fetch: suspend (Long, () -> Boolean) -> RemoteTextDraft,
    val push: suspend (Long, RemoteTextDraft.Plain, () -> Boolean, () -> Unit) -> Boolean,
    val send: suspend (Long, String, Long?, () -> Boolean) -> Unit,
)

private enum class Mode { Unknown, Plain, Unsupported, Secret }
private data class OwnWrite(val revision: Long, val epoch: Long, val probe: Long, val value: RemoteTextDraft.Plain)
private data class AcceptedClear(
    val sentRevision: Long, val clearRevision: Long, val text: String,
    val expected: RemoteTextDraft.Plain?,
) { override fun toString() = "AcceptedClear(revision=$clearRevision)" }
private data class EntryState(
    val text: String = "",
    val revision: Long = 0,
    val dirty: Boolean = false,
    val mode: Mode = Mode.Unknown,
    val error: Boolean = false,
    val editor: Any? = null,
    val edited: Boolean = false,
    val historicalHold: Boolean = false,
    val historyFence: Long = 0L,
    val remoteSequence: Long = 0,
    val authoritative: RemoteTextDraft? = null,
    val origin: RemoteTextDraft.Plain? = null,
    val suspect: Boolean = false,
    val ownWrites: List<OwnWrite> = emptyList(),
    val inFlight: OwnWrite? = null,
    // A dispatched write without a definite acknowledgment remains unresolved
    // even if a newer event drops dirty/clear. Only a fresh exact proof or a
    // later acknowledged native write can settle it.
    val unconfirmedWrite: OwnWrite? = null,
    val clear: AcceptedClear? = null,
) {
    fun view() = TextDraftView(text, revision, when {
        error && suspect -> TextDraftStatus.Failed
        mode == Mode.Secret || mode == Mode.Unsupported -> TextDraftStatus.Unsupported
        error || (unconfirmedWrite != null && inFlight == null && !dirty && clear == null) -> TextDraftStatus.Failed
        mode == Mode.Unknown || suspect -> TextDraftStatus.Loading
        dirty || clear != null || inFlight != null -> TextDraftStatus.Pending
        else -> TextDraftStatus.Synced
    })
    override fun toString() = "Draft entry(revision=$revision, mode=$mode, dirty=$dirty)"
}

/** Local-first in-memory plain drafts for one positively verified owner.
 * The only durable copy is TDLib's actual draft. Native writes are serialized
 * per chat, including a confirmed-send clear. No background path sends a message.
 */
@OptIn(FlowPreview::class)
internal class TextDraftController(private val parent: CoroutineScope, private val debounceMs: Long = 400) {
    private val lock = Mutex()
    private var owner: DraftOwner? = null
    private var scope = ownerScope()
    private var cachedProofJob: Job? = null
    private val entries = mutableMapOf<Long, Entry>()
    // Non-suspending user ingress reservations prevent a queued edit or Send
    // from slipping between the settled check and native account retirement.
    private val switchIngress = MutableStateFlow(0)

    private fun reserveIngress(): Boolean {
        while (true) {
            val count = switchIngress.value
            if (count < 0 || count == Int.MAX_VALUE) return false
            if (switchIngress.compareAndSet(count,count+1)) return true
        }
    }

    private fun releaseIngress() { switchIngress.update { count -> check(count > 0); count-1 } }

    /** Caller holds the gateway identity lock, as activate/reset already do.
     * Refuse without changing any editor/queue state. A successful CAS fences
     * later retained UI callbacks; only the serial host may then retire TDLib. */
    suspend fun sealForAccountSwitch(): Boolean = lock.withLock {
        if (entries.values.any { entry -> entry.state.value.let { state ->
                state.dirty || state.clear != null || state.inFlight != null || state.unconfirmedWrite != null ||
                    (state.text.isNotEmpty() && (state.suspect || (state.authoritative as? RemoteTextDraft.Plain)?.text != state.text) &&
                        // A read-only historical view cannot refresh. A clean
                        // cached draft whose exact text was already confirmed
                        // by TDLib is not an unsaved local edit. Remote events
                        // during the hold may make that cache stale, but do
                        // not turn it into local-only text.
                        !(state.historicalHold && state.origin?.text == state.text))
            } }) return@withLock false
        switchIngress.compareAndSet(0,-1)
    }

    /** The serial capability was not acquired; no native retirement occurred. */
    fun unsealFailedAccountSwitch() { check(switchIngress.compareAndSet(-1,0)) }

    private fun ownerScope() = CoroutineScope(parent.coroutineContext + SupervisorJob(parent.coroutineContext[Job]))

    private class Entry(val chat: Long, scope: CoroutineScope) {
        val state = MutableStateFlow(EntryState())
        val view = state.map(EntryState::view).stateIn(scope, SharingStarted.Eagerly, state.value.view())
        val signals = Channel<Pair<DraftAccess, Long>>(Channel.CONFLATED)
        val refreshLock = Mutex()
    }

    private fun entryLocked(chat: Long): Entry = entries.getOrPut(chat) {
        Entry(chat, scope).also { entry ->
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                entry.signals.receiveAsFlow().debounce { it.second }.collect { (access, _) ->
                    flush(entry, access)
                }
            }
        }
    }

    private fun eraseLocked() {
        entries.values.forEach {
            it.state.value = EntryState(revision = it.state.value.revision + 1)
            it.signals.close()
        }
        scope.cancel()
        cachedProofJob = null
        entries.clear()
        scope = ownerScope()
        owner = null
    }

    suspend fun reset() = lock.withLock { eraseLocked() }

    /** Caller holds the native identity gate. Same owner retains local unsent text. */
    suspend fun activate(access: DraftAccess) {
        val work = lock.withLock {
            if (!access.current()) return
            if (owner != access.owner) {
                eraseLocked()
                owner = access.owner
            }
            entries.values.toList().also { all ->
                all.forEach { it.state.update { old -> old.copy(editor = null, edited = false,
                    mode = Mode.Unknown, authoritative = null, suspect = true, error = false,
                    inFlight = old.inFlight?.takeIf { it.probe == access.probe }) } }
            }
        }
        work.forEach { entry ->
            if (entry.state.value.historicalHold) return@forEach
            if (entry.state.value.clear != null) entry.signals.trySend(access to 0L)
            else if (entry.state.value.dirty) scope.launch { refresh(entry, access) }
        }
        // A same-owner Ready hold also invalidates the proof of a CLOSED,
        // previously synced nonempty draft. Restore that proof even without an
        // editor reopen or a subsequent connection update. One read worker,
        // not one new coroutine/native request per cached chat.
        cachedProofJob?.cancel()
        val proofWork = work.filter { needsCachedProof(it.state.value) }
        cachedProofJob = if (proofWork.isNotEmpty()) scope.launch {
            for (entry in proofWork) {
                if (!access.current()) return@launch
                refresh(entry, access, cachedProofOnly = true)
            }
        } else null
    }

    private fun needsCachedProof(state: EntryState): Boolean =
        !state.historicalHold && !state.dirty && state.clear == null &&
            (state.unconfirmedWrite != null ||
                (state.text.isNotEmpty() && (state.suspect ||
                    (state.authoritative as? RemoteTextDraft.Plain)?.text != state.text)))

    suspend fun reconnect(access: DraftAccess) {
        val work = lock.withLock { if (access.current() && owner == access.owner) entries.values.toList() else emptyList() }
        work.forEach { entry ->
            if (entry.state.value.historicalHold) return@forEach
            if (entry.state.value.clear != null) entry.signals.trySend(access to 0L)
            else if (entry.state.value.dirty || entry.state.value.mode == Mode.Unknown || entry.state.value.suspect)
                scope.launch { refresh(entry, access) }
        }
    }

    suspend fun open(chat: Long, access: DraftAccess): TextDraftSession? {
        val token = Any()
        val entry = lock.withLock {
            if (!access.current() || owner != access.owner || chat == 0L) null else entryLocked(chat)
        } ?: return null
        // Never acquire the identity gate while the controller map lock is held.
        if (!access.commit { entry.state.update { it.copy(editor = token, edited = false, historicalHold = false,
            historyFence = it.historyFence + if (it.historicalHold) 1L else 0L, suspect = it.suspect || it.historicalHold) } }) return null
        scope.launch { refresh(entry, access) }
        return object : TextDraftSession {
            override val state = entry.view
            override fun isCurrent() = switchIngress.value >= 0 && access.current() && entry.state.value.editor === token

            override suspend fun setHistoricalHold(held: Boolean): Boolean {
                var accepted = false
                var changed = false
                val committed = access.commit {
                    val old = entry.state.value
                    if (old.editor === token) {
                        accepted = true
                        if (old.historicalHold != held) {
                            entry.state.value = old.copy(historicalHold = held, historyFence = old.historyFence + 1L,
                                suspect = old.suspect || !held)
                            changed = true
                        }
                    }
                }
                if (committed && accepted && changed && !held) scope.launch { refresh(entry, access) }
                return committed && accepted
            }

            override fun edit(text: String) {
                val invocation = entry.state.value
                if (!isCurrent() || invocation.historicalHold || !reserveIngress()) return
                val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    var changed = false
                    access.commit {
                        val old = entry.state.value
                        if (old.editor === token && !old.historicalHold && old.historyFence == invocation.historyFence && old.text != text) {
                            entry.state.value = old.copy(text = text, revision = old.revision + 1, clear = null,
                                origin = null, dirty = old.mode != Mode.Secret, edited = true, error = false)
                            changed = true
                        }
                    }
                    if (changed) entry.signals.trySend(access to debounceMs)
                }
                job.invokeOnCompletion { releaseIngress() }
            }

            override suspend fun submit(revision: Long, text: String, replyTo: Long?) {
                require(text.isNotBlank() && text.length <= 4096 && (replyTo == null || replyTo > 0L))
                val invocation = entry.state.value
                check(isCurrent() && !invocation.historicalHold)
                check(reserveIngress()) { "Account transition started" }
                try {
                    // Explicit user action only; the native dispatcher checks the
                    // exact editor, owner, text and revision under the identity gate.
                    access.send(entry.chat, text, replyTo) {
                        val old = entry.state.value
                        old.editor === token && !old.historicalHold && old.historyFence == invocation.historyFence && old.revision == revision && old.text == text
                    }
                    clearAcceptedSnapshot(revision, text)
                } finally { releaseIngress() }
            }

            /** Attachment transport already accepted exactly one media item.
             * Use the same authoritative draft-clear proof as normal submit.
             */
            override suspend fun consumeAcceptedAttachmentCaption(revision: Long, text: String): Boolean {
                if (text.isEmpty()) return true
                if (!reserveIngress()) return false
                return try { clearAcceptedSnapshot(revision, text) } finally { releaseIngress() }
            }

            private suspend fun clearAcceptedSnapshot(revision: Long, text: String): Boolean {
                var queuedClear = false
                var consumed = false
                access.commit {
                    val old = entry.state.value
                    if (old.revision != revision || old.text != text) return@commit
                    consumed = true
                    val nextRevision = old.revision + 1
                    val expected = old.origin?.takeIf { old.authoritative == it && !old.suspect && it.text == text }
                    // Do not turn accepted send into a blind empty draft write.
                    // Fresh GetChat must prove the exact displayed/own-ack value.
                    val intent = if (old.mode == Mode.Secret || old.mode == Mode.Unsupported) null
                        else AcceptedClear(revision, nextRevision, text, expected)
                    entry.state.value = old.copy(text = "", revision = nextRevision, dirty = false,
                        origin = null, clear = intent, edited = old.editor != null, error = false)
                    queuedClear = intent != null
                }
                if (queuedClear) entry.signals.trySend(access to 0L)
                return consumed
            }

            override fun retry() {
                if (!isCurrent() || entry.state.value.historicalHold) return
                if (entry.state.value.clear != null) entry.signals.trySend(access to 0L)
                else scope.launch { refresh(entry, access) }
            }

            override fun close() {
                val closingHistorical = entry.state.value.historicalHold
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    var closed = false
                    access.commit {
                        val old = entry.state.value
                        if (old.editor === token) {
                            val retainHold = closingHistorical || old.historicalHold
                            entry.state.value = old.copy(editor = null, edited = false, historicalHold = retainHold,
                                historyFence = old.historyFence + if (retainHold && !old.historicalHold) 1L else 0L)
                            closed = true
                        }
                    }
                    if (closed) {
                        if (entry.state.value.historicalHold) return@launch
                        if (entry.state.value.dirty || entry.state.value.clear != null) entry.signals.trySend(access to 0L)
                        else refresh(entry, access)
                    }
                }
            }
        }
    }

    /** Never create editor caches from passive updates to unseen chats. */
    suspend fun receive(chat: Long, remote: RemoteTextDraft, access: DraftAccess) {
        val entry = lock.withLock {
            if (!access.current() || owner != access.owner) null else entries[chat]
        } ?: return
        var needsRead = false
        var dirty = false
        access.commit {
            val old = entry.state.value
            if (old.mode == Mode.Secret) return@commit
            val marked = old.copy(remoteSequence = old.remoteSequence + 1)
            if (old.historicalHold) {
                entry.state.value = marked.copy(suspect = true)
                return@commit
            }
            val previous = old.authoritative as? RemoteTextDraft.Plain
            val suspicious = remote is RemoteTextDraft.Plain && (
                old.suspect || old.mode == Mode.Unknown || old.mode == Mode.Unsupported ||
                    (old.authoritative != remote && (remote.text.isEmpty() ||
                        old.ownWrites.any { it.value.text == remote.text })) ||
                    (previous != null && previous != remote && remote.date > 0 && remote.date <= previous.date)
                )
            if (suspicious) {
                // A late own-write echo (including a clear), an old timestamp or
                // an Unsupported→Plain event is not permission to overwrite.
                entry.state.value = marked.copy(suspect = true)
                needsRead = true
            } else {
                entry.state.value = applyRemote(marked, remote, allowValue = true)
                dirty = entry.state.value.dirty && entry.state.value.mode == Mode.Plain
            }
        }
        if (needsRead) scope.launch { refresh(entry, access) }
        else if (dirty) entry.signals.trySend(access to debounceMs)
    }

    private fun applyRemote(old: EntryState, remote: RemoteTextDraft, allowValue: Boolean): EntryState {
        val base = old.copy(authoritative = remote, suspect = false, error = false)
        return when (remote) {
            RemoteTextDraft.Secret -> base.copy(mode = Mode.Secret, dirty = false, origin = null, clear = null)
            RemoteTextDraft.Unsupported -> base.copy(mode = Mode.Unsupported, origin = null)
            is RemoteTextDraft.Plain -> {
                // After a historical editor closes/reopens, edited can be false
                // while a dispatched write is still ambiguous. Do not lose that
                // local text to a differing remote event or read.
                if (!allowValue || old.dirty || old.edited || old.clear != null ||
                    (old.unconfirmedWrite != null && old.text.isNotEmpty() && remote.text != old.text)) base.copy(mode = Mode.Plain)
                else base.copy(mode = Mode.Plain, text = remote.text, origin = remote,
                    revision = if (old.text == remote.text) old.revision else old.revision + 1)
            }
        }
    }

    private suspend fun fetch(entry: Entry, access: DraftAccess, fence: Long): RemoteTextDraft? = try {
        withTimeout(8_000) { access.fetch(entry.chat) { entry.state.value.let { !it.historicalHold && it.historyFence == fence } } }
    } catch (_: TimeoutCancellationException) { null }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { null }

    private suspend fun refresh(entry: Entry, access: DraftAccess,cachedProofOnly: Boolean = false) = entry.refreshLock.withLock {
        // An open editor or other refresh may already have settled this entry
        // while the serial read worker waited for its per-chat lock.
        if (cachedProofOnly && !needsCachedProof(entry.state.value)) return@withLock
        var lastFence = entry.state.value.historyFence
        repeat(2) {
            if (!access.current()) return@withLock
            val before = entry.state.value
            if (before.historicalHold) return@withLock
            lastFence = before.historyFence
            val result = fetch(entry, access, before.historyFence)
            var retry = false
            access.commit {
                val old = entry.state.value
                if (old.historicalHold || old.historyFence != before.historyFence) return@commit
                if (old.remoteSequence != before.remoteSequence) {
                    retry = old.suspect || old.mode == Mode.Unknown
                } else if (result == null) {
                    entry.state.value = old.copy(error = true)
                } else {
                    val proven = if (old.inFlight == null && result is RemoteTextDraft.Plain && old.unconfirmedWrite?.value?.text == result.text)
                        old.copy(unconfirmedWrite = null) else old
                    // Only replace previously proven durable cache, never an
                    // unconfirmed/local-only nonempty text just because this
                    // background proof returned a different cloud draft.
                    val canReplaceCached = !cachedProofOnly || old.text.isEmpty() ||
                        (old.unconfirmedWrite == null && old.origin?.text == old.text) ||
                        (result is RemoteTextDraft.Plain && result.text == old.text)
                    val applied = applyRemote(proven, result, allowValue = old.revision == before.revision && canReplaceCached)
                    // An update echo may arrive before the SetDraft Ok. A fresh
                    // native read proving the exact dirty text is sufficient;
                    // avoid repeatedly pushing the same acknowledged draft.
                    entry.state.value = if (result is RemoteTextDraft.Plain && old.clear == null &&
                        old.dirty && old.revision == before.revision && old.text == result.text &&
                        (old.inFlight == null || (old.inFlight.revision == old.revision &&
                            old.inFlight.value.text == result.text)))
                        applied.copy(dirty = false, origin = result) else applied
                }
            }
            if (entry.state.value.let { it.historicalHold || it.historyFence != before.historyFence }) return@withLock
            if (!retry) {
                val state = entry.state.value
                if (state.clear != null) entry.signals.trySend(access to 0L)
                else if (state.dirty && state.mode == Mode.Plain && !state.suspect)
                    entry.signals.trySend(access to if (state.editor == null) 0L else debounceMs)
                return@withLock
            }
        }
        access.commit { entry.state.update { if (!it.historicalHold && it.historyFence == lastFence) it.copy(error = true) else it } }
    }

    private fun rememberWrite(entry: Entry, access: DraftAccess, revision: Long, value: RemoteTextDraft.Plain) {
        // Called only inside the dispatch gate, immediately before native request.
        entry.state.update { old ->
            val write = OwnWrite(revision, access.owner.epoch, access.probe, value)
            old.copy(ownWrites = (old.ownWrites + write).takeLast(8), inFlight = write, unconfirmedWrite = write)
        }
    }

    private suspend fun push(entry: Entry, access: DraftAccess, revision: Long, value: RemoteTextDraft.Plain,
        guard: () -> Boolean): Boolean = try {
        withTimeout(8_000) { access.push(entry.chat, value, guard) { rememberWrite(entry, access, revision, value) } }
    } catch (_: TimeoutCancellationException) { false }
    catch (e: CancellationException) { throw e }
    catch (_: Exception) { false }

    private suspend fun flush(entry: Entry, access: DraftAccess) {
        if (!access.current()) return
        val snapshot = entry.state.value
        if (snapshot.historicalHold) return
        if (snapshot.clear != null) {
            clearAccepted(entry, access, snapshot.clear)
            return
        }
        if (!snapshot.dirty || snapshot.mode != Mode.Plain || snapshot.suspect) return
        fun snapshotCurrent(): Boolean = access.current() && entry.state.value.let {
            it.revision == snapshot.revision && it.dirty && it.mode == Mode.Plain &&
                !it.suspect && it.remoteSequence == snapshot.remoteSequence && it.clear == null
        }
        fun dispatchCurrent() = snapshotCurrent() && entry.state.value.let { !it.historicalHold && it.historyFence == snapshot.historyFence }
        if (snapshot.text.length > 4096) {
            access.commit { if (dispatchCurrent()) entry.state.update { it.copy(error = true) } }
            return
        }
        val value = RemoteTextDraft.Plain(snapshot.text, if (snapshot.text.isEmpty()) 0 else access.nowSeconds())
        val ok = push(entry, access, snapshot.revision, value, ::dispatchCurrent)
        access.commit {
            val state = entry.state.value
            val marker = OwnWrite(snapshot.revision, access.owner.epoch, access.probe, value)
            val old = state.copy(
                inFlight = state.inFlight?.takeUnless { it == marker },
                unconfirmedWrite = state.unconfirmedWrite?.takeUnless { ok && it == marker },
            )
            entry.state.value = old
            if (ok && old.remoteSequence == snapshot.remoteSequence && !old.suspect) {
                // A write might finish after its text was explicitly sent.
                // Its exact acknowledged value can then supply the clear proof.
                val clear = old.clear
                if (clear != null && clear.sentRevision == snapshot.revision && clear.text == value.text) {
                    entry.state.value = old.copy(authoritative = value, clear = clear.copy(expected = value))
                } else if (snapshotCurrent()) {
                    entry.state.value = old.copy(authoritative = value, origin = value, dirty = false, error = false)
                }
            } else if (!ok && dispatchCurrent()) entry.state.value = old.copy(error = true)
        }
    }

    /** One serialized worker handles writes and accepted clears for this chat.
     * GetChat supplies a fresh proof, but TDLib exposes no server CAS: an external
     * update after native null dispatch cannot be prevented or recalled.
     */
    private suspend fun clearAccepted(entry: Entry, access: DraftAccess, initial: AcceptedClear) {
        var lastFence = entry.state.value.historyFence
        repeat(2) {
            val before = entry.state.value
            val intent = before.clear ?: return
            if (!access.current() || before.historicalHold || intent.sentRevision != initial.sentRevision) return
            lastFence = before.historyFence
            val result = fetch(entry, access, before.historyFence)
            var retry = false
            var proofIntent: AcceptedClear? = null
            access.commit {
                val state = entry.state.value
                if (state.historicalHold || state.historyFence != before.historyFence || state.clear != intent || state.revision != intent.clearRevision) return@commit
                val old = if (result != null && state.remoteSequence == before.remoteSequence &&
                    state.inFlight == null && result is RemoteTextDraft.Plain && state.unconfirmedWrite?.value?.text == result.text)
                    state.copy(unconfirmedWrite = null) else state
                if (old.remoteSequence != before.remoteSequence) {
                    retry = true
                } else if (result == null) {
                    entry.state.value = old.copy(error = true)
                } else if (result is RemoteTextDraft.Plain && result.text == intent.text &&
                    (intent.expected == result || old.ownWrites.any { own ->
                        own.epoch == access.owner.epoch && own.revision == intent.sentRevision && own.value == result
                    })) {
                    // Exact native read also covers a write that was dispatched
                    // before Send and echoed before its Ok, without inventing a CAS.
                    val matched = intent.copy(expected = result)
                    entry.state.value = old.copy(clear = matched, authoritative = result,
                        mode = Mode.Plain, suspect = false, error = false)
                    proofIntent = matched
                } else {
                    // Different, empty or richer cloud draft: leave it untouched
                    // and rehydrate the editor if no newer local typing occurred.
                    entry.state.value = applyRemote(old.copy(clear = null, edited = false, dirty = false,
                        origin = null), result, allowValue = true)
                }
            }
            if (entry.state.value.let { it.historicalHold || it.historyFence != before.historyFence }) return
            if (retry) return@repeat
            val matched = proofIntent ?: return
            fun snapshotCurrent(): Boolean = access.current() && entry.state.value.let {
                it.clear == matched && it.revision == matched.clearRevision && it.remoteSequence == before.remoteSequence &&
                    it.authoritative == matched.expected && it.mode == Mode.Plain && !it.suspect
            }
            fun dispatchCurrent() = snapshotCurrent() && entry.state.value.let { !it.historicalHold && it.historyFence == before.historyFence }
            val empty = RemoteTextDraft.Plain("")
            val ok = push(entry, access, matched.clearRevision, empty, ::dispatchCurrent)
            var needsFreshRead = false
            access.commit {
                val state = entry.state.value
                val marker = OwnWrite(matched.clearRevision, access.owner.epoch, access.probe, empty)
                val old = state.copy(
                    inFlight = state.inFlight?.takeUnless { it == marker },
                    unconfirmedWrite = state.unconfirmedWrite?.takeUnless { ok && it == marker },
                )
                entry.state.value = old
                if (old.clear != matched || old.revision != matched.clearRevision) return@commit
                if (ok && snapshotCurrent()) entry.state.value = old.copy(clear = null, authoritative = empty,
                    origin = empty, dirty = false, error = false)
                else if (!dispatchCurrent()) {
                    if ((old.historicalHold || old.historyFence != before.historyFence) && state.inFlight != marker) return@commit
                    // A newer authoritative event won the race. Never retry
                    // this null write; reconcile the actual current draft.
                    entry.state.value = old.copy(clear = null, edited = false, origin = null, suspect = true)
                    needsFreshRead = true
                } else entry.state.value = old.copy(error = true)
            }
            if (needsFreshRead) scope.launch { refresh(entry, access) }
            return
        }
        access.commit { entry.state.update { if (it.clear != null && !it.historicalHold && it.historyFence == lastFence) it.copy(error = true) else it } }
    }
}
