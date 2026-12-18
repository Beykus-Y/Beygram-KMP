package com.beykus.beygram.kmp.proxy

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

internal class AndroidProxySettingsStore(context: Context) : ProxySettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences("beygram_kmp_proxy", Context.MODE_PRIVATE)
    override fun read(key: String): String? = prefs.getString(key, null)
    override fun write(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

@Composable
actual fun rememberPlatformProxySettingsStore(): ProxySettingsStore {
    val context = LocalContext.current.applicationContext
    return remember(context) { AndroidProxySettingsStore(context) }
}
