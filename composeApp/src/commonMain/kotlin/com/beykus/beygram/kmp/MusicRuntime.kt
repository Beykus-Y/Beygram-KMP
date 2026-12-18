package com.beykus.beygram.kmp

import androidx.compose.runtime.staticCompositionLocalOf
import com.beykus.beygram.kmp.music.MusicTransport

/**
 * App-lifetime HTTP runtime for the music catalog. [transport] is created once when the music
 * workspace attaches (in `MusicFrame`) and stays alive while the session lives, so switching back
 * to chats or changing catalog tabs never closes the engine under a running queue or reconnect.
 */
internal class MusicRuntime(
    val transport: MusicTransport? = newMusicHttpEngine()?.let(::MusicTransport),
) {
    private var closed = false

    val isClosed: Boolean get() = closed

    fun close() {
        if (closed) return
        closed = true
        transport?.close()
    }
}

internal val LocalMusicRuntime = staticCompositionLocalOf<MusicRuntime?> { null }
