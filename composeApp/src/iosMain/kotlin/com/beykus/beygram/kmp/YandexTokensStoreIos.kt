package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.YandexTokens
import platform.Foundation.NSUserDefaults

private class IosYandexTokensStore : YandexTokensStore {
    private val defaults get() = NSUserDefaults.standardUserDefaults

    override fun read(): YandexTokens? {
        val access = defaults.stringForKey(KEY_ACCESS)?.takeIf { it.isNotBlank() } ?: return null
        val refresh = defaults.stringForKey(KEY_REFRESH)?.takeIf { it.isNotBlank() }
        val expiresAtMs = defaults.stringForKey(KEY_EXPIRES_AT)?.toLongOrNull() ?: 0L
        return YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAtMs)
    }

    override fun write(tokens: YandexTokens?) {
        if (tokens == null || tokens.accessToken.isBlank()) {
            defaults.removeObjectForKey(KEY_ACCESS)
            defaults.removeObjectForKey(KEY_REFRESH)
            defaults.removeObjectForKey(KEY_EXPIRES_AT)
        } else {
            defaults.setObject(tokens.accessToken, forKey = KEY_ACCESS)
            if (tokens.refreshToken.isNullOrBlank()) defaults.removeObjectForKey(KEY_REFRESH)
            else defaults.setObject(tokens.refreshToken, forKey = KEY_REFRESH)
            defaults.setObject(tokens.expiresAtMs.toString(), forKey = KEY_EXPIRES_AT)
        }
    }

    private companion object {
        const val KEY_ACCESS = "com.beykus.beygram.kmp.yandex.access_token"
        const val KEY_REFRESH = "com.beykus.beygram.kmp.yandex.refresh_token"
        const val KEY_EXPIRES_AT = "com.beykus.beygram.kmp.yandex.expires_at_ms"
    }
}

@Composable
internal actual fun rememberPlatformYandexTokensStore(): YandexTokensStore =
    remember { IosYandexTokensStore() }
