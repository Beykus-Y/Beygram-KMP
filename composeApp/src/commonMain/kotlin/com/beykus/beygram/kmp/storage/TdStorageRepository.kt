package com.beykus.beygram.kmp.storage

import com.beykus.beygram.kmp.runCatchingExceptCancellation
import io.xbot.tdlib.api.FileType
import io.xbot.tdlib.api.GetStorageStatistics
import io.xbot.tdlib.api.GetStorageStatisticsFast
import io.xbot.tdlib.api.OptimizeStorage
import io.xbot.tdlib.api.StorageStatistics
import io.xbot.tdlib.api.StorageStatisticsByFileType
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Coordinates TDLib storage maintenance operations so deletions and policy runs never execute in parallel.
 * Ported 1-to-1 from BeyGram's MaintenanceLane.
 */
internal class MaintenanceLane {
    private val mutex = Mutex()
    private val tokenLock = Mutex()
    private var latestToken = 0L

    suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }

    suspend fun <T> latestOnly(skipped: T, block: suspend () -> T): T {
        val token = tokenLock.withLock { ++latestToken }
        return mutex.withLock {
            val current = tokenLock.withLock { latestToken }
            if (token != current) skipped else block()
        }
    }
}

internal interface TdStorageTransport {
    suspend fun getStorageStatistics(timeoutMs: Long): StorageStatistics
    suspend fun getStorageStatisticsFast(): StorageStatisticsFast
    suspend fun optimizeStorage(request: OptimizeStorage, timeoutMs: Long): StorageStatistics
}

internal class ClientStorageTransport(
    private val send: suspend (TdFunction<out TdObject>) -> TdObject,
) : TdStorageTransport {
    override suspend fun getStorageStatistics(timeoutMs: Long): StorageStatistics =
        withTimeout(timeoutMs) {
            send(GetStorageStatistics(chatLimit = NO_CHAT_BREAKDOWN)) as StorageStatistics
        }

    override suspend fun getStorageStatisticsFast(): StorageStatisticsFast =
        withTimeout(FAST_TIMEOUT_MS) {
            send(GetStorageStatisticsFast) as StorageStatisticsFast
        }

    override suspend fun optimizeStorage(request: OptimizeStorage, timeoutMs: Long): StorageStatistics =
        withTimeout(timeoutMs) {
            send(request) as StorageStatistics
        }

    private companion object {
        const val FAST_TIMEOUT_MS = 20_000L
    }
}

class TdStorageRepository internal constructor(
    private val transport: TdStorageTransport,
    private val measureUploadBytes: suspend () -> Long = { 0L },
    private val onStorageCleared: suspend () -> Unit = {},
) : StorageRepository {
    private val lane = MaintenanceLane()

    override suspend fun storageUsage(): Result<StorageUsage> = runCatchingExceptCancellation {
        val stats = transport.getStorageStatistics(STORAGE_TIMEOUT_MS)
        val fast = transport.getStorageStatisticsFast()
        val byCategory = stats.fileTypeEntries()
            .groupingBy { storageCategoryOf(it.fileType) }
            .fold(0L) { total, entry -> total + entry.size }
        StorageUsage(
            bytesByCategory = byCategory,
            databaseBytes = fast.databaseSize + fast.languagePackDatabaseSize + fast.logSize,
            uploadBytes = measureUploadBytes(),
        )
    }

    override suspend fun clearStorage(
        categories: Set<StorageCategory>,
        onProgress: (done: Int, total: Int) -> Unit,
    ): Result<Long> = runCatchingExceptCancellation {
        lane.exclusive {
            val typesByCategory: Map<StorageCategory, List<FileType>> =
                transport.getStorageStatistics(TDLIB_BACKSTOP_MS)
                    .fileTypeEntries()
                    .map { it.fileType }
                    .distinctBy { it::class }
                    .groupBy { storageCategoryOf(it) }
            val targets = StorageCategory.entries.filter { it in categories && it in typesByCategory }
            var freed = 0L
            targets.forEachIndexed { index, category ->
                onProgress(index, targets.size)
                val deleted = transport.optimizeStorage(
                    clearFileTypesRequest(typesByCategory.getValue(category)),
                    TDLIB_BACKSTOP_MS,
                )
                freed += deleted.size
            }
            onProgress(targets.size, targets.size)
            // In-memory decoded media caches live in the gateway; clearing on-disk storage must drop them too.
            try {
                onStorageCleared()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
            }
            freed
        }
    }

    override suspend fun applyCachePolicy(policy: CachePolicy): Result<Long> = runCatchingExceptCancellation {
        lane.latestOnly(skipped = 0L) {
            val fileTypes = transport.getStorageStatistics(TDLIB_BACKSTOP_MS)
                .fileTypeEntries()
                .map { it.fileType }
                .distinctBy { it::class }
            val request = policy.toOptimizeStorageRequest(fileTypes) ?: return@latestOnly 0L
            transport.optimizeStorage(request, TDLIB_BACKSTOP_MS).size
        }
    }

    private fun StorageStatistics.fileTypeEntries(): List<StorageStatisticsByFileType> =
        byChat.flatMap { it.byFileType }

    private companion object {
        const val STORAGE_TIMEOUT_MS = 120_000L
        const val TDLIB_BACKSTOP_MS = 10 * 60_000L
    }
}

expect fun createStorageSettingsStore(scopeId: String = "default"): StorageSettingsStore

expect fun computeLocalUploadBytes(databaseDirectory: String): Long
