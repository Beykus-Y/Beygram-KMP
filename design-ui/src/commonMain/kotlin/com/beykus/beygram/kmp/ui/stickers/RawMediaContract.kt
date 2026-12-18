package com.beykus.beygram.kmp.ui.stickers

import androidx.compose.runtime.staticCompositionLocalOf
import com.beykus.beygram.kmp.ui.UiMediaRef
import kotlinx.coroutines.flow.Flow

/**
 * Platform-safe raw file transfer state for non-image media (.tgs, animated .webp, .mp4 video notes).
 * [privatePath] is only consumed by platform decoders/players and never exposed to external UI chrome.
 */
sealed interface RawMediaState {
    data object Unavailable : RawMediaState
    data object TooLarge : RawMediaState
    data class Downloading(val downloaded: Long, val total: Long?) : RawMediaState
    data class Ready(val bytes: ByteArray?, val privatePath: String? = null) : RawMediaState
    data object Failed : RawMediaState
}

fun interface RawMediaLoader {
    fun loadRaw(ref: UiMediaRef): Flow<RawMediaState>
}

val LocalRawMediaLoader = staticCompositionLocalOf<RawMediaLoader?> { null }
