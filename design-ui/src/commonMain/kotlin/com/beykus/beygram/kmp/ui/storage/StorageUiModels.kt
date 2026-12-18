package com.beykus.beygram.kmp.ui.storage

import androidx.compose.runtime.Immutable

enum class UiStorageCategory { Photos, Videos, Files, VoiceAndVideoNotes, Music, Stickers, Other }

@Immutable
data class UiStorageUsage(
    val formattedByCategory: Map<UiStorageCategory, String>,
    val formattedTotal: String,
    val formattedDatabase: String,
    val canClearStickers: Boolean = false,
)

@Immutable
data class UiStorageState(
    val usage: UiStorageUsage? = null,
    val loading: Boolean = true,
    val busy: Boolean = false,
    val error: String? = null,
    val status: String? = null,
)

@Immutable
data class UiStorageActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onConfirmClearStickers: () -> Unit = {},
)

@Immutable
data class UiStorageLabels(
    val screenTitle: String = "Storage and Cache",
    val backLabel: String = "Back",
    val usageTitle: String = "Telegram storage on this device",
    val loadingLabel: String = "Calculating storage…",
    val refreshLabel: String = "Refresh",
    val databaseTitle: String = "Local database and logs",
    val clearLabel: String = "Clear cached stickers",
    val clearTitle: String = "Clear downloaded stickers?",
    val clearBody: String = "Older downloaded sticker files will be removed now. Telegram can download them again. Messages, uploads, and other files won't be removed.",
    val clearConfirm: String = "Clear stickers",
    val cancel: String = "Cancel",
    val clearing: String = "Clearing downloaded stickers…",
    val footnote: String = "Other categories are shown for information. This screen does not delete messages, uploads or other media.",
    val categoryNames: Map<UiStorageCategory, String> = mapOf(
        UiStorageCategory.Photos to "Photos",
        UiStorageCategory.Videos to "Videos",
        UiStorageCategory.Files to "Documents & Files",
        UiStorageCategory.VoiceAndVideoNotes to "Voice & Video Notes",
        UiStorageCategory.Music to "Music",
        UiStorageCategory.Stickers to "Stickers",
        UiStorageCategory.Other to "Other",
    ),
) {
    companion object {
        val English = UiStorageLabels()
    }
}
