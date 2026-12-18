package com.beykus.beygram.kmp.proxy

import com.beykus.beygram.kmp.proxy.mihomo.MihomoBase64

/** Parses Telegram proxy links (tg://proxy, tg://socks, t.me/proxy, t.me/socks). */
object ProxyLinkParser {
    fun parse(raw: String): ProxyServer? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val lower = text.lowercase()
        val isMtproto = lower.startsWith("tg://proxy?") || lower.startsWith("https://t.me/proxy?") ||
            lower.startsWith("http://t.me/proxy?")
        val isSocks = lower.startsWith("tg://socks?") || lower.startsWith("https://t.me/socks?") ||
            lower.startsWith("http://t.me/socks?")
        if (!isMtproto && !isSocks) return null
        val query = text.substringAfter("?", "").substringBefore('#')
        if (query.isEmpty()) return null
        val params = query.split("&").mapNotNull { item ->
            if (item.isBlank()) null else {
                val key = decode(item.substringBefore("=")).lowercase()
                val value = decode(item.substringAfter("=", ""))
                key to value
            }
        }.toMap()
        val server = params["server"]?.trim().orEmpty()
        val port = params["port"]?.trim()?.toIntOrNull() ?: return null
        if (server.isEmpty() || port !in 1..65_535) return null
        return if (isMtproto) {
            val secret = params["secret"]?.trim().orEmpty()
            if (secret.isEmpty()) null
            else ProxyServer(kind = ProxyKind.Mtproto, server = server, port = port, secret = secret)
        } else {
            ProxyServer(
                kind = ProxyKind.Socks5,
                server = server,
                port = port,
                username = params["user"]?.trim().orEmpty(),
                password = params["pass"].orEmpty(),
            )
        }
    }

    private fun decode(value: String): String = MihomoBase64.decodeUriPart(value)
}
