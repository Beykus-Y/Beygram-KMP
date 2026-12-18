package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Properties

internal class DesktopStorageSettingsStore(
    private val storeFile: File,
) : StorageSettingsStore {
    private val _settings = MutableStateFlow(readSettings())
    override val settings: StateFlow<StoragePolicySettings> = _settings.asStateFlow()

    @Synchronized
    override fun update(
        transform: (StoragePolicySettings) -> StoragePolicySettings,
    ): Result<StoragePolicySettings> {
        val previous = _settings.value
        val next = transform(previous)
        val saved = runCatching {
            storeFile.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty(KEY_SIZE_LIMIT, next.sizeLimit.name)
                setProperty(KEY_RETENTION, next.retention.name)
            }
            storeFile.outputStream().use { props.store(it, null) }
        }
        if (saved.isFailure) {
            return Result.failure(saved.exceptionOrNull() ?: IllegalStateException("Could not save storage settings"))
        }
        _settings.value = next
        return Result.success(next)
    }

    private fun readSettings(): StoragePolicySettings {
        val defaults = StoragePolicySettings()
        if (!storeFile.isFile) return defaults
        val props = Properties()
        runCatching { storeFile.inputStream().use { props.load(it) } }
        return StoragePolicySettings(
            sizeLimit = props.getProperty(KEY_SIZE_LIMIT).enumOr(defaults.sizeLimit),
            retention = props.getProperty(KEY_RETENTION).enumOr(defaults.retention),
        )
    }

    private inline fun <reified T : Enum<T>> String?.enumOr(fallback: T): T =
        this?.let { raw -> enumValues<T>().firstOrNull { it.name == raw } } ?: fallback

    private companion object {
        const val KEY_SIZE_LIMIT = "size_limit"
        const val KEY_RETENTION = "retention"
    }
}

actual fun createStorageSettingsStore(scopeId: String): StorageSettingsStore {
    val sanitized = scopeId.replace(Regex("[^A-Za-z0-9._-]"), "_")
    val dir = File(System.getProperty("user.home"), ".beygram")
    return DesktopStorageSettingsStore(File(dir, "storage-settings-$sanitized.properties"))
}

@Composable
actual fun rememberPlatformStorageSettingsStore(scopeId: String): StorageSettingsStore =
    remember(scopeId) { createStorageSettingsStore(scopeId) }

actual fun computeLocalUploadBytes(databaseDirectory: String): Long {
    if (databaseDirectory.isBlank()) return 0L
    val uploadsDir = File(File(databaseDirectory).parentFile ?: File(databaseDirectory), "uploads")
    if (!uploadsDir.isDirectory) return 0L
    return uploadsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}
