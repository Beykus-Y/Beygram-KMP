package com.beykus.beygram.kmp.proxy.mihomo

internal enum class LoopbackProbeResult { OWN_LISTENER, FOREIGN_LISTENER }

/**
 * Tells our loopback SOCKS listener apart from another process on the same port.
 * JVM/Android implementations use real sockets; iOS has no mihomo core and reports a foreign listener
 * without touching any platform socket API.
 */
internal expect object LoopbackSocksProbe {
    /** Throws an exception when nothing answers yet, so the caller can retry. */
    fun check(
        host: String,
        port: Int,
        username: String,
        password: String,
        connectTimeoutMillis: Int = 300,
        readTimeoutMillis: Int = 1000,
    ): LoopbackProbeResult
}
