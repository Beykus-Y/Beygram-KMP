package com.beykus.beygram.kmp.storage

/** Cached estimates from TDLib, not a local disk inventory. No filesystem paths are returned. */
data class StorageUsage(
    val mediaBytes: Long,
    val databaseBytes: Long,
    val languagePackBytes: Long,
    val logBytes: Long,
    val fileCount: Int,
) {
    val totalBytes: Long get() = mediaBytes + databaseBytes + languagePackBytes + logBytes
}

/** Read-only until there is a verified per-file cache boundary. */
interface StorageRepository {
    suspend fun storageUsage(): Result<StorageUsage>
}
