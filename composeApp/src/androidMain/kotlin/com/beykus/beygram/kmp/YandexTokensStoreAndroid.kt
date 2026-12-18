package com.beykus.beygram.kmp

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.beykus.beygram.kmp.music.YandexTokens

private class AndroidYandexTokensStore(context: Context) : YandexTokensStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun read(): YandexTokens? {
        val access = prefs.getString(KEY_ACCESS, null)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = prefs.getString(KEY_REFRESH, null)?.takeIf { it.isNotBlank() }
        val expiresAtMs = prefs.getLong(KEY_EXPIRES_AT, 0L)
        return YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAtMs)
    }

    override fun write(tokens: YandexTokens?) {
        val editor = prefs.edit()
        if (tokens == null || tokens.accessToken.isBlank()) {
            editor.remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES_AT)
        } else {
            editor.putString(KEY_ACCESS, tokens.accessToken)
            if (tokens.refreshToken.isNullOrBlank()) editor.remove(KEY_REFRESH)
            else editor.putString(KEY_REFRESH, tokens.refreshToken)
            editor.putLong(KEY_EXPIRES_AT, tokens.expiresAtMs)
        }
        editor.apply()
    }

    private companion object {
        const val PREFS_NAME = "beygram_kmp_yandex_tokens"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES_AT = "expires_at_ms"
    }
}

@Composable
internal actual fun rememberPlatformYandexTokensStore(): YandexTokensStore {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidYandexTokensStore(context) }
}
