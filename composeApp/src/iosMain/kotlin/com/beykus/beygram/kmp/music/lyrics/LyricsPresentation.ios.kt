package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.Foundation.NSUserDefaults

private const val KEY = "beygram.lyrics.presentation"
private val sharedPresentation by lazy {
    val defaults = NSUserDefaults.standardUserDefaults
    LyricsPresentationStore(
        read = { defaults.stringForKey(KEY) },
        write = { defaults.setObject(it,forKey = KEY) },
    )
}

@Composable
internal actual fun rememberLyricsPresentationStore(): LyricsPresentationStore =
    remember { sharedPresentation }
