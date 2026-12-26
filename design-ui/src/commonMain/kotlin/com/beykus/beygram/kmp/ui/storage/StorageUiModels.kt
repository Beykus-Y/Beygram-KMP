package com.beykus.beygram.kmp.ui.storage

import androidx.compose.runtime.Immutable

enum class UiStorageCategory {
    Photos,
    Videos,
    Files,
    VoiceAndVideoNotes,
    Music,
    Stickers,
    Other,
}

enum class UiStorageSizeLimit(val gigabytes: Int?) {
    OneGigabyte(1),
    TwoGigabytes(2),
    FiveGigabytes(5),
    TenGigabytes(10),
    Unlimited(null),
}

enum class UiStorageRetention(val days: Int?) {
    ThreeDays(3),
    Week(7),
    Month(30),
    Forever(null),
}

@Immutable
data class UiStorageUsage(
    val bytesByCategory: Map<UiStorageCategory, Long>,
    val databaseBytes: Long,
    val uploadBytes: Long = 0L,
    val formattedByCategory: Map<UiStorageCategory, String> = emptyMap(),
    val formattedTotal: String = "0 B",
    val formattedDatabase: String = "0 B",
    val formattedUploads: String = "0 B",
    val formattedSelected: String = "0 B",
    val formattedFreed: String? = null,
) {
    val filesBytes: Long get() = bytesByCategory.values.sum()
    val totalBytes: Long get() = filesBytes + databaseBytes + uploadBytes
    fun bytes(category: UiStorageCategory): Long = bytesByCategory[category] ?: 0L
}

@Immutable
data class UiStorageState(
    val usage: UiStorageUsage? = null,
    val selected: Set<UiStorageCategory> = emptySet(),
    val loading: Boolean = true,
    val usageStale: Boolean = false,
    val cleaningProgress: Float? = null,
    val applying: Boolean = false,
    val busy: Boolean = false,
    val policyControlsEnabled: Boolean = true,
    val sizeLimit: UiStorageSizeLimit = UiStorageSizeLimit.TenGigabytes,
    val retention: UiStorageRetention = UiStorageRetention.Forever,
    val error: String? = null,
)

@Immutable
data class UiStorageActions(
    val onBack: () -> Unit = {},
    val onRefresh: () -> Unit = {},
    val onToggleCategory: (UiStorageCategory) -> Unit = {},
    val onClearSelected: () -> Unit = {},
    val onClearAll: () -> Unit = {},
    val onSelectSizeLimit: (UiStorageSizeLimit) -> Unit = {},
    val onSelectRetention: (UiStorageRetention) -> Unit = {},
)

@Immutable
data class UiStorageLabels(
    val screenTitle: String = "Storage and Cache",
    val backLabel: String = "Back",
    val usageTitle: String = "Storage usage",
    val loadingLabel: String = "Calculating storage…",
    val staleLabel: String = "Could not refresh storage sizes",
    val retryLabel: String = "Retry",
    val uploadsTitle: String = "Pending uploads",
    val uploadsDetail: String = "Local copies created while sending media",
    val databaseTitle: String = "Local database",
    val databaseDetail: String = "Messages & chat index (never removed by cache cleanup)",
    val selectedSizePrefix: String = "Selected cache:",
    val clearSelectedLabel: String = "Clear Selected",
    val clearAllLabel: String = "Clear All Cache",
    val clearSelectedTitle: String = "Clear selected categories?",
    val clearAllTitle: String = "Clear all cached media?",
    val clearConfirmText: String = "Cached files will be removed from this device. Your messages remain in Telegram and can be re-downloaded later.",
    val clearConfirmButton: String = "Clear",
    val cancelButton: String = "Cancel",
    val freeingPrefix: String = "Clearing cache:",
    val freedPrefix: String = "Freed:",
    val limitTitle: String = "Maximum cache size",
    val limitDetail: String = "Older cached files are automatically evicted once usage exceeds this limit.",
    val retentionTitle: String = "Keep media",
    val retentionDetail: String = "Cached files unused longer than this duration are removed automatically.",
    val footnote: String = "Clearing cache never deletes messages, contacts, or cloud media.",
    val unlimitedLabel: String = "Unlimited",
    val foreverLabel: String = "Forever",
    val categoryNames: Map<UiStorageCategory, String> = mapOf(
        UiStorageCategory.Photos to "Photos",
        UiStorageCategory.Videos to "Videos",
        UiStorageCategory.Files to "Documents & Files",
        UiStorageCategory.VoiceAndVideoNotes to "Voice & Video Notes",
        UiStorageCategory.Music to "Music",
        UiStorageCategory.Stickers to "Stickers",
        UiStorageCategory.Other to "Other",
    ),
    val gigabytesSuffix: String = "GB",
    val retentionThreeDays: String = "3 days",
    val retentionWeek: String = "1 week",
    val retentionMonth: String = "1 month",
) {
    fun sizeLimitLabel(limit: UiStorageSizeLimit): String =
        limit.gigabytes?.let { "$it $gigabytesSuffix" } ?: unlimitedLabel

    fun retentionLabel(retention: UiStorageRetention): String = when (retention) {
        UiStorageRetention.ThreeDays -> retentionThreeDays
        UiStorageRetention.Week -> retentionWeek
        UiStorageRetention.Month -> retentionMonth
        UiStorageRetention.Forever -> foreverLabel
    }

    companion object {
        val English = UiStorageLabels()

        val Russian = UiStorageLabels(
            screenTitle = "Хранилище и кэш",
            backLabel = "Назад",
            usageTitle = "Использование хранилища",
            loadingLabel = "Расчёт размера хранилища…",
            staleLabel = "Не удалось обновить размеры хранилища",
            retryLabel = "Повторить",
            uploadsTitle = "Ожидающие загрузки",
            uploadsDetail = "Локальные копии, созданные при отправке медиа",
            databaseTitle = "Локальная база данных",
            databaseDetail = "Сообщения и индекс чатов (не удаляются при очистке кэша)",
            selectedSizePrefix = "Выбранный кэш:",
            clearSelectedLabel = "Очистить выбранное",
            clearAllLabel = "Очистить весь кэш",
            clearSelectedTitle = "Очистить выбранные категории?",
            clearAllTitle = "Очистить весь кэшированный контент?",
            clearConfirmText = "Кэшированные файлы будут удалены с этого устройства. Сообщения останутся в Telegram и могут быть загружены снова.",
            clearConfirmButton = "Очистить",
            cancelButton = "Отмена",
            freeingPrefix = "Очистка кэша:",
            freedPrefix = "Освобождено:",
            limitTitle = "Максимальный размер кэша",
            limitDetail = "Старые кэшированные файлы автоматически удаляются при превышении лимита.",
            retentionTitle = "Хранить медиа",
            retentionDetail = "Кэшированные файлы, не использованные дольше этого срока, удаляются автоматически.",
            footnote = "Очистка кэша никогда не удаляет сообщения, контакты или облачные медиа.",
            unlimitedLabel = "Без ограничений",
            foreverLabel = "Навсегда",
            categoryNames = mapOf(
                UiStorageCategory.Photos to "Фото",
                UiStorageCategory.Videos to "Видео",
                UiStorageCategory.Files to "Документы и файлы",
                UiStorageCategory.VoiceAndVideoNotes to "Голосовые и видеосообщения",
                UiStorageCategory.Music to "Музыка",
                UiStorageCategory.Stickers to "Стикеры",
                UiStorageCategory.Other to "Другое",
            ),
            gigabytesSuffix = "ГБ",
            retentionThreeDays = "3 дня",
            retentionWeek = "1 неделя",
            retentionMonth = "1 месяц",
        )
    }
}
