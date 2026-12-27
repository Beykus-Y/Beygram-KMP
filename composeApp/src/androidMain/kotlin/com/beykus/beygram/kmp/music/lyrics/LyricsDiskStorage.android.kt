package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import com.beykus.beygram.kmp.LocalAndroidAccountSlot
import java.io.File

private class AndroidLyricsDiskStorage(private val dir: File) : LyricsDiskStorage {

    @Synchronized
    override fun read(key: String): String? = runCatching {
        val file = File(dir, "$key.json")
        if (file.isFile) file.readText(Charsets.UTF_8) else null
    }.getOrNull()

    @Synchronized
    override fun write(key: String, value: String) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val target = File(dir, "$key.json")
            // Unique temp file per write; never delete the previous value before the new one is ready.
            val temp = File.createTempFile(".$key-", ".tmp", dir)
            try {
                temp.writeText(value, Charsets.UTF_8)
                if (temp.renameTo(target)) return@runCatching
                // Some filesystems refuse rename over an existing file: swap through a backup.
                val backup = File(dir, "$key.bak")
                if (backup.exists()) backup.delete()
                if (target.exists() && !target.renameTo(backup)) return@runCatching
                if (!temp.renameTo(target)) {
                    if (backup.exists()) backup.renameTo(target)
                } else {
                    backup.delete()
                }
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    @Synchronized
    override fun remove(key: String) {
        runCatching { File(dir, "$key.json").delete() }
    }
}

@Composable
actual fun rememberPlatformLyricsDiskStorage(): LyricsDiskStorage {
    val context = LocalContext.current.applicationContext
    val slot = LocalAndroidAccountSlot.current
    val directory = if (slot.id == "legacy" || slot.home == null) File(context.filesDir,"lyrics") else File(slot.home,"lyrics")
    return remember(directory) { AndroidLyricsDiskStorage(directory) }
}
