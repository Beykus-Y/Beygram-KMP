package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * Shared desktop config directory, aligned with [com.beykus.beygram.kmp.WindowsSession]:
 * `%APPDATA%\BeyGram-KMP` on Windows (fallback `~/.beygram-kmp`), `~/.beygram-kmp` elsewhere.
 */
internal fun desktopConfigDirectory(): File {
    val windows = System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)
    if (windows) {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
        if (appData != null) return File(appData, "BeyGram-KMP")
    }
    return File(System.getProperty("user.home"), ".beygram-kmp")
}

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
            storeFile.absoluteFile.parentFile?.mkdirs()
            val props = Properties().apply {
                setProperty(KEY_SIZE_LIMIT, next.sizeLimit.name)
                setProperty(KEY_RETENTION, next.retention.name)
            }
            val parent = storeFile.absoluteFile.parentFile
            val temp = Files.createTempFile(parent.toPath(), ".storage-settings-", ".tmp")
            try {
                Files.newOutputStream(temp).use { props.store(it, null) }
                try {
                    Files.move(temp, storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp, storeFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } finally {
                Files.deleteIfExists(temp)
            }
        }
        if (saved.isFailure) {
            return Result.failure(saved.exceptionOrNull() ?: IllegalStateException("Не удалось сохранить настройки хранилища"))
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
    val sanitized = scopeId.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "default" }
    val dir = desktopConfigDirectory()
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
