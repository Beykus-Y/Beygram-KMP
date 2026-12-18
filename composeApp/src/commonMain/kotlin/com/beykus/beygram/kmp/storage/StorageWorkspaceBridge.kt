package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.storage.StorageSettingsScreen
import com.beykus.beygram.kmp.ui.storage.UiStorageActions
import com.beykus.beygram.kmp.ui.storage.UiStorageCategory
import com.beykus.beygram.kmp.ui.storage.UiStorageLabels
import com.beykus.beygram.kmp.ui.storage.UiStorageRetention
import com.beykus.beygram.kmp.ui.storage.UiStorageSizeLimit
import com.beykus.beygram.kmp.ui.storage.UiStorageState
import com.beykus.beygram.kmp.ui.storage.UiStorageUsage

@Composable
expect fun rememberPlatformStorageSettingsStore(scopeId: String = "default"): StorageSettingsStore

/**
 * Drop-in Compose bridge wiring [StorageRepository], [StorageSettingsStore], [StorageController],
 * and [StorageSettingsScreen].
 */
@Composable
fun StorageSettingsWorkspaceScreen(
    repository: StorageRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    scopeId: String = "default",
    labels: UiStorageLabels = UiStorageLabels.Russian,
) {
    val scope = rememberCoroutineScope()
    val store = rememberPlatformStorageSettingsStore(scopeId)
    val controller = remember(repository, store) { StorageController(repository, store, scope) }
    val settings by controller.settings.collectAsState()

    LaunchedEffect(controller) { controller.refresh() }

    StorageSettingsScreen(
        state = controller.toUiState(settings),
        actions = UiStorageActions(
            onBack = onBack,
            onRefresh = controller::refresh,
            onToggleCategory = { controller.toggle(it.toDomain()) },
            onClearSelected = { controller.clear(controller.selected) },
            onClearAll = { controller.clear(controller.usage?.categoriesWithFiles().orEmpty()) },
            onSelectSizeLimit = { limit ->
                controller.changeSettings { it.copy(sizeLimit = limit.toDomain()) }
            },
            onSelectRetention = { retention ->
                controller.changeSettings { it.copy(retention = retention.toDomain()) }
            },
        ),
        modifier = modifier,
        labels = labels,
    )
}

internal fun StorageController.toUiState(settings: StoragePolicySettings): UiStorageState {
    val currentUsage = usage
    val uiUsage = currentUsage?.let { loaded ->
        val mapped = loaded.bytesByCategory.mapKeys { (category, _) -> category.toUi() }
        val selectedBytes = selected.sumOf { loaded.bytes(it) }
        UiStorageUsage(
            bytesByCategory = mapped,
            databaseBytes = loaded.databaseBytes,
            uploadBytes = loaded.uploadBytes,
            formattedByCategory = UiStorageCategory.entries.associateWith { cat ->
                formatStorageSize(mapped[cat] ?: 0L)
            },
            formattedTotal = formatStorageSize(loaded.totalBytes),
            formattedDatabase = formatStorageSize(loaded.databaseBytes),
            formattedUploads = formatStorageSize(loaded.uploadBytes),
            formattedSelected = formatStorageSize(selectedBytes),
            formattedFreed = freedBytes?.let(::formatStorageSize),
        )
    }
    return UiStorageState(
        usage = uiUsage,
        selected = selected.mapTo(mutableSetOf()) { it.toUi() },
        loading = loading,
        usageStale = usageStale,
        cleaningProgress = cleaningProgress,
        applying = applying,
        busy = busy,
        policyControlsEnabled = policyControlsEnabled,
        sizeLimit = settings.sizeLimit.toUi(),
        retention = settings.retention.toUi(),
        error = error,
    )
}

private fun StorageCategory.toUi(): UiStorageCategory = when (this) {
    StorageCategory.Photos -> UiStorageCategory.Photos
    StorageCategory.Videos -> UiStorageCategory.Videos
    StorageCategory.Files -> UiStorageCategory.Files
    StorageCategory.VoiceAndVideoNotes -> UiStorageCategory.VoiceAndVideoNotes
    StorageCategory.Music -> UiStorageCategory.Music
    StorageCategory.Stickers -> UiStorageCategory.Stickers
    StorageCategory.Other -> UiStorageCategory.Other
}

private fun UiStorageCategory.toDomain(): StorageCategory = when (this) {
    UiStorageCategory.Photos -> StorageCategory.Photos
    UiStorageCategory.Videos -> StorageCategory.Videos
    UiStorageCategory.Files -> StorageCategory.Files
    UiStorageCategory.VoiceAndVideoNotes -> StorageCategory.VoiceAndVideoNotes
    UiStorageCategory.Music -> StorageCategory.Music
    UiStorageCategory.Stickers -> StorageCategory.Stickers
    UiStorageCategory.Other -> StorageCategory.Other
}

private fun StorageSizeLimit.toUi(): UiStorageSizeLimit = when (this) {
    StorageSizeLimit.OneGigabyte -> UiStorageSizeLimit.OneGigabyte
    StorageSizeLimit.TwoGigabytes -> UiStorageSizeLimit.TwoGigabytes
    StorageSizeLimit.FiveGigabytes -> UiStorageSizeLimit.FiveGigabytes
    StorageSizeLimit.TenGigabytes -> UiStorageSizeLimit.TenGigabytes
    StorageSizeLimit.Unlimited -> UiStorageSizeLimit.Unlimited
}

private fun UiStorageSizeLimit.toDomain(): StorageSizeLimit = when (this) {
    UiStorageSizeLimit.OneGigabyte -> StorageSizeLimit.OneGigabyte
    UiStorageSizeLimit.TwoGigabytes -> StorageSizeLimit.TwoGigabytes
    UiStorageSizeLimit.FiveGigabytes -> StorageSizeLimit.FiveGigabytes
    UiStorageSizeLimit.TenGigabytes -> StorageSizeLimit.TenGigabytes
    UiStorageSizeLimit.Unlimited -> StorageSizeLimit.Unlimited
}

private fun StorageRetention.toUi(): UiStorageRetention = when (this) {
    StorageRetention.ThreeDays -> UiStorageRetention.ThreeDays
    StorageRetention.Week -> UiStorageRetention.Week
    StorageRetention.Month -> UiStorageRetention.Month
    StorageRetention.Forever -> UiStorageRetention.Forever
}

private fun UiStorageRetention.toDomain(): StorageRetention = when (this) {
    UiStorageRetention.ThreeDays -> StorageRetention.ThreeDays
    UiStorageRetention.Week -> StorageRetention.Week
    UiStorageRetention.Month -> StorageRetention.Month
    UiStorageRetention.Forever -> StorageRetention.Forever
}
