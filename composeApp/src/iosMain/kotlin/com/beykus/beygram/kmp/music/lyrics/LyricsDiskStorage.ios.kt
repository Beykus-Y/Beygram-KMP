@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage
import platform.Foundation.NSCachesDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/**
 * iOS lyrics cache in the app Caches directory (excluded from iCloud backup), not NSUserDefaults.
 * (needs iOS compile check on macOS/Xcode.)
 */
private class IosLyricsDiskStorage : LyricsDiskStorage {
    private val directory: String = run {
        val base = (NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true)
            .firstOrNull() as? String) ?: NSTemporaryDirectory()
        "$base/beygram-lyrics"
    }

    private fun path(key: String): String = "$directory/$key.json"

    override fun read(key: String): String? =
        NSString.stringWithContentsOfFile(path(key), encoding = NSUTF8StringEncoding, error = null) as String?

    override fun write(key: String, value: String) {
        val fm = NSFileManager.defaultManager
        if (!fm.fileExistsAtPath(directory)) {
            fm.createDirectoryAtPath(directory, withIntermediateDirectories = true, attributes = null, error = null)
        }
        (value as NSString).writeToFile(path(key), atomically = true, encoding = NSUTF8StringEncoding, error = null)
    }

    override fun remove(key: String) {
        val fm = NSFileManager.defaultManager
        if (fm.fileExistsAtPath(path(key))) fm.removeItemAtPath(path(key), error = null)
    }
}

@Composable
actual fun rememberPlatformLyricsDiskStorage(): LyricsDiskStorage =
    remember { IosLyricsDiskStorage() }
