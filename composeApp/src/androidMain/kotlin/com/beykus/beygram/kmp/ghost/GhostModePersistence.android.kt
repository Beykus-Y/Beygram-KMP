package com.beykus.beygram.kmp.ghost

import java.io.File
import java.io.IOException

internal class AndroidGhostModeStorage(private val file: File) : GhostModeStorage {
    override fun read(): String? {
        if (!file.exists()) return null
        if (!file.isFile) throw IOException("Ghost Mode config is not a regular file")
        if (file.length() > MAX_BYTES) throw IOException("Ghost Mode config is too large")
        return file.readText(Charsets.UTF_8)
    }

    override fun write(text: String) {
        val parent = file.parentFile ?: throw IOException("Ghost Mode config has no parent directory")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("Cannot create Ghost Mode config directory")
        val temp = File.createTempFile(".ghost-mode-", ".tmp", parent)
        try {
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                temp.delete()
            }
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    private companion object {
        const val MAX_BYTES = 1024L * 1024L
    }
}

internal actual fun platformGhostModeStorage(databaseDirectory: String): GhostModeStorage {
    val dir = File(databaseDirectory).absoluteFile
    val parent = dir.parentFile ?: dir
    return AndroidGhostModeStorage(File(parent, "ghost-mode.conf"))
}
