package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import platform.Foundation.NSUserDefaults

private class IosLyricsDiskStorage : LyricsDiskStorage {
    private val defaults get() = NSUserDefaults.standardUserDefaults

    override fun read(key: String): String? = defaults.stringForKey(PREFIX + key)

    override fun write(key: String, value: String) {
        defaults.setObject(value, forKey = PREFIX + key)
    }

    override fun remove(key: String) {
        defaults.removeObjectForKey(PREFIX + key)
    }

    private companion object {
        const val PREFIX = "com.beykus.beygram.kmp.lyrics."
    }
}

@Composable
actual fun rememberPlatformLyricsDiskStorage(): LyricsDiskStorage =
    remember { IosLyricsDiskStorage() }
