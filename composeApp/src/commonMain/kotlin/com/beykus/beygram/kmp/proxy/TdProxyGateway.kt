package com.beykus.beygram.kmp.proxy

import io.xbot.tdlib.api.AddProxy
import io.xbot.tdlib.api.AddedProxies
import io.xbot.tdlib.api.AddedProxy
import io.xbot.tdlib.api.DisableProxy
import io.xbot.tdlib.api.EditProxy
import io.xbot.tdlib.api.EnableProxy
import io.xbot.tdlib.api.GetProxies
import io.xbot.tdlib.api.PingProxy
import io.xbot.tdlib.api.Proxy
import io.xbot.tdlib.api.ProxyType
import io.xbot.tdlib.api.ProxyTypeHttp
import io.xbot.tdlib.api.ProxyTypeMtproto
import io.xbot.tdlib.api.ProxyTypeSocks5
import io.xbot.tdlib.api.RemoveProxy
import io.xbot.tdlib.api.Seconds
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.client.TdClient

internal const val PROXY_COMMENT_USER = "BeyGram"
internal const val PROXY_COMMENT_MIHOMO = "BeyGram KMP Mihomo"

/**
 * TDLib adapter for proxy management. Keeps all wrapper details in one place;
 * the UI talks only to [ProxyGateway].
 */
class TdProxyGateway internal constructor(
    private val send: suspend (TdFunction<out TdObject>) -> TdObject,
) : ProxyGateway {
    constructor(td: TdClient) : this({ request -> td.send(request) })

    override suspend fun listProxies(): List<ProxyServer> =
        (send(GetProxies) as AddedProxies).proxies.orEmpty().mapNotNull { it.toModel() }

    override suspend fun addProxy(proxy: ProxyServer, enable: Boolean): Int {
        val added = send(AddProxy(proxy.toTdProxy(), enable, proxy.comment.ifBlank { PROXY_COMMENT_USER })) as AddedProxy
        return added.id
    }

    override suspend fun editProxy(id: Int, proxy: ProxyServer, enable: Boolean) {
        send(EditProxy(id, proxy.toTdProxy(), enable, proxy.comment.ifBlank { PROXY_COMMENT_USER }))
    }

    override suspend fun enableProxy(id: Int) {
        send(EnableProxy(id))
    }

    override suspend fun disableProxy() {
        send(DisableProxy)
    }

    override suspend fun removeProxy(id: Int) {
        send(RemoveProxy(id))
    }

    override suspend fun pingProxy(proxy: ProxyServer): Long {
        val result = send(PingProxy(proxy.toTdProxy())) as Seconds
        return (result.seconds * 1000.0).toLong().coerceAtLeast(0L)
    }

    private fun AddedProxy.toModel(): ProxyServer? {
        val type = when (val tdType = proxy.type) {
            is ProxyTypeMtproto -> tdType.secret
            is ProxyTypeSocks5 -> tdType.username to tdType.password
            is ProxyTypeHttp -> tdType.username to tdType.password
            else -> return null
        }
        val kind = when (proxy.type) {
            is ProxyTypeMtproto -> ProxyKind.Mtproto
            is ProxyTypeSocks5 -> ProxyKind.Socks5
            is ProxyTypeHttp -> ProxyKind.Http
            else -> return null
        }
        return ProxyServer(
            id = id,
            kind = kind,
            server = proxy.server,
            port = proxy.port,
            username = (type as? Pair<*, *>)?.first as? String ?: "",
            password = (type as? Pair<*, *>)?.second as? String ?: "",
            secret = type as? String ?: "",
            httpOnly = (proxy.type as? ProxyTypeHttp)?.httpOnly ?: false,
            comment = comment,
            enabled = isEnabled,
            lastUsedDate = lastUsedDate,
        )
    }

    private fun ProxyServer.toTdProxy(): Proxy {
        val host = server.trim()
        require(host.isNotEmpty()) { "Сервер прокси не указан" }
        require(port in 1..65_535) { "Порт прокси вне допустимого диапазона" }
        val type: ProxyType = when (kind) {
            ProxyKind.Mtproto -> {
                require(secret.isNotBlank()) { "Секрет MTProto не указан" }
                ProxyTypeMtproto(secret.trim())
            }
            ProxyKind.Socks5 -> ProxyTypeSocks5(username.trim(), password)
            ProxyKind.Http -> ProxyTypeHttp(username.trim(), password, httpOnly)
        }
        return Proxy(host, port, type)
    }
}
