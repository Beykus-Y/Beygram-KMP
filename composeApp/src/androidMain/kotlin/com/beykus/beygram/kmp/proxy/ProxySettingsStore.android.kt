package com.beykus.beygram.kmp.proxy

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

internal class AndroidProxySettingsStore(context: Context) : ProxySettingsStore {
    private val prefs = context.applicationContext.getSharedPreferences("beygram_kmp_proxy", Context.MODE_PRIVATE)

    override fun read(key: String): String? {
        val stored = prefs.getString(key, null) ?: return null
        if (!AndroidProxySecretCrypto.isEncrypted(stored)) return stored
        return AndroidProxySecretCrypto.decrypt(stored)
    }

    override fun write(key: String, value: String) {
        val encrypted = AndroidProxySecretCrypto.encrypt(value)
        if (encrypted != null) {
            prefs.edit().putString(key, encrypted).apply()
        } else {
            // AndroidKeyStore unavailable: fall back to app-private SharedPreferences.
            prefs.edit().putString(key, value).apply()
        }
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
