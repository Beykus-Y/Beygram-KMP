@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import com.beykus.beygram.kmp.music.YandexTokens
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFAllocatorDefault
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDefaults
import platform.Foundation.create
import platform.Foundation.dataUsingEncoding
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecItemUpdate
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/**
 * iOS token storage in the Keychain (kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly: not synced
 * to iCloud and unreadable before first unlock). Falls back to NSUserDefaults only when the
 * Keychain call fails; legacy defaults entries are read once for migration.
 * (needs iOS compile check on macOS/Xcode.)
 */
private class IosYandexTokensStore : YandexTokensStore {
    private val defaults get() = NSUserDefaults.standardUserDefaults

    private fun newDict(): CFMutableDictionaryRef? =
        CFDictionaryCreateMutable(kCFAllocatorDefault, 0, null, null)

    private fun baseQuery(account: String): CFMutableDictionaryRef? {
        val dict = newDict() ?: return null
        CFDictionaryAddValue(dict, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(dict, kSecAttrService, CFBridgingRetain(SERVICE))
        CFDictionaryAddValue(dict, kSecAttrAccount, CFBridgingRetain(account))
        return dict
    }

    private fun keychainRead(account: String): String? = memScoped {
        val dict = baseQuery(account) ?: return@memScoped null
        CFDictionaryAddValue(dict, kSecReturnData, kCFBooleanTrue)
        CFDictionaryAddValue(dict, kSecMatchLimit, kSecMatchLimitOne)
        val result = alloc<CFTypeRefVar>()
        val status = SecItemCopyMatching(dict, result.ptr)
        if (status != errSecSuccess) return@memScoped null
        val data = CFBridgingRelease(result.value) as? NSData ?: return@memScoped null
        NSString.create(data = data, encoding = NSUTF8StringEncoding) as String?
    }

    private fun keychainWrite(account: String, value: String?): Boolean {
        val base = baseQuery(account) ?: return false
        if (value == null) {
            SecItemDelete(base)
            return true
        }
        val encoded = (value as NSString).dataUsingEncoding(NSUTF8StringEncoding) ?: return false
        val update = newDict() ?: return false
        CFDictionaryAddValue(update, kSecValueData, CFBridgingRetain(encoded))
        val updated = SecItemUpdate(base, update)
        if (updated == errSecSuccess) return true
        if (updated != errSecItemNotFound) return false
        val add = baseQuery(account) ?: return false
        CFDictionaryAddValue(add, kSecValueData, CFBridgingRetain(encoded))
        CFDictionaryAddValue(add, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
        return SecItemAdd(add, null) == errSecSuccess
    }

    override fun read(): YandexTokens? {
        val access = keychainRead(ACCOUNT_ACCESS)?.takeIf { it.isNotBlank() }
            ?: defaults.stringForKey(KEY_ACCESS)?.takeIf { it.isNotBlank() }
            ?: return null
        val refresh = keychainRead(ACCOUNT_REFRESH)?.takeIf { it.isNotBlank() }
            ?: defaults.stringForKey(KEY_REFRESH)?.takeIf { it.isNotBlank() }
        val expiresAtMs = keychainRead(ACCOUNT_EXPIRES)?.toLongOrNull()
            ?: defaults.stringForKey(KEY_EXPIRES_AT)?.toLongOrNull() ?: 0L
        return YandexTokens(accessToken = access, refreshToken = refresh, expiresAtMs = expiresAtMs)
    }

    override fun write(tokens: YandexTokens?) {
        if (tokens == null || tokens.accessToken.isBlank()) {
            keychainWrite(ACCOUNT_ACCESS, null)
            keychainWrite(ACCOUNT_REFRESH, null)
            keychainWrite(ACCOUNT_EXPIRES, null)
            defaults.removeObjectForKey(KEY_ACCESS)
            defaults.removeObjectForKey(KEY_REFRESH)
            defaults.removeObjectForKey(KEY_EXPIRES_AT)
            return
        }
        val keychainOk = keychainWrite(ACCOUNT_ACCESS, tokens.accessToken) &&
            keychainWrite(ACCOUNT_REFRESH, tokens.refreshToken?.takeIf { it.isNotBlank() }) &&
            keychainWrite(ACCOUNT_EXPIRES, tokens.expiresAtMs.toString())
        if (keychainOk) {
            // Migrate away from legacy plaintext defaults.
            defaults.removeObjectForKey(KEY_ACCESS)
            defaults.removeObjectForKey(KEY_REFRESH)
            defaults.removeObjectForKey(KEY_EXPIRES_AT)
        } else {
            defaults.setObject(tokens.accessToken, forKey = KEY_ACCESS)
            if (tokens.refreshToken.isNullOrBlank()) defaults.removeObjectForKey(KEY_REFRESH)
            else defaults.setObject(tokens.refreshToken, forKey = KEY_REFRESH)
            defaults.setObject(tokens.expiresAtMs.toString(), forKey = KEY_EXPIRES_AT)
        }
    }

    private companion object {
        const val SERVICE = "com.beykus.beygram.kmp.yandex"
        const val ACCOUNT_ACCESS = "access_token"
        const val ACCOUNT_REFRESH = "refresh_token"
        const val ACCOUNT_EXPIRES = "expires_at_ms"
        const val KEY_ACCESS = "com.beykus.beygram.kmp.yandex.access_token"
        const val KEY_REFRESH = "com.beykus.beygram.kmp.yandex.refresh_token"
        const val KEY_EXPIRES_AT = "com.beykus.beygram.kmp.yandex.expires_at_ms"
    }
}

@Composable
internal actual fun rememberPlatformYandexTokensStore(): YandexTokensStore =
    remember { IosYandexTokensStore() }
