package com.beykus.beygram.kmp.ui.storage

import androidx.compose.runtime.Immutable

@Immutable
data class UiStorageUsage(
    val formattedTotal: String,
    val formattedMedia: String,
    val formattedDatabase: String,
    val formattedLanguagePacks: String,
    val formattedLogs: String,
    val fileCount: Int,
)

@Immutable
data class UiStorageState(
    val usage: UiStorageUsage? = null,
    val loading: Boolean = true,
    val error: String? = null,
)

@Immutable
data class UiStorageActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
)

@Immutable
data class UiStorageLabels(
    val screenTitle: String = "Storage and Cache",
    val backLabel: String = "Back",
    val usageTitle: String = "Telegram storage on this device",
    val loadingLabel: String = "Calculating storage…",
    val refreshLabel: String = "Refresh",
    val mediaTitle: String = "Cached files",
    val databaseTitle: String = "Local database",
    val languageTitle: String = "Language data",
    val logTitle: String = "Logs",
    val countTitle: String = "Cached file count",
    val footnote: String = "These are Telegram's estimates and can lag behind disk usage. Cleanup is not available here. This screen does not delete anything.",
) {
    companion object {
        val English = UiStorageLabels()
    }
}
