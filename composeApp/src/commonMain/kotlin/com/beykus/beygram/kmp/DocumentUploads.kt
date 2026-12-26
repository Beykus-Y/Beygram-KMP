package com.beykus.beygram.kmp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class UploadKey(val chat: Long, val message: Long)

/** Terminal updates can arrive on TDLib's receiver before send() resumes its caller. */
internal class DocumentUploads {
    private val lock = Mutex()
    private val pending = mutableMapOf<UploadKey, LocalDocument>()
    private val earlyTerminal = linkedSetOf<UploadKey>()
    private val inFlightSubmissions = mutableMapOf<Long, Int>()

    /** Marks a document send as in flight for [chat] so terminal updates for other messages do not pollute state. */
    suspend fun beginSubmission(chat: Long) {
        lock.withLock {
            inFlightSubmissions[chat] = (inFlightSubmissions[chat] ?: 0) + 1
        }
    }

    suspend fun endSubmission(chat: Long) {
        lock.withLock {
            val count = inFlightSubmissions[chat] ?: 0
            if (count <= 1) inFlightSubmissions.remove(chat) else inFlightSubmissions[chat] = count - 1
        }
    }

    suspend fun bind(key: UploadKey, file: LocalDocument) {
        val release = lock.withLock {
            if (earlyTerminal.remove(key)) true
            else { pending[key] = file; false }
        }
        if (release) discardQuietly(file)
    }

    suspend fun complete(key: UploadKey) = completeInternal(key, requireInFlight = false)

    /**
     * Terminal update for an arbitrary outgoing message. Terminal updates for ordinary text/voice messages arrive
     * for every send, so an early terminal marker is only remembered while a document submission for that chat can
     * still race with [bind]; unrelated messages never evict real early document terminals.
     */
    suspend fun completeMessage(key: UploadKey) = completeInternal(key, requireInFlight = true)

    private suspend fun completeInternal(key: UploadKey, requireInFlight: Boolean) {
        val file = lock.withLock {
            pending.remove(key) ?: run {
                if (requireInFlight && (inFlightSubmissions[key.chat] ?: 0) <= 0) return@withLock null
                earlyTerminal.add(key)
                if (earlyTerminal.size > MAX_EARLY_TERMINALS) earlyTerminal.remove(earlyTerminal.first())
                null
            }
        }
        if (file != null) discardQuietly(file)
    }

    /** Deletion only completes an already-bound upload; it never records an early terminal marker. */
    suspend fun completeIfBound(key: UploadKey) {
        val file = lock.withLock { pending.remove(key) }
        if (file != null) discardQuietly(file)
    }

    /** Account change: drops every tracked upload and discards unsubmitted local copies. */
    suspend fun reset() {
        val files = lock.withLock {
            val copy = pending.values.toList()
            pending.clear()
            earlyTerminal.clear()
            inFlightSubmissions.clear()
            copy
        }
        files.forEach(::discardQuietly)
    }

    private fun discardQuietly(file: LocalDocument) {
        try { file.discardUnsubmittedCopy() } catch (_: Exception) {}
    }

    private companion object {
        const val MAX_EARLY_TERMINALS = 256
    }
}
