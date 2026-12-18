package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.sessions.RevocationState
import com.beykus.beygram.kmp.sessions.SessionTermination
import com.beykus.beygram.kmp.sessions.SessionsController
import com.beykus.beygram.kmp.sessions.TdSessionsRepository
import com.beykus.beygram.kmp.storage.TdStorageRepository
import io.xbot.tdlib.api.GetActiveSessions
import io.xbot.tdlib.api.GetStorageStatisticsFast
import io.xbot.tdlib.api.Ok
import io.xbot.tdlib.api.Session
import io.xbot.tdlib.api.SessionDeviceTypeAndroid
import io.xbot.tdlib.api.SessionDeviceTypeWindows
import io.xbot.tdlib.api.Sessions
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.api.TerminateSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
    fun storageReadsOnlyFastMetadataAndDiscardsAnAccountChange() = runTest {
        val sent = mutableListOf<TdFunction<TdObject>>()
        var owner = 100L
        var changeOwner = false
        var authorized = true
        val repo = TdStorageRepository({ authorized }, { owner }) { request ->
            sent += request
            if (changeOwner) owner = 200L
            storageStats()
        }
        val stats = repo.storageUsage().getOrThrow()
        assertEquals(6_000L, stats.mediaBytes)
        assertEquals(2_000L, stats.databaseBytes)
        assertEquals(300L, stats.languagePackBytes)
        assertEquals(200L, stats.logBytes)
        assertEquals(6, stats.fileCount)
        assertEquals(8_500L, stats.totalBytes)
        assertTrue(sent.single() == GetStorageStatisticsFast)

        changeOwner = true
        assertTrue(repo.storageUsage().isFailure)
        authorized = false
        assertTrue(repo.storageUsage().isFailure)
        assertEquals(2, sent.size)
        assertTrue(sent.all { it == GetStorageStatisticsFast })
    }

    @Test
    fun storageReadTimeoutIsRedactedAndAReadCanBeRetried() = runTest {
        var slow = true
        val repo = TdStorageRepository({ true }, { 100L }) {
            if (slow) delay(25_000L)
            storageStats()
        }
        assertEquals("Could not read storage usage.", repo.storageUsage().exceptionOrNull()?.message)
        slow = false
        assertTrue(repo.storageUsage().isSuccess)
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

    private fun storageStats() = StorageStatisticsFast(
        filesSize = 6_000L,
        fileCount = 6,
        databaseSize = 2_000L,
        languagePackDatabaseSize = 300L,
        logSize = 200L,
    )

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
