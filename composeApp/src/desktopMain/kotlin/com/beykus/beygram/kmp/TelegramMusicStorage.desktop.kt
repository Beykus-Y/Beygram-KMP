package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.PosixFilePermissions

/** Dedicated private local directory. Atomic replacement or keep the previous record; no unsafe fallback. */
internal class DesktopTelegramMusicStorage(private val dir: Path) : TelegramMusicStorage {
    private val ownerOnly = PosixFilePermissions.fromString("rw-------")
    private fun path(owner: Long): Path {
        require(owner > 0L)
        return dir.resolve("$owner.json")
    }

    private fun checkedDirectory(): Boolean {
        if (!Files.exists(dir,NOFOLLOW_LINKS)) return false
        require(Files.isDirectory(dir,NOFOLLOW_LINKS))
        return true
    }

    override suspend fun read(owner: Long): String? = withContext(Dispatchers.IO) {
        val file = path(owner)
        if (!checkedDirectory() || !Files.exists(file,NOFOLLOW_LINKS)) return@withContext null
        require(Files.isRegularFile(file,NOFOLLOW_LINKS))
        if (Files.getFileStore(dir).supportsFileAttributeView("posix"))
            require(Files.getPosixFilePermissions(file,NOFOLLOW_LINKS).all { it in ownerOnly })
        Files.newInputStream(file,READ,NOFOLLOW_LINKS).use { stream ->
            val bytes = stream.readNBytes(32*1024+1)
            require(bytes.size <= 32*1024)
            bytes.toString(Charsets.UTF_8)
        }
    }

    override suspend fun write(owner: Long,value: String) = withContext(Dispatchers.IO) {
        val file = path(owner)
        val bytes = value.toByteArray(Charsets.UTF_8)
        require(bytes.size <= 32*1024)
        Files.createDirectories(dir)
        require(checkedDirectory())
        val posix = Files.getFileStore(dir).supportsFileAttributeView("posix")
        if (posix) Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("rwx------"))
        val temp = if (posix) Files.createTempFile(dir,".$owner-",".tmp",PosixFilePermissions.asFileAttribute(ownerOnly))
                   else Files.createTempFile(dir,".$owner-",".tmp")
        try {
            java.nio.channels.FileChannel.open(temp,WRITE,TRUNCATE_EXISTING,NOFOLLOW_LINKS).use { channel ->
                val buffer = java.nio.ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) channel.write(buffer)
                channel.force(true)
            }
            Files.move(temp,file,ATOMIC_MOVE,REPLACE_EXISTING)
        } finally { Files.deleteIfExists(temp) }
        Unit
    }

    override suspend fun clear(owner: Long) = withContext(Dispatchers.IO) {
        val file = path(owner)
        if (checkedDirectory() && Files.isRegularFile(file,NOFOLLOW_LINKS)) Files.deleteIfExists(file)
        Unit
    }
}

@Composable
internal actual fun rememberTelegramMusicStorage(): TelegramMusicStorage? = remember {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    val root = if (appData != null) Path.of(appData,"BeyGram-KMP")
        else Path.of(System.getProperty("user.home"),".beygram-kmp")
    DesktopTelegramMusicStorage(root.resolve("telegram-music-resume-v1"))
}

@Composable
internal actual fun rememberTelegramRecentStorage(): TelegramMusicStorage? = remember {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    val root = if (appData != null) Path.of(appData,"BeyGram-KMP")
        else Path.of(System.getProperty("user.home"),".beygram-kmp")
    DesktopTelegramMusicStorage(root.resolve("telegram-music-recent-v1"))
}
