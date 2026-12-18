package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.storage.StorageSettingsScreen
import com.beykus.beygram.kmp.ui.storage.UiStorageActions
import com.beykus.beygram.kmp.ui.storage.UiStorageCategory
import com.beykus.beygram.kmp.ui.storage.UiStorageLabels
import com.beykus.beygram.kmp.ui.storage.UiStorageState
import com.beykus.beygram.kmp.ui.storage.UiStorageUsage

/** Mount under the current authorized account, not in onboarding, music or the conversation. */
@Composable
fun StorageSettingsWorkspaceScreen(
    repository: StorageRepository,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    labels: UiStorageLabels = UiStorageLabels.English,
) {
    key(repository) {
        val scope = rememberCoroutineScope()
        val controller = remember { StorageController(repository, scope) }
        val state by repository.cleanup.collectAsState()
        LaunchedEffect(controller, state) { if (!state.inFlight) controller.refresh() }

        StorageSettingsScreen(
            state = UiStorageState(
                usage = controller.usage?.let { usage ->
                    val categoryValues = usage.bytesByCategory.mapKeys { (category, _) ->
                        UiStorageCategory.valueOf(category.name)
                    }
                    UiStorageUsage(
                        formattedByCategory = UiStorageCategory.entries.associateWith { category ->
                            formatStorageSize(categoryValues[category] ?: 0L)
                        },
                        formattedTotal = formatStorageSize(usage.totalBytes),
                        formattedDatabase = formatStorageSize(usage.databaseBytes),
                        canClearStickers = usage.clearableStickerBytes > 0L,
                    )
                },
                loading = controller.loading,
                busy = state.inFlight,
                error = controller.error,
                status = when (state) {
                    CacheCleanup.TakingLonger -> "Telegram is still clearing cached stickers."
                    CacheCleanup.Unavailable -> "Could not verify cleanup. Check the current storage usage."
                    else -> null
                },
            ),
            actions = UiStorageActions(
                onBack = onBack,
                onRefresh = controller::refresh,
                onConfirmClearStickers = controller::clearConfirmed,
            ),
            modifier = modifier,
            labels = labels,
        )
    }
}
