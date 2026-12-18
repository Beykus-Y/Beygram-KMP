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
    val clearableStickerBytes: Long,
    internal val accountId: Long,
) {
    val filesBytes: Long get() = bytesByCategory.values.sum()
    val totalBytes: Long get() = filesBytes + databaseBytes

    fun bytes(category: StorageCategory): Long = bytesByCategory[category] ?: 0L
    override fun toString(): String = "StorageUsage(redacted)"

}

enum class CacheCleanup {
    Idle, Clearing, TakingLonger, RecheckStorage, Unavailable;

    val inFlight: Boolean get() = this == Clearing || this == TakingLonger
}

interface StorageRepository {
    val cleanup: StateFlow<CacheCleanup>
    suspend fun storageUsage(): Result<StorageUsage>
    /** Called only after explicit confirmation for the one cache type this client can clear. */
    fun clearDownloadedStickers(accountId: Long): Boolean
}

internal const val NO_CHAT_BREAKDOWN = 0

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

/**
 * The KMP client downloads stickers from Telegram and has no local authoring or upload path in
 * this TDLib file type. Never derive deletion targets from statistics. Empty fileTypes means
 * broad deletion to TDLib. Documents, temp, secure/secret and other types are excluded.
 */
internal fun clearDownloadedStickerCacheRequest(): OptimizeStorage = OptimizeStorage(
    size = 0L,
    ttl = 0,
    count = 0,
    // Preserve TDLib's standard protection for files just created/received.
    immunityDelay = -1,
    fileTypes = listOf(FileTypeSticker),
    chatIds = emptyList(),
    excludeChatIds = emptyList(),
    returnDeletedFileStatistics = false,
    chatLimit = NO_CHAT_BREAKDOWN,
)
