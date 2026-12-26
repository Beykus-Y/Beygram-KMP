package com.beykus.beygram.kmp.music.lyrics

internal actual fun <T> lyricsSynchronized(lock: Any, block: () -> T): T = synchronized(lock, block)
