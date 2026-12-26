package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSRecursiveLock

internal class IosStorageSettingsStore(private val scopeId: String) : StorageSettingsStore {
    private val defaults get() = NSUserDefaults.standardUserDefaults
    private val _settings = MutableStateFlow(readSettings())
    override val settings: StateFlow<StoragePolicySettings> = _settings.asStateFlow()

    // A real native recursive mutex keeps read-transform-persist-publication
    // atomic for this store, matching JVM's synchronized/reentrant contract.
    private val updateLock = NSRecursiveLock()

    override fun update(
        transform: (StoragePolicySettings) -> StoragePolicySettings,
    ): Result<StoragePolicySettings> {
        updateLock.lock()
        try {
            val next = transform(_settings.value)
            defaults.setObject(next.sizeLimit.name, forKey = key("size_limit"))
            defaults.setObject(next.retention.name, forKey = key("retention"))
            _settings.value = next
            return Result.success(next)
        } finally {
            updateLock.unlock()
        }
    }

    private fun key(name: String): String = "beygram.storage-settings.$scopeId.$name"

    private fun readSettings(): StoragePolicySettings {
        val fallback = StoragePolicySettings()
        val sizeRaw = defaults.stringForKey(key("size_limit"))
        val retentionRaw = defaults.stringForKey(key("retention"))
        val sizeLimit = StorageSizeLimit.entries.firstOrNull { it.name == sizeRaw } ?: fallback.sizeLimit
        val retention = StorageRetention.entries.firstOrNull { it.name == retentionRaw } ?: fallback.retention
        return StoragePolicySettings(sizeLimit = sizeLimit, retention = retention)
    }
}

actual fun createStorageSettingsStore(scopeId: String): StorageSettingsStore =
    IosStorageSettingsStore(scopeId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" })

@Composable
actual fun rememberPlatformStorageSettingsStore(scopeId: String): StorageSettingsStore =
    remember(scopeId) { createStorageSettingsStore(scopeId) }

actual fun computeLocalUploadBytes(databaseDirectory: String): Long = 0L
