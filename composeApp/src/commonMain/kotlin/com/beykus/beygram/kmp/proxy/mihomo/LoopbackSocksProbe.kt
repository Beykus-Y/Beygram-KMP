package com.beykus.beygram.kmp.proxy.mihomo

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket

/** Tells our loopback SOCKS listener apart from another process on the same port (JVM/Android). */
internal object LoopbackSocksProbe {
    enum class Result { OWN_LISTENER, FOREIGN_LISTENER }

    /** Throws IOException when nothing answers yet, so the caller can retry. */
    fun check(host: String, port: Int, username: String, password: String, connectTimeoutMillis: Int = 300, readTimeoutMillis: Int = 1000): Result {
        val user = username.encodeToByteArray()
        val pass = password.encodeToByteArray()
        require(user.size in 1..255 && pass.size in 1..255) { "SOCKS5 credentials must be 1..255 bytes" }
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), connectTimeoutMillis)
            socket.soTimeout = readTimeoutMillis
            val output = socket.getOutputStream()
            val input = socket.getInputStream()
            output.write(byteArrayOf(SOCKS_VERSION, 2, METHOD_NO_AUTH, METHOD_USER_PASSWORD))
            output.flush()
            val method = input.readExactly(2)
            if (method[0] != SOCKS_VERSION || method[1] != METHOD_USER_PASSWORD) return Result.FOREIGN_LISTENER
            output.write(byteArrayOf(AUTH_VERSION, user.size.toByte(), *user, pass.size.toByte(), *pass))
            output.flush()
            val status = input.readExactly(2)
            return if (status[0] == AUTH_VERSION && status[1] == AUTH_SUCCESS) Result.OWN_LISTENER else Result.FOREIGN_LISTENER
        }
    }

    private fun InputStream.readExactly(count: Int): ByteArray {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val chunk = read(buffer, read, count - read)
            if (chunk < 0) throw IOException("SOCKS listener closed the connection")
            read += chunk
        }
        return buffer
    }

    private const val SOCKS_VERSION: Byte = 5
    private const val METHOD_NO_AUTH: Byte = 0
    private const val METHOD_USER_PASSWORD: Byte = 2
    private const val AUTH_VERSION: Byte = 1
    private const val AUTH_SUCCESS: Byte = 0
}
