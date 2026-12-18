package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import com.beykus.beygram.kmp.music.lyrics.LyricsDiskStorage

@Composable
expect fun rememberPlatformLyricsDiskStorage(): LyricsDiskStorage
