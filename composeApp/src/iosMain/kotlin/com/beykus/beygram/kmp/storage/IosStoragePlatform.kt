package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class IosStorageSettingsStore : StorageSettingsStore {
    private val _settings = MutableStateFlow(StoragePolicySettings())
    override val settings: StateFlow<StoragePolicySettings> = _settings.asStateFlow()

    override fun update(
        transform: (StoragePolicySettings) -> StoragePolicySettings,
    ): Result<StoragePolicySettings> {
        val next = transform(_settings.value)
        _settings.value = next
        return Result.success(next)
    }
}

actual fun createStorageSettingsStore(scopeId: String): StorageSettingsStore = IosStorageSettingsStore()

@Composable
actual fun rememberPlatformStorageSettingsStore(scopeId: String): StorageSettingsStore =
    remember(scopeId) { createStorageSettingsStore(scopeId) }

actual fun computeLocalUploadBytes(databaseDirectory: String): Long = 0L
