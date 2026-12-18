package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

private class IosProxySettingsStore : ProxySettingsStore {
    private val prefs get() = platform.Foundation.NSUserDefaults.standardUserDefaults
    override fun read(key: String): String? = prefs.stringForKey(PREFIX + key)
    override fun write(key: String, value: String) { prefs.setObject(value, forKey = PREFIX + key) }
    override fun remove(key: String) { prefs.removeObjectForKey(PREFIX + key) }
    private companion object { const val PREFIX = "beygram.kmp.proxy." }
}

@Composable
actual fun rememberPlatformProxySettingsStore(): ProxySettingsStore =
    remember { IosProxySettingsStore() }
