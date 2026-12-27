package com.beykus.beygram.kmp.music.lyrics.ui

import androidx.compose.runtime.Composable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LyricsPresentation { Lines, Ink }

/** Device display preference only; stores no track metadata or lyric text. */
internal class LyricsPresentationStore(read: () -> String?, private val write: (String) -> Unit) {
    private val current = MutableStateFlow(
        runCatching { read() }.getOrNull()?.let { raw ->
            LyricsPresentation.entries.firstOrNull { it.name == raw }
        } ?: LyricsPresentation.Lines,
    )
    val mode = current.asStateFlow()

    // UI owner dispatches this operation, shared across both player panels.
    fun select(next: LyricsPresentation) {
        if (next == current.value) return
        current.value = next
        // Preference failure should not make a lyric panel unusable.
        runCatching { write(next.name) }
    }
}

@Composable
internal expect fun rememberLyricsPresentationStore(): LyricsPresentationStore
