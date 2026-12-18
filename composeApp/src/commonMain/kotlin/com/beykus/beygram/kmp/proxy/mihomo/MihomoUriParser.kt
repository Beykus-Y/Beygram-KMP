package com.beykus.beygram.kmp.proxy.mihomo

/**
 * Converts common proxy URI formats to Mihomo proxy maps.
 * Supported schemes: ss, ssr (basic), vmess, vless, trojan, hysteria2/hy2, tuic.
 */
internal object MihomoUriParser {
    private val SCHEMES = setOf("vless", "vmess", "ss", "trojan", "hysteria2", "hy2", "tuic")
    private val TRANSPORTS = setOf("tcp", "raw", "ws", "http", "h2", "grpc", "xhttp")

    fun looksLikeUriList(text: String): Boolean = text.lineSequence()
        .map { it.trim() }
        .any { line -> line.isNotEmpty() && !line.startsWith("#") && line.substringBefore("://", "").lowercase() in SCHEMES }

    fun parseList(text: String): List<Map<String, Any?>> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val result = mutableListOf<Map<String, Any?>>()
        for (line in lines) {
            val parsed = runCatching { parse(line) }.getOrNull()
            if (parsed != null) result += parsed
        }
        return result
    }

    fun parse(line: String): Map<String, Any?>? {
        if (line.startsWith("vmess://", ignoreCase = true)) return parseVmess(line)
        val schemeEnd = line.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = line.substring(0, schemeEnd).lowercase()
        val body = line.substring(schemeEnd + 3)
        val withoutFragment = body.substringBefore('#')
        val fragment = body.substringAfter('#', "").let { if ('#' in body) MihomoBase64.decodeUriPart(it) else "" }
        val beforeQuery = withoutFragment.substringBefore('?')
        val query = withoutFragment.substringAfter('?', "").takeIf { '?' in withoutFragment }.orEmpty()
        val params = parseQuery(query)
        val authority = beforeQuery.substringBefore('/')
        val path = if ('/' in beforeQuery) "/" + beforeQuery.substringAfter('/') else ""
        val at = authority.lastIndexOf('@')
        val userInfo = if (at >= 0) authority.substring(0, at) else ""
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        val host: String
        val portText: String
        if (hostPort.startsWith("[")) {
            val end = hostPort.indexOf(']')
            if (end < 0) return null
            host = hostPort.substring(1, end)
            portText = hostPort.substring(end + 1).removePrefix(":")
        } else {
            val colon = hostPort.lastIndexOf(':')
            if (colon <= 0) return null
            host = hostPort.substring(0, colon)
            portText = hostPort.substring(colon + 1)
        }
        val port = portText.toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
        if (host.isBlank()) return null
        val name = fragment.ifBlank { "$scheme-$host-$port" }.take(96)
        val proxy = linkedMapOf<String, Any?>("name" to name, "server" to host, "port" to port)
        when (scheme) {
            "ss" -> {
                proxy["type"] = "ss"
                if (userInfo.isBlank()) return null
                val decoded = MihomoBase64.decodeUriPart(userInfo)
                val methodPassword = if (":" in decoded) decoded else MihomoBase64.decodeText(decoded) ?: return null
                val split = methodPassword.indexOf(':')
                if (split <= 0 || split == methodPassword.lastIndex) return null
                proxy["cipher"] = methodPassword.substring(0, split)
                proxy["password"] = methodPassword.substring(split + 1)
                params["plugin"]?.let { proxy["plugin"] = it }
            }
            "trojan" -> {
                proxy["type"] = "trojan"
                val password = MihomoBase64.decodeUriPart(userInfo).takeIf { it.isNotBlank() } ?: return null
                proxy["password"] = password
                addTls(proxy, params, host)
                addTransport(proxy, params, path)
            }
            "vless" -> {
                proxy["type"] = "vless"
                val uuid = MihomoBase64.decodeUriPart(userInfo).takeIf { it.isNotBlank() } ?: return null
                proxy["uuid"] = uuid
                addTransport(proxy, params, path)
                addTls(proxy, params, host)
                params["flow"]?.let { proxy["flow"] = it }
                params["encryption"]?.let { proxy["encryption"] = it }
                params["udp"]?.let { if (it.equals("true", true) || it == "1") proxy["udp"] = true }
                (params["packetEncoding"] ?: params["packet-encoding"])?.let { proxy["packet-encoding"] = it }
                (params["fp"] ?: params["fingerprint"])?.let { proxy["client-fingerprint"] = it }
                (params["allowInsecure"] ?: params["insecure"])?.let {
                    if (it.equals("true", true) || it == "1") proxy["skip-cert-verify"] = true
                }
            }
            "hysteria2", "hy2" -> {
                proxy["type"] = "hysteria2"
                val user = MihomoBase64.decodeUriPart(userInfo)
                val password = user.substringAfter(':', user).takeIf { it.isNotBlank() } ?: return null
                proxy["password"] = password
                addTls(proxy, params, host)
                params["obfs"]?.let { proxy["obfs"] = it }
                params["obfs-password"]?.let { proxy["obfs-password"] = it }
                params["sni"]?.let { proxy["sni"] = it }
            }
            "tuic" -> {
                proxy["type"] = "tuic"
                val credentials = MihomoBase64.decodeUriPart(userInfo).split(':', limit = 2)
                if (credentials.size != 2) return null
                proxy["uuid"] = credentials[0]
                proxy["password"] = credentials[1]
                addTls(proxy, params, host)
                params["congestion_control"]?.let { proxy["congestion-controller"] = it }
                params["alpn"]?.let { proxy["alpn"] = it.split(',').map(String::trim) }
            }
            else -> return null
        }
        return proxy
    }

    private fun parseVmess(line: String): Map<String, Any?>? {
        val payload = line.substringAfter("vmess://").substringBefore('#')
        val jsonText = MihomoBase64.decodeText(payload) ?: return null
        val json = MiniJson.obj(runCatching { MiniJson.parse(jsonText) }.getOrNull()) ?: return null
        val host = MiniJson.string(json["add"])?.takeIf { it.isNotBlank() } ?: return null
        val port = MiniJson.string(json["port"])?.toIntOrNull() ?: MiniJson.number(json["port"])?.toInt()
        if (port == null || port !in 1..65_535) return null
        val uuid = MiniJson.string(json["id"])?.takeIf { it.isNotBlank() } ?: return null
        val name = MiniJson.string(json["ps"])?.ifBlank { "vmess-$host-$port" }?.take(96) ?: "vmess-$host-$port"
        val aid = MiniJson.string(json["aid"])?.toIntOrNull() ?: MiniJson.number(json["aid"])?.toInt() ?: 0
        val proxy = linkedMapOf<String, Any?>(
            "name" to name, "type" to "vmess", "server" to host, "port" to port, "uuid" to uuid,
            "alterId" to aid, "cipher" to "auto",
        )
        val tls = MiniJson.string(json["tls"])?.equals("tls", true) == true
        if (tls) {
            proxy["tls"] = true
            proxy["servername"] = MiniJson.string(json["sni"])?.takeIf { it.isNotBlank() }
                ?: MiniJson.string(json["host"])?.takeIf { it.isNotBlank() } ?: host
            MiniJson.string(json["alpn"])?.takeIf { it.isNotBlank() }?.let { proxy["alpn"] = it.split(',') }
        }
        when (MiniJson.string(json["net"])?.lowercase()) {
            "ws" -> proxy["ws-opts"] = linkedMapOf(
                "path" to (MiniJson.string(json["path"]) ?: "/"),
                "headers" to linkedMapOf("Host" to (MiniJson.string(json["host"]) ?: "")),
            )
            "grpc" -> proxy["grpc-opts"] = linkedMapOf("grpc-service-name" to (MiniJson.string(json["path"]) ?: ""))
            "tcp", "", null -> Unit
            else -> return null
        }
        return proxy
    }

    private fun addTls(proxy: MutableMap<String, Any?>, params: Map<String, String>, host: String) {
        val security = params["security"]?.lowercase()
        val tls = security == "tls" || security == "reality" ||
            params["tls"]?.equals("true", true) == true || params["tls"] == "1"
        if (tls) {
            proxy["tls"] = true
            proxy["servername"] = params["sni"] ?: params["serverName"] ?: params["peer"] ?: host
            params["alpn"]?.let { proxy["alpn"] = it.split(',').map(String::trim) }
            if (security == "reality") {
                val reality = linkedMapOf<String, Any?>()
                (params["pbk"] ?: params["publicKey"])?.let { reality["public-key"] = it }
                (params["sid"] ?: params["shortId"])?.let { reality["short-id"] = it }
                proxy["reality-opts"] = reality
                (params["fp"] ?: params["fingerprint"])?.let { proxy["client-fingerprint"] = it }
            }
        }
    }

    private fun addTransport(proxy: MutableMap<String, Any?>, params: Map<String, String>, path: String) {
        val network = (params["type"] ?: params["network"] ?: "tcp").lowercase()
        val normalized = network.takeIf { it in setOf("ws", "http", "h2", "grpc", "xhttp") } ?: "tcp"
        proxy["network"] = normalized
        when (normalized) {
            "ws" -> {
                val ws = linkedMapOf<String, Any?>("path" to (params["path"] ?: path.ifBlank { "/" }))
                params["host"]?.let { ws["headers"] = linkedMapOf("Host" to it) }
                proxy["ws-opts"] = ws
            }
            "grpc" -> proxy["grpc-opts"] = linkedMapOf(
                "grpc-service-name" to (params["serviceName"] ?: params["service_name"] ?: params["path"] ?: ""),
            )
            "http" -> {
                val http = linkedMapOf<String, Any?>("path" to listOf(params["path"] ?: "/"))
                params["host"]?.let { http["headers"] = linkedMapOf("Host" to listOf(it)) }
                proxy["http-opts"] = http
            }
            "h2" -> {
                val h2 = linkedMapOf<String, Any?>("path" to (params["path"] ?: "/"))
                params["host"]?.let { h2["host"] = it.split(',').map(String::trim).filter(String::isNotEmpty) }
                proxy["h2-opts"] = h2
            }
            "xhttp" -> {
                val xhttp = linkedMapOf<String, Any?>(
                    "path" to (params["path"] ?: "/"),
                    "mode" to (params["mode"] ?: "auto"),
                )
                params["host"]?.let { xhttp["host"] = it }
                proxy["xhttp-opts"] = xhttp
            }
            else -> Unit
        }
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        return query.split('&').mapNotNull { item ->
            if (item.isBlank()) null
            else MihomoBase64.decodeUriPart(item.substringBefore('=')) to MihomoBase64.decodeUriPart(item.substringAfter('=', ""))
        }.toMap()
    }
}
