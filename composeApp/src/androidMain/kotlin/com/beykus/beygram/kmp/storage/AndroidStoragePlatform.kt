package com.beykus.beygram.kmp.storage

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

@Volatile
private var sharedAppContext: Context? = null

/**
 * Ported 1-to-1 from BeyGram's `StorageSettingsStore` (SharedPreferences + synchronous commit & rollback).
 * Each [scopeId] gets its own SharedPreferences file so multiple accounts/profiles keep independent policies.
 */
class AndroidStorageSettingsStore private constructor(
    context: Context,
    scopeId: String,
) : StorageSettingsStore {
    private val preferences = context.getSharedPreferences("$PREFERENCES-$scopeId", Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(readSettings())
    override val settings: StateFlow<StoragePolicySettings> = _settings.asStateFlow()

    @Synchronized
    override fun update(
        transform: (StoragePolicySettings) -> StoragePolicySettings,
    ): Result<StoragePolicySettings> {
        val previous = _settings.value
        val next = transform(previous)
        val saved = preferences.edit()
            .putString(KEY_SIZE_LIMIT, next.sizeLimit.name)
            .putString(KEY_RETENTION, next.retention.name)
            .commit()
        if (!saved) {
            preferences.edit()
                .putString(KEY_SIZE_LIMIT, previous.sizeLimit.name)
                .putString(KEY_RETENTION, previous.retention.name)
                .commit()
            return Result.failure(IllegalStateException("Не удалось сохранить настройки хранилища"))
        }
        _settings.value = next
        return Result.success(next)
    }

    private fun readSettings(): StoragePolicySettings {
        val defaults = StoragePolicySettings()
        return StoragePolicySettings(
            sizeLimit = preferences.getString(KEY_SIZE_LIMIT, null).enumOr(defaults.sizeLimit),
            retention = preferences.getString(KEY_RETENTION, null).enumOr(defaults.retention),
        )
    }

    private inline fun <reified T : Enum<T>> String?.enumOr(fallback: T): T =
        this?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } } ?: fallback

    companion object {
        private const val PREFERENCES = "storage-settings"
        private const val KEY_SIZE_LIMIT = "size_limit"
        private const val KEY_RETENTION = "retention"

        private val instances = mutableMapOf<String, AndroidStorageSettingsStore>()

        private fun sanitize(scopeId: String): String =
            scopeId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }

        fun getInstance(context: Context, scopeId: String = "default"): AndroidStorageSettingsStore {
            val app = context.applicationContext
            sharedAppContext = app
            val key = sanitize(scopeId)
            return synchronized(this) {
                instances.getOrPut(key) { AndroidStorageSettingsStore(app, key) }
            }
        }
    }
}

internal class InMemoryStorageSettingsStore(
    initial: StoragePolicySettings = StoragePolicySettings(),
) : StorageSettingsStore {
    private val _settings = MutableStateFlow(initial)
    override val settings: StateFlow<StoragePolicySettings> = _settings.asStateFlow()

    @Synchronized
    override fun update(
        transform: (StoragePolicySettings) -> StoragePolicySettings,
    ): Result<StoragePolicySettings> {
        val next = transform(_settings.value)
        _settings.value = next
        return Result.success(next)
    }
}

actual fun createStorageSettingsStore(scopeId: String): StorageSettingsStore {
    val context = sharedAppContext ?: return InMemoryStorageSettingsStore()
    return AndroidStorageSettingsStore.getInstance(context, scopeId)
}

@Composable
actual fun rememberPlatformStorageSettingsStore(scopeId: String): StorageSettingsStore {
    val context = LocalContext.current.applicationContext
    return remember(context, scopeId) { AndroidStorageSettingsStore.getInstance(context, scopeId) }
}

actual fun computeLocalUploadBytes(databaseDirectory: String): Long {
    if (databaseDirectory.isBlank()) return 0L
    val uploadsDir = File(File(databaseDirectory).parentFile ?: File(databaseDirectory), "uploads")
    if (!uploadsDir.isDirectory) return 0L
    return uploadsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
