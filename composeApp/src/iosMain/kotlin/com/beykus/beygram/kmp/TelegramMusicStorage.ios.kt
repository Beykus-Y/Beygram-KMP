package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable

/** Apple host playback/restoration is not part of this bounded Android/Desktop slice. */
@Composable
internal actual fun rememberTelegramMusicStorage(): TelegramMusicStorage? = null

@Composable
internal actual fun rememberTelegramRecentStorage(): TelegramRecentStorage? = null

@Composable
internal actual fun rememberTelegramPlaylistStorage(): TelegramRecentStorage? = null
