package com.beykus.beygram.kmp.proxy.mihomo

/** Parses mihomo `getProxies` JSON into the selectable node list of the app group. */
internal fun parseMihomoProxiesJson(raw: String, groupName: String = MIHOMO_DEFAULT_GROUP): List<MihomoNode> {
    val root = MiniJson.obj(runCatching { MiniJson.parse(raw) }.getOrNull()) ?: return emptyList()
    val proxies = MiniJson.obj(root["proxies"]) ?: return emptyList()
    val group = MiniJson.obj(proxies[groupName]) ?: return emptyList()
    val names = MiniJson.list(group["all"]).orEmpty().mapNotNull { MiniJson.string(it) ?: it as? String }
    val now = MiniJson.string(group["now"])
    val groups = setOf("select", "selector", "urltest", "fallback", "loadbalance", "relay")
    val nonNodes = setOf("direct", "reject", "reject-drop", "pass", "compatible", "global", "block")
    return names.mapNotNull { name ->
        val proxy = MiniJson.obj(proxies[name]) ?: return@mapNotNull null
        val type = MiniJson.string(proxy["type"]) ?: "Unknown"
        if (type.lowercase() in nonNodes || type.lowercase() in groups) return@mapNotNull null
        val history = MiniJson.list(proxy["history"])?.lastOrNull()?.let { MiniJson.obj(it) }
        val delay = MiniJson.number(history?.get("delay"))?.toLong()?.takeIf { it > 0L }
        MihomoNode(name = name, type = type, selected = name == now, delayMillis = delay)
    }
}
