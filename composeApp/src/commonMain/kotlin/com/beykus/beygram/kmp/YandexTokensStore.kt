package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import com.beykus.beygram.kmp.music.YandexTokens

/** Local per-device store for Yandex Music OAuth tokens. Never logs or prints secrets. */
internal interface YandexTokensStore {
    fun read(): YandexTokens?
    fun write(tokens: YandexTokens?)
}

@Composable
internal expect fun rememberPlatformYandexTokensStore(): YandexTokensStore
