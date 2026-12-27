package com.beykus.beygram.kmp

// No checked Telegram music file capability on iOS yet.
internal actual fun telegramEmbeddedArtworkSource(
    root: String, preparedRef: String, byteLimit: Int, allowed: () -> Boolean,
): LocalTrackArtworkSource? = null
