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
 * removes public listeners and adds the [MIHOMO_DEFAULT_GROUP] selector.
 * Ported from the Android BeyGram MihomoProfileNormalizer.
 */
class MihomoProfileNormalizer(
    private val endpoint: LocalSocksEndpoint,
    private val logLevel: String = "warning",
) {
    fun normalize(source: String): NormalizedMihomoProfile {
        require(source.isNotBlank()) { "Profile is empty" }
        val bytes = source.encodeToByteArray()
        require(bytes.size <= MAX_PROFILE_BYTES) { "Profile is larger than 5 MB" }

        var root: Map<*, *>? = null
        var proxyList: List<Map<String, Any?>>? = null
        if (MihomoUriParser.looksLikeUriList(source)) {
            val plain = MihomoUriParser.parseList(source)
            if (plain.isNotEmpty()) {
                proxyList = plain
                root = linkedMapOf("proxies" to plain)
            }
        }
        if (root == null) {
            root = runCatching { MiniYaml.parse(source) }.getOrNull() as? Map<*, *>
        }
        if (root == null) {
            val decoded = decodeBase64Document(source) ?: error("Profile is not a mihomo YAML config or proxy link list")
            if (MihomoUriParser.looksLikeUriList(decoded)) {
                val plain = MihomoUriParser.parseList(decoded)
                require(plain.isNotEmpty()) { "Profile contains no usable servers" }
                proxyList = plain
                root = linkedMapOf("proxies" to plain)
            }
        }
        if (root == null) {
            val decoded = decodeBase64Document(source) ?: error("Profile is not a mihomo YAML config or proxy link list")
            root = runCatching { MiniYaml.parse(decoded) }.getOrNull() as? Map<*, *>
            if (root == null) {
                val plain = MihomoUriParser.parseList(decoded)
                require(plain.isNotEmpty()) { "Profile contains no usable servers" }
                proxyList = plain
                root = linkedMapOf("proxies" to plain)
            }
        }

        val config = linkedMapOf<String, Any?>()
        for ((key, value) in root) {
            val stringKey = key as? String ?: error("Profile has a non-string key")
            config[stringKey] = value
        }

        val proxies = (config["proxies"] as? List<*>)?.mapNotNull { it as? Map<*, *> }.orEmpty()
        val proxyCount = proxyList?.size ?: proxies.size
        require(proxyCount > 0) { "Profile contains no usable servers" }

        config["allow-lan"] = false
        config["bind-address"] = endpoint.host
        listOf(
            "external-controller", "external-controller-tls", "external-controller-unix",
            "external-controller-pipe", "secret", "skip-auth-prefixes",
            "listeners", "ss-config", "vmess-config", "tuic-server",
        ).forEach(config::remove)
        listOf("port", "mixed-port", "redir-port", "tproxy-port", "tun-port").forEach { key ->
            if (key in config) config[key] = 0
        }
        config["socks-port"] = endpoint.port
        if (endpoint.username.isNotBlank() && endpoint.password.isNotBlank()) {
            config["authentication"] = listOf("${endpoint.username}:${endpoint.password}")
            config["skip-auth-prefixes"] = emptyList<String>()
        } else {
            config["authentication"] = emptyList<String>()
            config["skip-auth-prefixes"] = emptyList<String>()
        }
        config["log-level"] = logLevel

        val dns = linkedMapOf<String, Any?>()
        (config["dns"] as? Map<*, *>)?.forEach { (key, value) -> (key as? String)?.let { dns[it] = value } }
        dns["proxy-server-nameserver"] = listOf("system")
        config["dns"] = dns

        val tun = linkedMapOf<String, Any?>()
        (config["tun"] as? Map<*, *>)?.forEach { (key, value) -> (key as? String)?.let { tun[it] = value } }
        tun["enable"] = false
        config["tun"] = tun

        val groupName = MIHOMO_DEFAULT_GROUP
        val groups = ((config["proxy-groups"] as? List<*>) ?: emptyList<Any?>()).toMutableList()
        val groupIndex = groups.indexOfFirst { (it as? Map<*, *>)?.get("name") == groupName }
        if (groupIndex >= 0) {
            val existing = groups[groupIndex] as? Map<*, *>
            val type = (existing?.get("type") as? String)?.lowercase()
            require(type == "select") { "Profile already has a non-select group named $groupName" }
            val updated = linkedMapOf<String, Any?>()
            existing?.forEach { (key, value) -> (key as? String)?.let { updated[it] = value } }
            updated["include-all"] = true
            groups[groupIndex] = updated
        } else {
            groups += linkedMapOf<String, Any?>(
                "name" to groupName,
                "type" to "select",
                "include-all" to true,
            )
        }
        config["proxy-groups"] = groups
        config["mode"] = "rule"
        config["rules"] = listOf("MATCH,$groupName")

        val normalized = MiniYaml.dump(config)
        return NormalizedMihomoProfile(normalized, groupName, proxyCount)
    }

    private fun decodeBase64Document(source: String): String? {
        val compact = source.filterNot(Char::isWhitespace)
        if (compact.length < 16 || compact.any { it !in "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_+/=-" }) return null
        val decoded = MihomoBase64.decodeText(compact) ?: return null
        val trimmed = decoded.removePrefix("\uFEFF").trim()
        if (trimmed.isBlank() || '\u0000' in trimmed) return null
        return trimmed
    }

    private companion object {
        const val MAX_PROFILE_BYTES = 5 * 1024 * 1024
    }
}

/** Builds a safe external-controller block for the desktop mihomo process. */
internal fun withDesktopController(yaml: String, port: Int, secret: String): String {
    val root = MiniYaml.parse(yaml) as? Map<*, *> ?: return yaml
    val config = linkedMapOf<String, Any?>()
    root.forEach { (key, value) -> (key as? String)?.let { config[it] = value } }
    config["external-controller"] = "127.0.0.1:$port"
    config["secret"] = secret
    return MiniYaml.dump(config)
}

