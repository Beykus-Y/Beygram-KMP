package com.beykus.beygram.kmp.storage

import io.xbot.tdlib.api.GetStorageStatisticsFast
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/**
 * Only TDLib's cached metadata; this route does not launch a directory search or optimize/delete
 * files. At the pinned revision type-based enumeration is not confinement on every platform.
 */
internal class TdStorageRepository(
    private val isAuthorized: () -> Boolean,
    private val getAccountId: suspend () -> Long,
    private val send: suspend (TdFunction<StorageStatisticsFast>) -> TdObject,
) : StorageRepository {
    override suspend fun storageUsage(): Result<StorageUsage> = try {
        val account = readAccountId()
        val fast = withTimeout(20_000L) { send(GetStorageStatisticsFast) as StorageStatisticsFast }
        check(readAccountId() == account)
        Result.success(StorageUsage(
            mediaBytes = fast.filesSize.coerceAtLeast(0L),
            databaseBytes = fast.databaseSize.coerceAtLeast(0L),
            languagePackBytes = fast.languagePackDatabaseSize.coerceAtLeast(0L),
            logBytes = fast.logSize.coerceAtLeast(0L),
            fileCount = fast.fileCount.coerceAtLeast(0),
        ))
    } catch (c: TimeoutCancellationException) {
        Result.failure(StorageSnapshotUnavailable())
    } catch (c: CancellationException) {
        throw c
    } catch (_: Exception) {
        Result.failure(StorageSnapshotUnavailable())
    }

    private suspend fun readAccountId(): Long {
        check(isAuthorized())
        return withTimeout(20_000L) { getAccountId() }.also { check(it > 0L && isAuthorized()) }
    }

    private class StorageSnapshotUnavailable : IllegalStateException("Could not read storage usage.")
}
