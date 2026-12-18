package com.beykus.beygram.kmp.proxy.mihomo

/**
 * iOS has no mihomo core and no JVM socket API in commonMain. This safe stub keeps the KMP
 * framework compiling without importing any JVM/networking types.
 */
internal actual object LoopbackSocksProbe {
    actual fun check(
        host: String,
        port: Int,
        username: String,
        password: String,
        connectTimeoutMillis: Int,
        readTimeoutMillis: Int,
    ): LoopbackProbeResult = LoopbackProbeResult.FOREIGN_LISTENER
}
