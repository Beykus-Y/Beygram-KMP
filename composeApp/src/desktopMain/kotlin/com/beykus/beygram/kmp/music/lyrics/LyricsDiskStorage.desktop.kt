package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

private class DesktopLyricsDiskStorage(private val dir: Path) : LyricsDiskStorage {
    @Synchronized
    override fun read(key: String): String? = runCatching {
        val file = dir.resolve("$key.json")
        if (Files.isRegularFile(file)) Files.readString(file) else null
    }.getOrNull()

    @Synchronized
    override fun write(key: String, value: String) {
        runCatching {
            Files.createDirectories(dir)
            val target = dir.resolve("$key.json")
            val temp = dir.resolve("$key.tmp")
            Files.writeString(temp, value)
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    @Synchronized
    override fun remove(key: String) {
        runCatching { Files.deleteIfExists(dir.resolve("$key.json")) }
    }
}

private fun defaultLyricsCacheDir(): Path {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    val base = if (appData != null) Path.of(appData, "BeyGram-KMP")
    else Path.of(System.getProperty("user.home"), ".beygram-kmp")
    return base.resolve("lyrics")
}

@Composable
actual fun rememberPlatformLyricsDiskStorage(): LyricsDiskStorage =
    remember { DesktopLyricsDiskStorage(defaultLyricsCacheDir()) }
