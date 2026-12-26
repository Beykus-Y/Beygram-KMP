package com.beykus.beygram.kmp.proxy.mihomo

/**
 * Converts common proxy URI formats to Mihomo proxy maps.
 * Supported schemes: ss (SIP002 and legacy base64), vmess, vless, trojan, hysteria2/hy2, tuic.
 */
internal object MihomoUriParser {
    private val SCHEMES = setOf("vless", "vmess", "ss", "trojan", "hysteria2", "hy2", "tuic")
    private const val MAX_NAME_CODE_POINTS = 96

    fun looksLikeUriList(text: String): Boolean = text.lineSequence()
        .map { it.trim() }
        .any { line -> line.isNotEmpty() && !line.startsWith("#") && line.substringBefore("://", "").lowercase() in SCHEMES }

    fun parseList(text: String): List<Map<String, Any?>> {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
        val result = mutableListOf<Map<String, Any?>>()
        val usedNames = mutableSetOf<String>()
        for (line in lines) {
            val parsed = runCatching { parse(line) }.getOrNull() ?: continue
            val rawName = parsed["name"] as? String ?: continue
            val unique = uniqueName(rawName, usedNames)
            result += if (unique == rawName) parsed else LinkedHashMap(parsed).also { it["name"] = unique }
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
        val fragment = if ('#' in body) MihomoBase64.decodeUriPart(body.substringAfter('#')) else ""
        val beforeQuery = withoutFragment.substringBefore('?')
        val query = withoutFragment.substringAfter('?', "").takeIf { '?' in withoutFragment }.orEmpty()
        val params = parseQuery(query)
        if (scheme == "ss") return parseShadowsocks(beforeQuery, params, fragment)
        if (scheme !in SCHEMES) return null

        val path = if ('/' in beforeQuery) "/" + beforeQuery.substringAfter('/') else ""
        val authority = beforeQuery.substringBefore('/')
        val at = authority.lastIndexOf('@')
        val userInfo = if (at >= 0) authority.substring(0, at) else ""
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        val (host, port) = parseHostPort(hostPort) ?: return null
        val name = sanitizeName(fragment, "$scheme-$host-$port")
        val proxy = linkedMapOf<String, Any?>("name" to name, "server" to host, "port" to port)
        when (scheme) {
            "trojan" -> {
                proxy["type"] = "trojan"
                val password = MihomoBase64.decodeUriPart(userInfo).takeIf { it.isNotBlank() } ?: return null
                proxy["password"] = password
                // Trojan always runs over TLS.
                addTls(proxy, params, host, forceTls = true)
                addTransport(proxy, params, path)
            }
            "vless" -> {
                proxy["type"] = "vless"
                val uuid = MihomoBase64.decodeUriPart(userInfo).takeIf { it.isNotBlank() } ?: return null
                proxy["uuid"] = uuid
                addTransport(proxy, params, path)
                addTls(proxy, params, host)
                params["flow"]?.takeIf { it.isNotBlank() }?.let { proxy["flow"] = it }
                params["encryption"]?.takeIf { it.isNotBlank() }?.let { proxy["encryption"] = it }
                params["udp"]?.let { if (it.equals("true", true) || it == "1") proxy["udp"] = true }
                (params["packetEncoding"] ?: params["packet-encoding"])?.takeIf { it.isNotBlank() }?.let { proxy["packet-encoding"] = it }
            }
            "hysteria2", "hy2" -> {
                proxy["type"] = "hysteria2"
                val user = MihomoBase64.decodeUriPart(userInfo)
                val password = user.substringAfter(':', user).takeIf { it.isNotBlank() }
                    ?: params["auth"]?.takeIf { it.isNotBlank() }
                    ?: return null
                proxy["password"] = password
                // Hysteria2 always runs over QUIC/TLS.
                proxy["tls"] = true
                proxy["sni"] = params["sni"]?.takeIf { it.isNotBlank() }
                    ?: params["serverName"]?.takeIf { it.isNotBlank() }
                    ?: params["peer"]?.takeIf { it.isNotBlank() }
                    ?: host
                params["alpn"]?.takeIf { it.isNotBlank() }?.let { proxy["alpn"] = splitList(it) }
                applyAllowInsecure(proxy, params)
                params["obfs"]?.takeIf { it.isNotBlank() }?.let { proxy["obfs"] = it }
                params["obfs-password"]?.takeIf { it.isNotBlank() }?.let { proxy["obfs-password"] = it }
            }
            "tuic" -> {
                proxy["type"] = "tuic"
                val decoded = MihomoBase64.decodeUriPart(userInfo)
                val separator = decoded.indexOf(':')
                if (separator <= 0 || separator == decoded.lastIndex) return null
                proxy["uuid"] = decoded.substring(0, separator)
                proxy["password"] = decoded.substring(separator + 1)
                // TUIC always runs over QUIC/TLS.
                proxy["tls"] = true
                proxy["sni"] = params["sni"]?.takeIf { it.isNotBlank() }
                    ?: params["serverName"]?.takeIf { it.isNotBlank() }
                    ?: params["peer"]?.takeIf { it.isNotBlank() }
                    ?: host
                params["alpn"]?.takeIf { it.isNotBlank() }?.let { proxy["alpn"] = splitList(it) }
                applyAllowInsecure(proxy, params)
                (params["congestion_control"] ?: params["congestion-controller"])?.takeIf { it.isNotBlank() }
                    ?.let { proxy["congestion-controller"] = it }
                (params["udp_relay_mode"] ?: params["udp-relay-mode"])?.takeIf { it.isNotBlank() }
                    ?.let { proxy["udp-relay-mode"] = it }
                (params["reduce_rtt"] ?: params["reduce-rtt"])?.let {
                    if (it.equals("true", true) || it == "1") proxy["reduce-rtt"] = true
                }
                (params["disable_sni"] ?: params["disable-sni"])?.let {
                    if (it.equals("true", true) || it == "1") proxy["disable-sni"] = true
                }
                (params["fp"] ?: params["fingerprint"])?.takeIf { it.isNotBlank() }
                    ?.let { proxy["client-fingerprint"] = it }
            }
            else -> return null
        }
        return proxy
    }

    private fun parseShadowsocks(beforeQuery: String, params: Map<String, String>, fragment: String): Map<String, Any?>? {
        val at = beforeQuery.lastIndexOf('@')
        val host: String
        val port: Int
        val methodPassword: String
        if (at > 0) {
            val userInfo = beforeQuery.substring(0, at)
            val hostPort = beforeQuery.substring(at + 1).substringBefore('/')
            val parsed = parseHostPort(hostPort) ?: return null
            host = parsed.first
            port = parsed.second
            val decoded = MihomoBase64.decodeUriPart(userInfo)
            methodPassword = if (':' in decoded) decoded else MihomoBase64.decodeText(decoded) ?: return null
        } else {
            // Legacy form: ss://BASE64(method:password@host:port)#name
            val decoded = MihomoBase64.decodeText(beforeQuery)
                ?: MihomoBase64.decodeText(beforeQuery.trimEnd('/'))
                ?: return null
            val hostAt = decoded.lastIndexOf('@')
            if (hostAt <= 0) return null
            methodPassword = decoded.substring(0, hostAt)
            val parsed = parseHostPort(decoded.substring(hostAt + 1)) ?: return null
            host = parsed.first
            port = parsed.second
        }
        val split = methodPassword.indexOf(':')
        if (split <= 0 || split == methodPassword.lastIndex) return null
        val cipher = methodPassword.substring(0, split)
        val password = methodPassword.substring(split + 1)
        if (cipher.isBlank() || password.isEmpty()) return null
        val proxy = linkedMapOf<String, Any?>(
            "name" to sanitizeName(fragment, "ss-$host-$port"),
            "type" to "ss",
            "server" to host,
            "port" to port,
            "cipher" to cipher,
            "password" to password,
        )
        params["plugin"]?.takeIf { it.isNotBlank() }?.let { applyPlugin(proxy, it) }
        applyAllowInsecure(proxy, params)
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
        val rawName = MiniJson.string(json["ps"])?.let { MihomoBase64.decodeUriPart(it) }
        val name = sanitizeName(rawName.orEmpty(), "vmess-$host-$port")
        val aid = MiniJson.string(json["aid"])?.toIntOrNull() ?: MiniJson.number(json["aid"])?.toInt() ?: 0
        val cipher = MiniJson.string(json["scy"])?.takeIf { it.isNotBlank() } ?: "auto"
        val proxy = linkedMapOf<String, Any?>(
            "name" to name, "type" to "vmess", "server" to host, "port" to port, "uuid" to uuid,
            "alterId" to aid, "cipher" to cipher,
        )
        val tlsRaw = MiniJson.string(json["tls"])
        val tls = tlsRaw?.equals("tls", true) == true || tlsRaw?.equals("true", true) == true || json["tls"] == true
        val sniOrHost = MiniJson.string(json["sni"])?.takeIf { it.isNotBlank() }
            ?: MiniJson.string(json["host"])?.takeIf { it.isNotBlank() }
            ?: host
        if (tls) {
            proxy["tls"] = true
            proxy["servername"] = sniOrHost
            MiniJson.string(json["alpn"])?.takeIf { it.isNotBlank() }?.let { proxy["alpn"] = splitList(it) }
        }
        (MiniJson.string(json["fp"]) ?: MiniJson.string(json["fingerprint"]))?.takeIf { it.isNotBlank() }
            ?.let { proxy["client-fingerprint"] = it }
        val insecureRaw = MiniJson.string(json["allowInsecure"]) ?: MiniJson.string(json["skip-cert-verify"])
        if (insecureRaw?.equals("true", true) == true || insecureRaw == "1" ||
            json["allowInsecure"] == true || json["skip-cert-verify"] == true
        ) {
            proxy["skip-cert-verify"] = true
        }

        val pathValue = MiniJson.string(json["path"])?.takeIf { it.isNotBlank() } ?: "/"
        val hostHeader = MiniJson.string(json["host"]).orEmpty()
        when (MiniJson.string(json["net"])?.lowercase()) {
            "ws" -> proxy["ws-opts"] = linkedMapOf(
                "path" to pathValue,
                "headers" to linkedMapOf("Host" to hostHeader.ifBlank { sniOrHost }),
            )
            "httpupgrade" -> {
                proxy["network"] = "ws"
                proxy["ws-opts"] = linkedMapOf(
                    "path" to pathValue,
                    "headers" to linkedMapOf("Host" to hostHeader.ifBlank { sniOrHost }),
                    "v2ray-http-upgrade" to true,
                )
            }
            "h2" -> {
                proxy["network"] = "h2"
                val h2 = linkedMapOf<String, Any?>("path" to pathValue)
                val hosts = splitList(hostHeader)
                if (hosts.isNotEmpty()) h2["host"] = hosts
                proxy["h2-opts"] = h2
            }
            "grpc" -> {
                proxy["network"] = "grpc"
                proxy["grpc-opts"] = linkedMapOf("grpc-service-name" to (MiniJson.string(json["path"]) ?: ""))
            }
            "xhttp" -> {
                proxy["network"] = "xhttp"
                val xhttp = linkedMapOf<String, Any?>(
                    "path" to pathValue,
                    "mode" to (MiniJson.string(json["mode"])?.takeIf { it.isNotBlank() } ?: "auto"),
                )
                if (hostHeader.isNotBlank()) xhttp["host"] = hostHeader
                proxy["xhttp-opts"] = xhttp
            }
            "http" -> {
                proxy["network"] = "http"
                val http = linkedMapOf<String, Any?>("path" to listOf(pathValue))
                if (hostHeader.isNotBlank()) http["headers"] = linkedMapOf("Host" to listOf(hostHeader))
                proxy["http-opts"] = http
            }
            "tcp", "raw", "none", "", null -> Unit
            else -> return null
        }
        return proxy
    }

    private fun applyPlugin(proxy: MutableMap<String, Any?>, rawPlugin: String) {
        val parts = rawPlugin.split(';').map(String::trim).filter { it.isNotEmpty() }
        if (parts.isEmpty()) return
        val rawName = parts.first()
        val pluginName = when (rawName.lowercase()) {
            "obfs-local", "simple-obfs", "obfs" -> "obfs"
            else -> rawName
        }
        proxy["plugin"] = pluginName
        val options = linkedMapOf<String, Any?>()
        for (part in parts.drop(1)) {
            val key = part.substringBefore('=', "").trim()
            if (key.isEmpty()) continue
            val value = part.substringAfter('=', "").trim()
            val mapped = when {
                pluginName == "obfs" && key == "obfs" -> "mode"
                pluginName == "obfs" && key == "obfs-host" -> "host"
                else -> key
            }
            options[mapped] = value
        }
        if (options.isNotEmpty()) proxy["plugin-opts"] = options
    }

    private fun addTls(proxy: MutableMap<String, Any?>, params: Map<String, String>, host: String, forceTls: Boolean = false) {
        val security = params["security"]?.lowercase()
        val tls = forceTls || security == "tls" || security == "reality" ||
            params["tls"]?.equals("true", true) == true || params["tls"] == "1"
        if (tls) {
            // Trojan is TLS by definition and does not need an explicit `tls` flag in mihomo configs.
            if (!forceTls || params.containsKey("security") || params.containsKey("tls")) {
                proxy["tls"] = true
            }
            proxy["servername"] = params["sni"]?.takeIf { it.isNotBlank() }
                ?: params["serverName"]?.takeIf { it.isNotBlank() }
                ?: params["peer"]?.takeIf { it.isNotBlank() }
                ?: host
            params["alpn"]?.takeIf { it.isNotBlank() }?.let { proxy["alpn"] = splitList(it) }
            if (security == "reality") {
                val reality = linkedMapOf<String, Any?>()
                (params["pbk"] ?: params["publicKey"])?.takeIf { it.isNotBlank() }?.let { reality["public-key"] = it }
                (params["sid"] ?: params["shortId"])?.takeIf { it.isNotBlank() }?.let { reality["short-id"] = it }
                proxy["reality-opts"] = reality
                (params["fp"] ?: params["fingerprint"])?.takeIf { it.isNotBlank() }
                    ?.let { proxy["client-fingerprint"] = it }
            }
        }
        (params["fp"] ?: params["fingerprint"])?.takeIf { it.isNotBlank() }?.let { proxy["client-fingerprint"] = it }
        applyAllowInsecure(proxy, params)
    }

    private fun applyAllowInsecure(proxy: MutableMap<String, Any?>, params: Map<String, String>) {
        val raw = params["allowInsecure"] ?: params["allow_insecure"] ?: params["insecure"] ?: params["skip-cert-verify"]
        if (raw != null && (raw.equals("true", true) || raw == "1")) proxy["skip-cert-verify"] = true
    }

    private fun addTransport(proxy: MutableMap<String, Any?>, params: Map<String, String>, path: String) {
        val network = (params["type"] ?: params["network"] ?: "tcp").lowercase()
        val normalized = when (network) {
            "ws", "http", "h2", "grpc", "xhttp", "httpupgrade" -> network
            else -> "tcp"
        }
        proxy["network"] = if (normalized == "httpupgrade") "ws" else normalized
        when (normalized) {
            "ws" -> {
                val ws = linkedMapOf<String, Any?>("path" to (params["path"] ?: path.ifBlank { "/" }))
                params["host"]?.takeIf { it.isNotBlank() }?.let { ws["headers"] = linkedMapOf("Host" to it) }
                proxy["ws-opts"] = ws
            }
            "httpupgrade" -> {
                val ws = linkedMapOf<String, Any?>(
                    "path" to (params["path"] ?: path.ifBlank { "/" }),
                    "v2ray-http-upgrade" to true,
                )
                params["host"]?.takeIf { it.isNotBlank() }?.let { ws["headers"] = linkedMapOf("Host" to it) }
                proxy["ws-opts"] = ws
            }
            "grpc" -> proxy["grpc-opts"] = linkedMapOf(
                "grpc-service-name" to (params["serviceName"] ?: params["service_name"] ?: params["path"] ?: ""),
            )
            "http" -> {
                val http = linkedMapOf<String, Any?>("path" to listOf(params["path"] ?: "/"))
                params["host"]?.takeIf { it.isNotBlank() }?.let { http["headers"] = linkedMapOf("Host" to listOf(it)) }
                proxy["http-opts"] = http
            }
            "h2" -> {
                val h2 = linkedMapOf<String, Any?>("path" to (params["path"] ?: "/"))
                params["host"]?.takeIf { it.isNotBlank() }?.let { h2["host"] = splitList(it) }
                proxy["h2-opts"] = h2
            }
            "xhttp" -> {
                val xhttp = linkedMapOf<String, Any?>(
                    "path" to (params["path"] ?: "/"),
                    "mode" to (params["mode"] ?: "auto"),
                )
                params["host"]?.takeIf { it.isNotBlank() }?.let { xhttp["host"] = it }
                proxy["xhttp-opts"] = xhttp
            }
            else -> Unit
        }
    }

    private fun parseHostPort(hostPort: String): Pair<String, Int>? {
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
        return host to port
    }

    private fun parseQuery(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = linkedMapOf<String, String>()
        for (item in query.split('&')) {
            if (item.isBlank()) continue
            val key = MihomoBase64.decodeUriPart(item.substringBefore('='))
            val value = MihomoBase64.decodeUriPart(item.substringAfter('=', ""))
            result[key] = value
        }
        return result
    }

    private fun splitList(value: String): List<String> =
        value.split(',').map(String::trim).filter(String::isNotEmpty)

    private fun sanitizeName(raw: String, fallback: String): String {
        val cleaned = raw.filterNot { c -> c.code < 0x20 || c.code in 0x7F..0x9F || c == '\uFEFF' }.trim()
        return truncateCodePoints(cleaned.ifBlank { fallback }, MAX_NAME_CODE_POINTS)
    }

    private fun uniqueName(base: String, used: MutableSet<String>): String {
        var candidate = base
        var index = 2
        while (!used.add(candidate)) {
            val suffix = " ($index)"
            candidate = truncateCodePoints(base, (MAX_NAME_CODE_POINTS - suffix.length).coerceAtLeast(1)) + suffix
            index++
        }
        return candidate
    }

    private fun truncateCodePoints(text: String, maxCodePoints: Int): String {
        if (maxCodePoints <= 0) return ""
        var count = 0
        var i = 0
        while (i < text.length && count < maxCodePoints) {
            val c = text[i]
            i += if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
            count++
        }
        return text.substring(0, i)
    }
}
