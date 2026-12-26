@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)

package com.beykus.beygram.kmp.proxy

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSDataWritingAtomic
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSURL
import platform.Foundation.NSURLIsExcludedFromBackupKey
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.posix.memcpy
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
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
 * Minimal Keychain wrapper for proxy settings and secrets.
 * Needs an iOS compile check on macOS (Kotlin/Native platform.Security interop cannot be compiled on Windows).
 */
internal object IosKeychain {
    private const val SERVICE = "com.beykus.beygram.kmp.proxy"

    fun read(account: String): String? = memScoped {
        val query = CFBridgingRetain(
            mapOf<Any?, Any?>(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to SERVICE,
                kSecAttrAccount to account,
                kSecReturnData to kCFBooleanTrue,
                kSecMatchLimit to kSecMatchLimitOne,
            ),
        ) as? CFDictionaryRef ?: return@memScoped null
        try {
            val result = alloc<CFTypeRefVar>()
            val status = SecItemCopyMatching(query, result.ptr)
            if (status != errSecSuccess) return@memScoped null
            val data = result.value?.let { CFBridgingRelease(it) as? NSData } ?: return@memScoped null
            data.toByteArray().decodeToString()
        } finally {
            CFRelease(query)
        }
    }

    fun write(account: String, value: String): Boolean {
        delete(account)
        val data = value.encodeToByteArray().toNSData()
        val attributes = CFBridgingRetain(
            mapOf<Any?, Any?>(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to SERVICE,
                kSecAttrAccount to account,
                kSecValueData to data,
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            ),
        ) as? CFDictionaryRef ?: return false
        return try {
            SecItemAdd(attributes, null) == errSecSuccess
        } finally {
            CFRelease(attributes)
        }
    }

    fun delete(account: String) {
        val query = CFBridgingRetain(
            mapOf<Any?, Any?>(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to SERVICE,
                kSecAttrAccount to account,
            ),
        ) as? CFDictionaryRef ?: return
        try {
            SecItemDelete(query)
        } finally {
            CFRelease(query)
        }
    }
}

/**
 * File storage for mihomo profiles/settings outside NSUserDefaults (so large profiles never land in
 * iCloud backups). Files live in Application Support, are excluded from backup and get file protection.
 * Needs an iOS compile check on macOS.
 */
internal object IosProfileFiles {
    private const val DIRECTORY_NAME = "BeyGramMihomo"

    fun directoryPath(): String {
        val manager = NSFileManager.defaultManager
        val base = manager.URLForDirectory(
            NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )?.path ?: error("Application Support недоступен")
        val dir = "$base/$DIRECTORY_NAME"
        if (!manager.fileExistsAtPath(dir)) {
            manager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
        }
        return dir
    }

    fun readText(path: String): String? {
        val manager = NSFileManager.defaultManager
        if (!manager.fileExistsAtPath(path)) return null
        val data = manager.contentsAtPath(path) ?: return null
        return runCatching { data.toByteArray().decodeToString() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun writeText(path: String, content: String): Boolean {
        val data = content.encodeToByteArray().toNSData()
        val written = runCatching { data.writeToFile(path, options = NSDataWritingAtomic, error = null) }.getOrDefault(false)
        val ok = written || NSFileManager.defaultManager.createFileAtPath(path, contents = data, attributes = null)
        if (!ok) return false
        protectFile(path)
        return true
    }

    fun delete(path: String) {
        runCatching { NSFileManager.defaultManager.removeItemAtPath(path, error = null) }
    }

    private fun protectFile(path: String) {
        runCatching {
            NSFileManager.defaultManager.setAttributes(
                mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication),
                ofItemAtPath = path,
                error = null,
            )
        }
        runCatching {
            val url = NSURL.fileURLWithPath(path)
            url.setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
        }
    }
}

internal fun NSData.toByteArray(): ByteArray {
    if (length == 0uL) return ByteArray(0)
    require(length <= Int.MAX_VALUE.toULong()) { "NSData exceeds Kotlin byte array capacity" }
    val bytes = ByteArray(length.toInt())
    bytes.usePinned { pinned -> memcpy(pinned.addressOf(0), this.bytes, length) }
    return bytes
}

internal fun ByteArray.toNSData(): NSData {
    if (isEmpty()) return NSData()
    return usePinned { pinned -> NSData.create(bytes = pinned.addressOf(0), length = size.toULong()) }
}
