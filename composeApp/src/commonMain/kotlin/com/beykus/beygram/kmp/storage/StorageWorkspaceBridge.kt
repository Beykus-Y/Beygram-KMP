package com.beykus.beygram.kmp.storage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.storage.StorageSettingsScreen
import com.beykus.beygram.kmp.ui.storage.UiStorageActions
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
        LaunchedEffect(controller) { controller.refresh() }

        StorageSettingsScreen(
            state = UiStorageState(
                usage = controller.usage?.let { usage ->

                    UiStorageUsage(
                        formattedTotal = formatStorageSize(usage.totalBytes),
                        formattedMedia = formatStorageSize(usage.mediaBytes),
                        formattedDatabase = formatStorageSize(usage.databaseBytes),
                        formattedLanguagePacks = formatStorageSize(usage.languagePackBytes),
                        formattedLogs = formatStorageSize(usage.logBytes),
                        fileCount = usage.fileCount,
                    )
                },
                loading = controller.loading,
                error = controller.error,
            ),
            actions = UiStorageActions(
                onBack = onBack,
                onRefresh = controller::refresh,
            ),
            modifier = modifier,
            labels = labels,
        )
    }
}
