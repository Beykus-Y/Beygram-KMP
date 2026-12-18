package com.beykus.beygram.kmp.ghost

import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Desktop file store next to TDLib's database directory: `<config dir>/ghost-mode.conf`.
 * For a database directory like `%APPDATA%\BeyGram-KMP\tdlib` this resolves to `%APPDATA%\BeyGram-KMP\ghost-mode.conf`.
 */
internal class DesktopGhostModeStorage(private val file: Path) : GhostModeStorage {
    override fun read(): String? {
        if (Files.notExists(file, LinkOption.NOFOLLOW_LINKS)) return null
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) throw IOException("Ghost Mode config is not a regular file")
        val size = Files.size(file)
        if (size > MAX_BYTES) throw IOException("Ghost Mode config is too large")
        return String(Files.readAllBytes(file), StandardCharsets.UTF_8)
    }

    override fun write(text: String) {
        val parent = file.toAbsolutePath().parent ?: throw IOException("Ghost Mode config has no parent directory")
        Files.createDirectories(parent)
        val temp = Files.createTempFile(parent, ".ghost-mode-", ".tmp")
        try {
            Files.write(temp, text.toByteArray(StandardCharsets.UTF_8), StandardOpenOption.TRUNCATE_EXISTING)
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private companion object {
        const val MAX_BYTES = 1024L * 1024L
    }
}

internal actual fun platformGhostModeStorage(databaseDirectory: String): GhostModeStorage {
    val dir = Path.of(databaseDirectory)
    val parent = dir.toAbsolutePath().parent ?: dir
    return DesktopGhostModeStorage(parent.resolve("ghost-mode.conf"))
}
