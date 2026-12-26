package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * State controller for Storage & Cache Management, ported 1-to-1 from BeyGram's `StorageSettingsViewModel`.
 * Handles load/policy generation guards, reconciliation lock after deletes, and user selection preservation.
 */
class StorageController(
    private val repository: StorageRepository,
    private val store: StorageSettingsStore,
    private val scope: CoroutineScope,
) {
    val settings: StateFlow<StoragePolicySettings> = store.settings

    var usage: StorageUsage? by mutableStateOf(null)
        private set
    var loading: Boolean by mutableStateOf(true)
        private set
    var usageStale: Boolean by mutableStateOf(false)
        private set
    var selected: Set<StorageCategory> by mutableStateOf(emptySet())
        private set
    var cleaningProgress: Float? by mutableStateOf(null)
        private set
    private var pendingChanges by mutableIntStateOf(0)
    var freedBytes: Long? by mutableStateOf(null)
        private set
    var error: String? by mutableStateOf(null)
        private set

    private var loadGeneration = 0
    private var policyGeneration = 0
    private var reconciling by mutableStateOf(false)
    private var selectionTouched = false

    val applying: Boolean get() = pendingChanges > 0
    val busy: Boolean get() = cleaningProgress != null || applying || reconciling
    val policyControlsEnabled: Boolean get() = cleaningProgress == null && !reconciling

    fun refresh() {
        if (busy) return
        error = null
        scope.launch { loadUsage() }
    }

    fun toggle(category: StorageCategory) {
        if (busy || loading || usageStale) return
        selectionTouched = true
        selected = if (category in selected) selected - category else selected + category
    }

    fun clear(categories: Set<StorageCategory>) {
        if (busy || loading || usageStale || categories.isEmpty()) return
        val snapshot = categories.toSet()
        error = null
        freedBytes = null
        cleaningProgress = 0f
        loadGeneration++
        loading = false
        usageStale = usage != null
        scope.launch {
            try {
                repository.clearStorage(snapshot) { done, total ->
                    cleaningProgress = if (total == 0) 1f else done.toFloat() / total
                }
                    .onSuccess {
                        freedBytes = it
                        store.onStorageCleared()
                    }
                    .onFailure { err -> error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось очистить хранилище" }
            } catch (c: CancellationException) {
                throw c
            } catch (err: Throwable) {
                error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось очистить хранилище"
            } finally {
                reconciling = true
                cleaningProgress = null
                try {
                    loadUsage()
                } finally {
                    reconciling = false
                }
            }
        }
    }

    fun changeSettings(transform: (StoragePolicySettings) -> StoragePolicySettings) {
        if (!policyControlsEnabled) return
        if (store.update(transform).isFailure) {
            policyGeneration++
            error = "Не удалось сохранить настройки хранилища"
            return
        }
        error = null
        if (!applying) freedBytes = null
        pendingChanges++
        val generation = ++policyGeneration
        loadGeneration++
        loading = false
        usageStale = usage != null
        scope.launch {
            try {
                repository.applyCachePolicy(store.settings.value.policy())
                    .onSuccess { bytes ->
                        if (generation == policyGeneration) error = null
                        if (bytes > 0L) freedBytes = (freedBytes ?: 0L) + bytes
                    }
                    .onFailure { err ->
                        if (generation == policyGeneration) {
                            error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось применить политику кэша"
                        }
                    }
            } catch (c: CancellationException) {
                throw c
            } catch (err: Throwable) {
                if (generation == policyGeneration) {
                    error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось применить политику кэша"
                }
            } finally {
                pendingChanges--
                if (!applying) {
                    reconciling = true
                    try {
                        loadUsage()
                    } finally {
                        reconciling = false
                    }
                }
            }
        }
    }

    private suspend fun loadUsage() {
        val generation = ++loadGeneration
        loading = true
        if (usage != null) usageStale = true
        try {
            repository.storageUsage()
                .onSuccess { loaded ->
                    if (generation != loadGeneration) return@onSuccess
                    usage = loaded
                    usageStale = false
                    selected = reconcileSelection(loaded)
                }
                .onFailure { err ->
                    if (generation == loadGeneration) {
                        error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось получить размер хранилища"
                    }
                }
        } catch (c: CancellationException) {
            throw c
        } catch (err: Throwable) {
            if (generation == loadGeneration) {
                error = err.message?.takeIf { it.isNotBlank() } ?: "Не удалось получить размер хранилища"
            }
        } finally {
            if (generation == loadGeneration) loading = false
        }
    }

    private fun reconcileSelection(loaded: StorageUsage): Set<StorageCategory> {
        val available = loaded.categoriesWithFiles()
        return if (selectionTouched) selected.intersect(available) else available
    }
}
