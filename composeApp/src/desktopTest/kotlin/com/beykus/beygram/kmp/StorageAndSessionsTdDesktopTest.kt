package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.sessions.RevocationState
import com.beykus.beygram.kmp.sessions.SessionTermination
import com.beykus.beygram.kmp.sessions.SessionsController
import com.beykus.beygram.kmp.sessions.TdSessionsRepository
import com.beykus.beygram.kmp.storage.CacheCleanup
import com.beykus.beygram.kmp.storage.StorageCategory
import com.beykus.beygram.kmp.storage.TdStorageRepository
import com.beykus.beygram.kmp.storage.TdStorageTransport
import io.xbot.tdlib.api.FileTypeDocument
import io.xbot.tdlib.api.FileTypePhoto
import io.xbot.tdlib.api.FileTypeSecret
import io.xbot.tdlib.api.FileTypeSecure
import io.xbot.tdlib.api.FileTypeSticker
import io.xbot.tdlib.api.FileTypeUnknown
import io.xbot.tdlib.api.GetActiveSessions
import io.xbot.tdlib.api.Ok
import io.xbot.tdlib.api.OptimizeStorage
import io.xbot.tdlib.api.Session
import io.xbot.tdlib.api.SessionDeviceTypeAndroid
import io.xbot.tdlib.api.SessionDeviceTypeWindows
import io.xbot.tdlib.api.Sessions
import io.xbot.tdlib.api.StorageStatistics
import io.xbot.tdlib.api.StorageStatisticsByChat
import io.xbot.tdlib.api.StorageStatisticsByFileType
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.api.TerminateSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StorageAndSessionsTdDesktopTest {
    @Test
    fun storageIsReadOnlyExceptExplicitStickerCacheAndNeverFallsBackToAllTypes() = runTest {
        val transport = FakeStorage()
        val repo = TdStorageRepository(transport, backgroundScope, { true }, { 100L })
        assertEquals(500L, repo.storageUsage().getOrThrow().clearableStickerBytes)
        assertEquals(4_000L, repo.storageUsage().getOrThrow().bytes(StorageCategory.Files))
        assertTrue(transport.requests.isEmpty())
        assertTrue(repo.clearDownloadedStickers(100L))
        runCurrent()

        val request = transport.requests.single()
        assertEquals(listOf(FileTypeSticker), request.fileTypes)
        assertEquals(0L, request.size)
        assertEquals(-1, request.immunityDelay)
        assertEquals(CacheCleanup.RecheckStorage, repo.cleanup.value)

        assertTrue(repo.clearDownloadedStickers(200L))
        runCurrent()
        assertEquals(1, transport.requests.size)
        assertEquals(CacheCleanup.Unavailable, repo.cleanup.value)

        transport.stickers = false
        assertTrue(repo.clearDownloadedStickers(100L))
        runCurrent()
        assertEquals(1, transport.requests.size)
        assertEquals(0L, repo.storageUsage().getOrThrow().clearableStickerBytes)
        assertTrue(TdStorageRepository(transport, backgroundScope, { false }, { 100L }).storageUsage().isFailure)
        assertFalse(TdStorageRepository(transport, backgroundScope, { false }, { 100L }).clearDownloadedStickers(100L))
    }

    @Test
    fun storageWaitNoticeDoesNotReleaseCleanupLaneOrCancelNativeWork() = runTest {
        val transport = FakeStorage()
        val finish = CompletableDeferred<Unit>()
        transport.finish = finish
        val repo = TdStorageRepository(transport, backgroundScope, { true }, { 100L })
        assertTrue(repo.clearDownloadedStickers(100L))
        runCurrent()
        advanceTimeBy(25_001L)
        runCurrent()
        assertEquals(CacheCleanup.TakingLonger, repo.cleanup.value)
        assertFalse(repo.clearDownloadedStickers(100L))
        finish.complete(Unit)
        runCurrent()
        assertEquals(CacheCleanup.RecheckStorage, repo.cleanup.value)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun onlyAConfirmedOtherDeviceCanReachNativeAndRemovalIsReadBack() = runTest {
        val wire = FakeSessions()
        val repo = wire.repository(backgroundScope)
        val controller = SessionsController(repo, backgroundScope)
        controller.refresh()
        runCurrent()
        assertEquals(30L, controller.currentSession?.id)
        controller.askTerminate(30L)
        assertNull(controller.chosenTerminationSession)
        controller.askTerminate(999L)
        assertNull(controller.chosenTerminationSession)
        controller.terminateConfirmed()
        assertTrue(wire.terminated.isEmpty())

        controller.askTerminate(20L)
        assertNotNull(controller.chosenTerminationSession)
        assertTrue(wire.terminated.isEmpty())
        controller.closeTerminateDialog()
        controller.terminateConfirmed()
        assertTrue(wire.terminated.isEmpty())
        controller.askTerminate(20L)
        controller.terminateConfirmed()
        runCurrent()
        assertEquals(listOf(20L), wire.terminated)
        assertEquals(RevocationState.Verified, repo.revocation.value)
        assertTrue(wire.snapshotReads >= 3)
        controller.refresh()
        runCurrent()
        assertEquals(listOf(10L), controller.otherSessions.map { it.id })
    }

    @Test
    fun accountChangeOrTargetBecomingCurrentBlocksSignOut() = runTest {
        val wire = FakeSessions()
        val repo = wire.repository(backgroundScope)
        val controller = SessionsController(repo, backgroundScope)
        controller.refresh()
        runCurrent()
        controller.askTerminate(20L)
        wire.account = 200L
        controller.terminateConfirmed()
        runCurrent()
        assertEquals(RevocationState.TargetUnavailable, repo.revocation.value)
        assertTrue(wire.terminated.isEmpty())

        wire.account = 100L
        controller.refresh()
        runCurrent()
        controller.askTerminate(20L)
        wire.current = 20L
        controller.terminateConfirmed()
        runCurrent()
        assertEquals(RevocationState.TargetUnavailable, repo.revocation.value)
        assertTrue(wire.terminated.isEmpty())
        assertFalse(repo.terminateConfirmed(SessionTermination(100L, 20L, 20L)))
    }

    @Test
    fun deadlineAndRouteReopenCannotResubmitWhileOneCallIsInFlightOrUnverified() = runTest {
        val wire = FakeSessions()
        wire.finish = CompletableDeferred()
        wire.removeOnReply = false
        val repo = wire.repository(backgroundScope)
        val parent = Job()
        val firstRoute = CoroutineScope(backgroundScope.coroutineContext + parent)
        val controller = SessionsController(repo, firstRoute)
        controller.refresh()
        runCurrent()
        controller.askTerminate(20L)
        controller.terminateConfirmed()
        runCurrent()
        firstRoute.cancel()
        advanceTimeBy(25_001L)
        runCurrent()
        assertEquals(RevocationState.TakingLonger, repo.revocation.value)
        assertEquals(listOf(20L), wire.terminated)
        val reopened = SessionsController(repo, backgroundScope)
        reopened.refresh()
        reopened.askTerminate(20L)
        reopened.terminateConfirmed()
        assertFalse(repo.terminateConfirmed(SessionTermination(100L, 30L, 20L)))

        wire.finish?.complete(Unit)
        runCurrent()
        assertEquals(RevocationState.AwaitingVerification, repo.revocation.value)
        assertTrue(repo.getActiveSessions().isSuccess)
        assertFalse(repo.terminateConfirmed(SessionTermination(100L, 30L, 10L)))
        wire.targets.remove(20L)
        assertTrue(repo.getActiveSessions().isSuccess)
        assertEquals(RevocationState.Verified, repo.revocation.value)
        assertEquals(listOf(20L), wire.terminated)
    }

    @Test
    fun errorsAndDisplayStateNeverStringifyNetworkDetails() = runTest {
        val wire = FakeSessions()
        val repo = wire.repository(backgroundScope)
        val loaded = repo.getActiveSessions().getOrThrow()
        assertFalse(loaded.toString().contains("198.51.100.1"))
        assertFalse(loaded.sessions.first().toString().contains("198.51.100.1"))
        wire.fail = true
        assertEquals("Could not verify active devices.", repo.getActiveSessions().exceptionOrNull()?.message)
    }

    private class FakeStorage : TdStorageTransport {
        var stickers = true
        var finish: CompletableDeferred<Unit>? = null
        val requests = mutableListOf<OptimizeStorage>()

        private fun stats(): StorageStatistics {
            val entries = buildList {
                add(StorageStatisticsByFileType(FileTypeDocument, 1_000L, 1))
                add(StorageStatisticsByFileType(FileTypeSecure, 3_000L, 1))
                add(StorageStatisticsByFileType(FileTypeSecret, 700L, 1))
                add(StorageStatisticsByFileType(FileTypeUnknown, 100L, 1))
                add(StorageStatisticsByFileType(FileTypePhoto, 200L, 1))
                if (stickers) add(StorageStatisticsByFileType(FileTypeSticker, 500L, 1))
            }
            val total = entries.sumOf { it.size }
            return StorageStatistics(total, entries.size, listOf(StorageStatisticsByChat(0L, total, entries.size, entries)))
        }

        override suspend fun getStorageStatistics(): StorageStatistics = stats()
        override suspend fun getStorageStatisticsFast() = StorageStatisticsFast(6_000L, 6, 2_000L, 300L, 200L)
        override suspend fun optimizeStorage(request: OptimizeStorage): StorageStatistics {
            requests += request
            finish?.await()
            return stats()
        }
    }

    private class FakeSessions {
        var account = 100L
        var current = 30L
        val targets = mutableSetOf(20L, 10L)
        var fail = false
        var finish: CompletableDeferred<Unit>? = null
        var removeOnReply = true
        var snapshotReads = 0
        val terminated = mutableListOf<Long>()

        fun repository(scope: CoroutineScope) = TdSessionsRepository(scope, { true }, { account }, ::send)

        private suspend fun send(fn: TdFunction<out TdObject>): TdObject = when (fn) {
            GetActiveSessions -> {
                snapshotReads++
                if (fail) error("Synthetic detail 198.51.100.1 / fake-session-id")
                Sessions(
                    sessions = (setOf(current) + targets).map { id -> testTdSession(
                        id = id, current = id == current, unconfirmed = id == 20L, lastActive = id.toInt(),
                        type = if (id == current) SessionDeviceTypeWindows else SessionDeviceTypeAndroid,
                    ) },
                    inactiveSessionTtlDays = 90,
                )
            }
            is TerminateSession -> {
                terminated += fn.sessionId
                finish?.await()
                if (removeOnReply) targets.remove(fn.sessionId)
                Ok
            }
            else -> error("Unexpected fixture request")
        }
    }

    companion object {
        private fun testTdSession(
            id: Long,
            current: Boolean,
            unconfirmed: Boolean,
            lastActive: Int,
            type: io.xbot.tdlib.api.SessionDeviceType,
        ) = Session(
            id = id,
            isCurrent = current,
            isPasswordPending = false,
            isUnconfirmed = unconfirmed,
            canAcceptSecretChats = true,
            canAcceptCalls = true,
            deviceType = type,
            apiId = 1,
            applicationName = "BeyGram",
            applicationVersion = "2.1",
            isOfficialApplication = true,
            deviceModel = "Device-$id",
            platform = "OS",
            systemVersion = "1.0",
            logInDate = 1_700_000_000,
            lastActiveDate = lastActive,
            ipAddress = "198.51.100.1",
            location = "Earth",
        )
    }
}
