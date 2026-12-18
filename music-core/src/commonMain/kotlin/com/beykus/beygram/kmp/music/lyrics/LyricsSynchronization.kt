package com.beykus.beygram.kmp.music.lyrics

/**
 * Platform lock helper used by [LyricsCache] so its synchronous public API stays thread-safe
 * (up to two lyrics panels share one process-wide cache on JVM platforms).
 */
internal expect fun <T> lyricsSynchronized(lock: Any, block: () -> T): T
