package com.beykus.beygram.kmp.proxy

/** TDLib proxy types supported by the proxy screen. */
enum class ProxyKind { Mtproto, Socks5, Http }

/** One proxy entry as stored by TDLib (GetProxies / AddedProxy). */
data class ProxyServer(
    val id: Int = 0,
    val kind: ProxyKind,
    val server: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    val secret: String = "",
    val httpOnly: Boolean = false,
    val comment: String = "",
    val enabled: Boolean = false,
    val lastUsedDate: Int = 0,
)

/** TDLib proxy management: GetProxies, AddProxy, EditProxy, EnableProxy, DisableProxy, RemoveProxy, PingProxy. */
interface ProxyGateway {
    suspend fun listProxies(): List<ProxyServer>
    suspend fun addProxy(proxy: ProxyServer, enable: Boolean = false): Int
    suspend fun editProxy(id: Int, proxy: ProxyServer, enable: Boolean = false)
    suspend fun enableProxy(id: Int)
    suspend fun disableProxy()
    suspend fun removeProxy(id: Int)
    /** Returns round-trip time through TDLib PingProxy in milliseconds. */
    suspend fun pingProxy(proxy: ProxyServer): Long
}
