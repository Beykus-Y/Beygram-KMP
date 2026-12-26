package com.beykus.beygram.kmp.storage

import io.xbot.tdlib.api.FileType
import io.xbot.tdlib.api.FileTypeAnimation
import io.xbot.tdlib.api.FileTypeAudio
import io.xbot.tdlib.api.FileTypeDocument
import io.xbot.tdlib.api.FileTypeLivePhotoVideo
import io.xbot.tdlib.api.FileTypePhoto
import io.xbot.tdlib.api.FileTypePhotoStory
import io.xbot.tdlib.api.FileTypeSecure
import io.xbot.tdlib.api.FileTypeSelfDestructingLivePhotoVideo
import io.xbot.tdlib.api.FileTypeSelfDestructingPhoto
import io.xbot.tdlib.api.FileTypeSelfDestructingVideo
import io.xbot.tdlib.api.FileTypeSelfDestructingVideoNote
import io.xbot.tdlib.api.FileTypeSelfDestructingVoiceNote
import io.xbot.tdlib.api.FileTypeSticker
import io.xbot.tdlib.api.FileTypeVideo
import io.xbot.tdlib.api.FileTypeVideoNote
import io.xbot.tdlib.api.FileTypeVideoStory
import io.xbot.tdlib.api.FileTypeVoiceNote
import io.xbot.tdlib.api.OptimizeStorage
import kotlinx.coroutines.flow.StateFlow

enum class StorageCategory {
    Photos,
    Videos,
    Files,
    VoiceAndVideoNotes,
    Music,
    Stickers,
    Other,
}

data class StorageUsage(
    val bytesByCategory: Map<StorageCategory, Long>,
    val databaseBytes: Long,
    val uploadBytes: Long = 0L,
) {
    val filesBytes: Long get() = bytesByCategory.values.sum()
    val totalBytes: Long get() = filesBytes + databaseBytes + uploadBytes

    fun bytes(category: StorageCategory): Long = bytesByCategory[category] ?: 0L

    fun categoriesWithFiles(): Set<StorageCategory> =
        StorageCategory.entries.filterTo(mutableSetOf()) { bytes(it) > 0L }
}

data class CachePolicy(
    val maxBytes: Long?,
    val maxAgeSeconds: Int?,
)

private const val BYTES_PER_GIGABYTE = 1024L * 1024L * 1024L
private const val SECONDS_PER_DAY = 24 * 60 * 60

enum class StorageSizeLimit(val gigabytes: Int?) {
    OneGigabyte(1),
    TwoGigabytes(2),
    FiveGigabytes(5),
    TenGigabytes(10),
    Unlimited(null),
}

enum class StorageRetention(val days: Int?) {
    ThreeDays(3),
    Week(7),
    Month(30),
    Forever(null),
}

data class StoragePolicySettings(
    val sizeLimit: StorageSizeLimit = StorageSizeLimit.TenGigabytes,
    val retention: StorageRetention = StorageRetention.Forever,
) {
    fun policy(): CachePolicy = CachePolicy(
        maxBytes = sizeLimit.gigabytes?.let { it * BYTES_PER_GIGABYTE },
        maxAgeSeconds = retention.days?.let { it * SECONDS_PER_DAY },
    )
}

interface StorageRepository {
    suspend fun storageUsage(): Result<StorageUsage>
    suspend fun clearStorage(
        categories: Set<StorageCategory>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Result<Long>

    suspend fun applyCachePolicy(policy: CachePolicy): Result<Long>
}

interface StorageSettingsStore {
    val settings: StateFlow<StoragePolicySettings>
    fun update(transform: (StoragePolicySettings) -> StoragePolicySettings): Result<StoragePolicySettings>

    /** Called after the user clears cached storage; stores may drop any RAM mirrors. */
    fun onStorageCleared() {}
}

internal const val NO_CHAT_BREAKDOWN = 0
private const val NO_SIZE_LIMIT = (1L shl 53) - 1
private const val NO_AGE_OR_COUNT_LIMIT = Int.MAX_VALUE
private const val DEFAULT_IMMUNITY_SECONDS = -1
private const val NO_IMMUNITY_SECONDS = 0

internal fun storageCategoryOf(fileType: FileType): StorageCategory = when (fileType) {
    is FileTypePhoto,
    is FileTypePhotoStory,
    is FileTypeSelfDestructingPhoto,
    -> StorageCategory.Photos

    is FileTypeVideo,
    is FileTypeVideoStory,
    is FileTypeAnimation,
    is FileTypeLivePhotoVideo,
    is FileTypeSelfDestructingVideo,
    is FileTypeSelfDestructingLivePhotoVideo,
    -> StorageCategory.Videos

    is FileTypeDocument,
    is FileTypeSecure,
    -> StorageCategory.Files

    is FileTypeVoiceNote,
    is FileTypeVideoNote,
    is FileTypeSelfDestructingVoiceNote,
    is FileTypeSelfDestructingVideoNote,
    -> StorageCategory.VoiceAndVideoNotes

    is FileTypeAudio -> StorageCategory.Music
    is FileTypeSticker -> StorageCategory.Stickers
    else -> StorageCategory.Other
}

internal fun CachePolicy.toOptimizeStorageRequest(fileTypes: List<FileType>): OptimizeStorage? {
    if (maxBytes == null && maxAgeSeconds == null) return null
    return OptimizeStorage(
        size = maxBytes ?: NO_SIZE_LIMIT,
        ttl = maxAgeSeconds ?: NO_AGE_OR_COUNT_LIMIT,
        count = NO_AGE_OR_COUNT_LIMIT,
        immunityDelay = DEFAULT_IMMUNITY_SECONDS,
        fileTypes = fileTypes,
        chatIds = emptyList(),
        excludeChatIds = emptyList(),
        returnDeletedFileStatistics = true,
        chatLimit = NO_CHAT_BREAKDOWN,
    )
}

internal fun clearFileTypesRequest(fileTypes: List<FileType>): OptimizeStorage = OptimizeStorage(
    size = 0L,
    ttl = 0,
    count = 0,
    immunityDelay = NO_IMMUNITY_SECONDS,
    fileTypes = fileTypes,
    chatIds = emptyList(),
    excludeChatIds = emptyList(),
    returnDeletedFileStatistics = true,
    chatLimit = NO_CHAT_BREAKDOWN,
)
