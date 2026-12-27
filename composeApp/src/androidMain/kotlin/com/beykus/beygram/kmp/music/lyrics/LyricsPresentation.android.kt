package com.beykus.beygram.kmp.music.lyrics.ui

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private var sharedPresentation: LyricsPresentationStore? = null

@Composable
internal actual fun rememberLyricsPresentationStore(): LyricsPresentationStore {
    val context = LocalContext.current.applicationContext
    return remember(context) {
        sharedPresentation ?: context.getSharedPreferences("beygram_lyrics_style",Context.MODE_PRIVATE).let { prefs ->
            LyricsPresentationStore(
                read = { prefs.getString("presentation",null) },
                write = { prefs.edit().putString("presentation",it).apply() },
            ).also { sharedPresentation = it }
        }
    }
}
