package com.beykus.beygram.kmp

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class AndroidTelegramMusicStorage(context: Context,accountId: String) : TelegramMusicStorage {
    private val name = if (accountId == "legacy") "telegram_music_resume_v1" else "telegram_music_resume_v1_$accountId"
    private val prefs = context.applicationContext.getSharedPreferences(name,Context.MODE_PRIVATE)
    override suspend fun read(owner: Long): String? = withContext(Dispatchers.IO) {
        require(owner > 0L)
        prefs.getString(owner.toString(),null)?.takeIf { it.length <= 32*1024 }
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
internal actual fun rememberTelegramMusicStorage(): TelegramMusicStorage? {
    val context = LocalContext.current.applicationContext
    val id = LocalAndroidAccountSlot.current.id
    return remember(context,id) { AndroidTelegramMusicStorage(context,id) }
}
