package com.beykus.beygram.kmp

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class UploadKey(val chat: Long, val message: Long)

/** Terminal updates can arrive on TDLib's receiver before send() resumes its caller. */
internal class DocumentUploads {
    private val lock = Mutex()
    private val pending = mutableMapOf<UploadKey, LocalDocument>()
    private val earlyTerminal = linkedSetOf<UploadKey>()

    suspend fun bind(key: UploadKey, file: LocalDocument) {
        val release = lock.withLock {
            if (earlyTerminal.remove(key)) true
            else { pending[key] = file; false }
        }
        if (release) runCatching { file.discardUnsubmittedCopy() }
    }

    suspend fun complete(key: UploadKey) {
        val file = lock.withLock {
            pending.remove(key) ?: run {
                earlyTerminal.add(key)
                if (earlyTerminal.size > 256) earlyTerminal.remove(earlyTerminal.first())
                null
            }
        }
        if (file != null) runCatching { file.discardUnsubmittedCopy() }
    }
}
