package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class StorageController(
    private val repository: StorageRepository,
    private val scope: CoroutineScope,
) {
    var usage: StorageUsage? by mutableStateOf(null)
        private set
    var loading: Boolean by mutableStateOf(true)
        private set
    var error: String? by mutableStateOf(null)
        private set
    private var loadingNow = false

    fun refresh() {
        if (loadingNow || repository.cleanup.value.inFlight) return
        loadingNow = true
        loading = true
        error = null
        scope.launch {
            try {
                repository.storageUsage().fold(
                    onSuccess = { usage = it },
                    onFailure = { showUnavailable() },
                )
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                showUnavailable()
            } finally {
                loadingNow = false
                loading = false
            }
        }
    }

    fun clearConfirmed() {
        val currentUsage = usage ?: return
        if (loading || error != null || currentUsage.clearableStickerBytes <= 0L ||
            repository.cleanup.value.inFlight) return
        repository.clearDownloadedStickers(currentUsage.accountId)
    }

    private fun showUnavailable() {
        usage = null
        error = "Could not read storage usage."
    }
}
