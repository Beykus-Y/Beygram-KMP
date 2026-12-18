package com.beykus.beygram.kmp.music.lyrics.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import java.io.File

private class AndroidLyricsDiskStorage(context: Context) : LyricsDiskStorage {
    private val dir = File(context.applicationContext.filesDir, "lyrics")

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
            val temp = File(dir, "$key.tmp")
            temp.writeText(value, Charsets.UTF_8)
            if (target.exists()) target.delete()
            temp.renameTo(target)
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
    return remember(context) { AndroidLyricsDiskStorage(context) }
}
