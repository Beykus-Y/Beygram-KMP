package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable

/** Simple key-value local storage for proxy settings and the mihomo profile. Survives restarts. */
interface ProxySettingsStore {
    fun read(key: String): String?
    fun write(key: String, value: String)
    fun remove(key: String)
}

internal class InMemoryProxySettingsStore(initial: Map<String, String> = emptyMap()) : ProxySettingsStore {
    private val values = initial.toMutableMap()
    override fun read(key: String): String? = values[key]
    override fun write(key: String, value: String) { values[key] = value }
    override fun remove(key: String) { values.remove(key) }
}

enum class ProxyRouteMode { Tdlib, Mihomo }

data class ProxySettings(
    val useProxy: Boolean = false,
    val mode: ProxyRouteMode = ProxyRouteMode.Tdlib,
    val previousProxyId: Int = 0,
    val selectedMihomoNode: String? = null,
    val profileLoaded: Boolean = false,
)

internal class ProxySettingsRepository(private val store: ProxySettingsStore) {
    fun load(): ProxySettings = ProxySettings(
        useProxy = store.read(KEY_USE_PROXY) == "true",
        mode = if (store.read(KEY_MODE) == "mihomo") ProxyRouteMode.Mihomo else ProxyRouteMode.Tdlib,
        previousProxyId = store.read(KEY_PREVIOUS_PROXY_ID)?.toIntOrNull() ?: 0,
        selectedMihomoNode = store.read(KEY_SELECTED_NODE)?.takeIf { it.isNotBlank() },
        profileLoaded = store.read(KEY_PROFILE_LOADED) == "true",
    )

    fun save(settings: ProxySettings) {
        store.write(KEY_USE_PROXY, settings.useProxy.toString())
        store.write(KEY_MODE, if (settings.mode == ProxyRouteMode.Mihomo) "mihomo" else "tdlib")
        store.write(KEY_PREVIOUS_PROXY_ID, settings.previousProxyId.toString())
        if (settings.selectedMihomoNode.isNullOrBlank()) store.remove(KEY_SELECTED_NODE)
        else store.write(KEY_SELECTED_NODE, settings.selectedMihomoNode)
        store.write(KEY_PROFILE_LOADED, settings.profileLoaded.toString())
    }

    private companion object {
        const val KEY_USE_PROXY = "use_proxy"
        const val KEY_MODE = "active_mode"
        const val KEY_PREVIOUS_PROXY_ID = "previous_proxy_id"
        const val KEY_SELECTED_NODE = "mihomo_selected_node"
        const val KEY_PROFILE_LOADED = "mihomo_profile_loaded"
    }
}

@Composable
expect fun rememberPlatformProxySettingsStore(): ProxySettingsStore
