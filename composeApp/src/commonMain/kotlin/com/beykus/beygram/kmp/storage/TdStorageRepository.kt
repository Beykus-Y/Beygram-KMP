package com.beykus.beygram.kmp.storage

import io.xbot.tdlib.api.FileTypeSticker
import io.xbot.tdlib.api.GetStorageStatistics
import io.xbot.tdlib.api.GetStorageStatisticsFast
import io.xbot.tdlib.api.OptimizeStorage
import io.xbot.tdlib.api.StorageStatistics
import io.xbot.tdlib.api.StorageStatisticsByFileType
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout

internal interface TdStorageTransport {
    suspend fun getStorageStatistics(): StorageStatistics
    suspend fun getStorageStatisticsFast(): StorageStatisticsFast
    suspend fun optimizeStorage(request: OptimizeStorage): StorageStatistics
}

internal class ClientStorageTransport(
    private val send: suspend (TdFunction<out TdObject>) -> TdObject,
) : TdStorageTransport {
    override suspend fun getStorageStatistics(): StorageStatistics =
        withTimeout(120_000L) { send(GetStorageStatistics(chatLimit = NO_CHAT_BREAKDOWN)) as StorageStatistics }

    override suspend fun getStorageStatisticsFast(): StorageStatisticsFast =
        withTimeout(20_000L) { send(GetStorageStatisticsFast) as StorageStatisticsFast }

    override suspend fun optimizeStorage(request: OptimizeStorage): StorageStatistics =
        send(request) as StorageStatistics
}

internal class TdStorageRepository(
    private val transport: TdStorageTransport,
    private val lifetime: CoroutineScope,
    private val isAuthorized: () -> Boolean,
    private val getAccountId: suspend () -> Long,
) : StorageRepository {
    private val lane = Mutex()
    private val _cleanup = MutableStateFlow(CacheCleanup.Idle)
    override val cleanup: StateFlow<CacheCleanup> = _cleanup.asStateFlow()

    override suspend fun storageUsage(): Result<StorageUsage> = try {
        check(isAuthorized())
        val account = readAccountId()
        val entries = transport.getStorageStatistics().fileTypeEntries()
        val fast = transport.getStorageStatisticsFast()
        check(readAccountId() == account)
        Result.success(StorageUsage(
            bytesByCategory = entries.groupingBy { storageCategoryOf(it.fileType) }
                .fold(0L) { total, entry -> total + entry.size.coerceAtLeast(0L) },
            databaseBytes = fast.databaseSize + fast.languagePackDatabaseSize + fast.logSize,
            clearableStickerBytes = entries.stickerBytes(),
            accountId = account,
        ))
    } catch (c: TimeoutCancellationException) {
        Result.failure(StorageSnapshotUnavailable())
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        Result.failure(StorageSnapshotUnavailable())
    }

    override fun clearDownloadedStickers(accountId: Long): Boolean {
        if (accountId <= 0L || !lifetime.isActive || !isAuthorized() || !lane.tryLock()) return false
        _cleanup.value = CacheCleanup.Clearing
        lifetime.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                check(readAccountId() == accountId)
                val cached = transport.getStorageStatistics().fileTypeEntries().stickerBytes()
                check(readAccountId() == accountId)
                if (cached > 0L) {
                    val notice = launch {
                        delay(25_000L)
                        _cleanup.compareAndSet(CacheCleanup.Clearing, CacheCleanup.TakingLonger)
                    }
                    try {
                        // Do not cancel native work when the settings view closes.
                        // Report a fresh size, not "freed bytes" from an attempted native unlink.
                        transport.optimizeStorage(clearDownloadedStickerCacheRequest())
                    } finally {
                        notice.cancel()
                    }
                }
                _cleanup.value = CacheCleanup.RecheckStorage
            } catch (_: TimeoutCancellationException) {
                _cleanup.value = CacheCleanup.Unavailable
            } catch (c: CancellationException) {
                _cleanup.value = CacheCleanup.Unavailable
                throw c
            } catch (_: Exception) {
                _cleanup.value = CacheCleanup.Unavailable
            } finally {
                lane.unlock()
            }
        }
        return true
    }

    private suspend fun readAccountId(): Long {
        check(isAuthorized())
        return withTimeout(20_000L) { getAccountId() }.also { check(it > 0L && isAuthorized()) }
    }

    private fun StorageStatistics.fileTypeEntries(): List<StorageStatisticsByFileType> =
        byChat.flatMap { it.byFileType }

    private fun List<StorageStatisticsByFileType>.stickerBytes(): Long =
        filter { it.fileType is FileTypeSticker }.sumOf { it.size.coerceAtLeast(0L) }

    private class StorageSnapshotUnavailable : IllegalStateException("Could not read storage usage.")
}
