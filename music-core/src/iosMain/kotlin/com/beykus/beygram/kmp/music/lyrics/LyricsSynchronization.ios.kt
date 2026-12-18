package com.beykus.beygram.kmp.music.lyrics

// Kotlin/Native panels call this from the main dispatcher; a no-op keeps the shared API.
// (needs iOS compile check if concurrent workers are ever added.)
internal actual fun <T> lyricsSynchronized(lock: Any, block: () -> T): T = block()
