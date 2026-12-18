package com.beykus.beygram.kmp.proxy

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import platform.Foundation.NSUserDefaults

private class IosProxySettingsStore : ProxySettingsStore {
    private val fallback get() = NSUserDefaults.standardUserDefaults

    override fun read(key: String): String? {
        val account = PREFIX + key
        IosKeychain.read(account)?.let { return it }
        return fallback.stringForKey(account)
    }

    override fun write(key: String, value: String) {
        val account = PREFIX + key
        if (IosKeychain.write(account, value)) {
            fallback.removeObjectForKey(account)
        } else {
            fallback.setObject(value, forKey = account)
        }
    }

    override fun remove(key: String) {
        val account = PREFIX + key
        IosKeychain.delete(account)
        fallback.removeObjectForKey(account)
    }

    private companion object {
        const val PREFIX = "beygram.kmp.proxy."
    }
}

@Composable
actual fun rememberPlatformProxySettingsStore(): ProxySettingsStore =
    remember { IosProxySettingsStore() }
