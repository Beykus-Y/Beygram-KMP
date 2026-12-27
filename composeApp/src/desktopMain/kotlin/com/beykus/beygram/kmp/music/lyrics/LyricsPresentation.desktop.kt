package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal fun desktopLyricsPresentationStore(file: Path): LyricsPresentationStore = LyricsPresentationStore(
    read = {
        if (Files.isRegularFile(file) && Files.size(file) <= 64L) Files.readString(file).trim()
        else null
    },
    write = { value ->
        val directory = file.toAbsolutePath().parent
        Files.createDirectories(directory)
        val temp = Files.createTempFile(directory,".lyrics-style-",".tmp")
        try {
            Files.writeString(temp,value)
            try {
                Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(temp,file,StandardCopyOption.REPLACE_EXISTING)
            }
        } finally {
            Files.deleteIfExists(temp)
        }
    },
)

private val sharedPresentation by lazy {
    val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
    val base = if (appData != null) Path.of(appData,"BeyGram-KMP")
    else Path.of(System.getProperty("user.home"),".beygram-kmp")
    desktopLyricsPresentationStore(base.resolve("lyrics-style.conf"))
}

@Composable
internal actual fun rememberLyricsPresentationStore(): LyricsPresentationStore =
    remember { sharedPresentation }
