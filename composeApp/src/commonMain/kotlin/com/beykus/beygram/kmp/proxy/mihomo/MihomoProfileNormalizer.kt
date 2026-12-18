package com.beykus.beygram.kmp.proxy.mihomo

const val MIHOMO_DEFAULT_SOCKS_PORT = 17891
const val MIHOMO_DEFAULT_GROUP = "BeyGram Telegram"
const val MIHOMO_HEALTH_CHECK_URL = "https://web.telegram.org/"

/** Local loopback endpoint credentials and port. */
data class LocalSocksEndpoint(
    val host: String = "127.0.0.1",
    val port: Int = MIHOMO_DEFAULT_SOCKS_PORT,
    val username: String = "",
    val password: String = "",
)

data class NormalizedMihomoProfile(
    val yaml: String,
    val connectionGroup: String,
    val proxyCount: Int,
)

/** Result of parsing a mihomo profile for the node list before the core starts. */
fun parseProfileNodes(yaml: String, selected: String?): List<MihomoNode> {
    val root = runCatching { MiniYaml.parse(yaml) }.getOrNull() as? Map<*, *> ?: return emptyList()
    val proxies = (root["proxies"] as? List<*>).orEmpty()
    val nodes = proxies.mapNotNull { entry ->
        val map = entry as? Map<*, *> ?: return@mapNotNull null
        val name = (map["name"] as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val type = (map["type"] as? String) ?: "unknown"
        MihomoNode(name = name, type = type, selected = name == selected)
    }
    return nodes
}

/**
 * Validates a mihomo profile, forces the app-private loopback SOCKS listener,
 * removes public listeners, providers, remote downloads and unsafe routing keys,
 * and adds the [MIHOMO_DEFAULT_GROUP] selector.
 * Ported from the Android BeyGram MihomoProfileNormalizer, hardened with strict allowlists.
 */
class MihomoProfileNormalizer(
    private val endpoint: LocalSocksEndpoint,
    private val logLevel: String = "warning",
) {
    fun normalize(source: String): NormalizedMihomoProfile {
        require(source.isNotBlank()) { "Профиль пуст" }
        val bytes = source.encodeToByteArray()
        require(bytes.size <= MAX_PROFILE_BYTES) { "Профиль больше 5 МБ" }
        validateEndpoint()

        var root: Map<*, *>? = null
        if (MihomoUriParser.looksLikeUriList(source)) {
            val plain = MihomoUriParser.parseList(source)
            if (plain.isNotEmpty()) {
                root = linkedMapOf("proxies" to plain)
            }
        }
        if (root == null) {
            root = runCatching { MiniYaml.parse(source) }.getOrNull() as? Map<*, *>
        }
        if (root == null) {
            // Decode a base64 subscription exactly once, even for multi-megabyte documents.
            val decoded = decodeBase64Document(source)
                ?: error("Профиль не является конфигурацией mihomo или списком прокси-ссылок")
            root = runCatching { MiniYaml.parse(decoded) }.getOrNull() as? Map<*, *>
            if (root == null) {
                val plain = MihomoUriParser.parseList(decoded)
                require(plain.isNotEmpty()) { "В профиле нет доступных серверов" }
                root = linkedMapOf("proxies" to plain)
            }
        }

        val input = linkedMapOf<String, Any?>()
        for ((key, value) in root) {
            val stringKey = key as? String ?: error("В профиле есть некорректный ключ")
            if (stringKey in ALLOWED_TOP_LEVEL) input[stringKey] = value
        }

        val sanitizedProxies = sanitizeProxies(input["proxies"])
        require(sanitizedProxies.isNotEmpty()) { "В профиле нет доступных серверов" }
        val proxyNames = sanitizedProxies.map { it["name"] as String }
        require(proxyNames.size == proxyNames.toSet().size) { "В профиле повторяются имена прокси" }

        val config = linkedMapOf<String, Any?>()
        config["proxies"] = sanitizedProxies

        val groupName = MIHOMO_DEFAULT_GROUP
        val groups = sanitizeGroups(input["proxy-groups"])
        val groupIndex = groups.indexOfFirst { it["name"] == groupName }
        if (groupIndex >= 0) {
            val existing = groups[groupIndex]
            val type = (existing["type"] as? String)?.lowercase()
            require(type == "select") { "В профиле уже есть группа не-select с именем $groupName" }
            existing["include-all"] = true
            groups[groupIndex] = existing
        } else {
            groups += linkedMapOf<String, Any?>(
                "name" to groupName,
                "type" to "select",
                "include-all" to true,
            )
        }
        config["proxy-groups"] = groups

        val dns = linkedMapOf<String, Any?>()
        when (val rawDns = input["dns"]) {
            null -> Unit
            is Map<*, *> -> rawDns.forEach { (key, value) ->
                val stringKey = key as? String ?: return@forEach
                if (stringKey in ALLOWED_DNS_KEYS && stringKey != "listen") dns[stringKey] = value
            }
            else -> error("В профиле некорректный блок dns")
        }
        // Loopback listeners, interface binding and routing marks are never copied.
        dns.remove("listen")
        if ("use-hosts" in dns) dns["use-hosts"] = false
        dns["proxy-server-nameserver"] = listOf("system")
        config["dns"] = dns

        val tun = linkedMapOf<String, Any?>()
        when (val rawTun = input["tun"]) {
            null -> Unit
            is Map<*, *> -> rawTun.forEach { (key, value) -> (key as? String)?.let { k -> if (k in ALLOWED_TUN_KEYS) tun[k] = value } }
            else -> error("В профиле некорректный блок tun")
        }
        tun["enable"] = false
        config["tun"] = tun

        // Copy only explicitly safe tuning fields.
        listOf(
            "ipv6", "unified-delay", "tcp-concurrent", "keep-alive-interval", "keep-alive-idle",
            "disable-keep-alive", "find-process-mode", "global-client-fingerprint", "geodata-mode",
            "geodata-loader", "geo-auto-update", "geo-update-interval",
        ).forEach { key -> if (key in input) config[key] = input[key] }

        // Force app-private inbound and remove every public listener.
        config["allow-lan"] = false
        config["bind-address"] = endpoint.host
        listOf("port", "mixed-port", "redir-port", "tproxy-port", "tun-port").forEach { key -> config[key] = 0 }
        config["socks-port"] = endpoint.port
        config["authentication"] = listOf("${endpoint.username}:${endpoint.password}")
        config["skip-auth-prefixes"] = emptyList<String>()
        config["log-level"] = logLevel
        config["mode"] = "rule"
        config["rules"] = listOf("MATCH,$groupName")

        val normalized = MiniYaml.dump(config)
        return NormalizedMihomoProfile(normalized, groupName, sanitizedProxies.size)
    }

    private fun validateEndpoint() {
        val host = endpoint.host.trim()
        require(host == "127.0.0.1" || host == "::1" || host == "localhost") {
            "Локальный SOCKS-прокси должен слушать loopback-адрес"
        }
        val user = endpoint.username
        val pass = endpoint.password
        // Fail closed: empty credentials would turn into `authentication: []` (open local proxy).
        require(user.isNotEmpty() && pass.isNotEmpty()) { "Не заданы учётные данные локального SOCKS-прокси" }
        require(':' !in user && user.none { it.isISOControl() } && pass.none { it.isISOControl() }) {
            "Некорректные учётные данные локального SOCKS-прокси"
        }
        require(user.encodeToByteArray().size in 1..255 && pass.encodeToByteArray().size in 1..255) {
            "Некорректные учётные данные локального SOCKS-прокси"
        }
        require(endpoint.port in 1..65_535) { "Некорректный порт локального SOCKS-прокси" }
    }

    private fun sanitizeProxies(value: Any?): List<Map<String, Any?>> {
        val list = value as? List<*> ?: error("В профиле нет блока proxies")
        return list.map { entry ->
            val raw = entry as? Map<*, *> ?: error("В профиле есть некорректная запись прокси")
            val proxy = linkedMapOf<String, Any?>()
            raw.forEach { (key, item) ->
                val stringKey = key as? String ?: error("В профиле есть некорректная запись прокси")
                if (stringKey !in BLOCKED_PROXY_KEYS) proxy[stringKey] = item
            }
            val name = (proxy["name"] as? String)?.takeIf { it.isNotBlank() }
                ?: error("В профиле есть прокси без имени")
            val type = (proxy["type"] as? String)?.takeIf { it.isNotBlank() }
                ?: error("В профиле есть прокси без типа ($name)")
            val server = (proxy["server"] as? String)?.takeIf { it.isNotBlank() }
                ?: error("В профиле есть прокси без сервера ($name)")
            val port = when (val rawPort = proxy["port"]) {
                is Int -> rawPort
                is Long -> rawPort.takeIf { it in 1..65_535 }?.toInt()
                is String -> rawPort.toIntOrNull()
                else -> null
            } ?: error("В профиле некорректный порт прокси ($name)")
            require(port in 1..65_535) { "В профиле некорректный порт прокси ($name)" }
            proxy["name"] = name
            proxy["type"] = type
            proxy["server"] = server
            proxy["port"] = port
            proxy
        }
    }

    private fun sanitizeGroups(value: Any?): MutableList<MutableMap<String, Any?>> {
        val list = value as? List<*> ?: return mutableListOf()
        val result = mutableListOf<MutableMap<String, Any?>>()
        for (entry in list) {
            val raw = entry as? Map<*, *> ?: error("В профиле некорректная группа прокси")
            val group = linkedMapOf<String, Any?>()
            raw.forEach { (key, item) ->
                val stringKey = key as? String ?: return@forEach
                if (stringKey !in BLOCKED_GROUP_KEYS) group[stringKey] = item
            }
            if (group["name"] is String && (group["name"] as String).isNotBlank() && group["type"] is String) {
                result += group
            }
        }
        return result
    }

    private fun decodeBase64Document(source: String): String? {
        val compact = source.filterNot(Char::isWhitespace)
        if (compact.length < 16 || compact.length % 4 == 1) return null
        if (compact.any { it !in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_+/=-" }) return null
        val decoded = MihomoBase64.decodeText(compact) ?: return null
        val trimmed = decoded.removePrefix("\uFEFF").trim()
        if (trimmed.isBlank() || '\u0000' in trimmed) return null
        return trimmed
    }

    private companion object {
        const val MAX_PROFILE_BYTES = 5 * 1024 * 1024
        val ALLOWED_TOP_LEVEL = setOf(
            "proxies", "proxy-groups", "dns", "tun",
            "ipv6", "unified-delay", "tcp-concurrent", "keep-alive-interval", "keep-alive-idle",
            "disable-keep-alive", "find-process-mode", "global-client-fingerprint",
            "geodata-mode", "geodata-loader", "geo-auto-update", "geo-update-interval",
        )
        val ALLOWED_DNS_KEYS = setOf(
            "enable", "ipv6", "nameserver", "fallback", "default-nameserver", "nameserver-policy",
            "fallback-filter", "proxy-server-nameserver", "direct-nameserver", "fake-ip-range",
            "fake-ip-filter", "enhanced-mode", "use-hosts", "use-system-hosts", "cache-algorithm",
            "prefer-h3", "respect-rules",
        )
        val ALLOWED_TUN_KEYS = setOf(
            "stack", "auto-route", "auto-detect-interface", "dns-hijack", "strict-route", "mtu",
            "device", "gso", "endpoint-independent-nat", "udp-timeout",
        )
        val BLOCKED_PROXY_KEYS = setOf("interface-name", "routing-mark")
        val BLOCKED_GROUP_KEYS = setOf("use", "include-all-providers")
    }
}

/** Builds a safe external-controller block for the desktop mihomo process. */
internal fun withDesktopController(yaml: String, port: Int, secret: String): String {
    require(port in 1..65_535) { "Некорректный порт контроллера mihomo" }
    require(secret.isNotBlank()) { "Не задан секрет контроллера mihomo" }
    val root = MiniYaml.parse(yaml) as? Map<*, *> ?: error("Профиль mihomo повреждён: ожидался YAML-объект")
    val config = linkedMapOf<String, Any?>()
    root.forEach { (key, value) -> config[key as? String ?: error("Некорректный ключ профиля")] = value }
    config["external-controller"] = "127.0.0.1:$port"
    config["secret"] = secret
    return MiniYaml.dump(config)
}
