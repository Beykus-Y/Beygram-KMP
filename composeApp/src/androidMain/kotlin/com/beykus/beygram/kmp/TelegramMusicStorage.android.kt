package com.beykus.beygram.kmp

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class AndroidTelegramMusicStorage(context: Context, name: String = "telegram_music_resume_v1") : TelegramMusicStorage {
    private val prefs = context.applicationContext.getSharedPreferences(name,Context.MODE_PRIVATE)
    override suspend fun read(owner: Long): String? = withContext(Dispatchers.IO) {
        require(owner > 0L)
        prefs.getString(owner.toString(),null)?.also { require(it.length <= 32*1024) }
    }
    override suspend fun write(owner: Long,value: String) = withContext(Dispatchers.IO) {
        require(owner > 0L && value.length <= 32*1024)
        check(prefs.edit().putString(owner.toString(),value).commit())
    }
    override suspend fun clear(owner: Long) = withContext(Dispatchers.IO) {
        require(owner > 0L)
        check(prefs.edit().remove(owner.toString()).commit())
    }
}

@Composable
internal actual fun rememberTelegramMusicStorage(): TelegramMusicStorage? =
    LocalContext.current.applicationContext.let { context -> remember(context) { AndroidTelegramMusicStorage(context) } }

@Composable
internal actual fun rememberTelegramRecentStorage(): TelegramMusicStorage? =
    LocalContext.current.applicationContext.let { context -> remember(context) { AndroidTelegramMusicStorage(context, "telegram_music_recent_v1") } }
