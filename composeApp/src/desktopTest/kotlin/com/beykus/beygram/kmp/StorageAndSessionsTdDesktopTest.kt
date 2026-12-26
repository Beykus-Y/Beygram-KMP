package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.sessions.DeviceSession
import com.beykus.beygram.kmp.sessions.SessionDeviceKind
import com.beykus.beygram.kmp.sessions.SessionsController
import com.beykus.beygram.kmp.sessions.TdSessionsRepository
import com.beykus.beygram.kmp.storage.CachePolicy
import com.beykus.beygram.kmp.storage.StorageCategory
import com.beykus.beygram.kmp.storage.StorageController
import com.beykus.beygram.kmp.storage.StoragePolicySettings
import com.beykus.beygram.kmp.storage.StorageRepository
import com.beykus.beygram.kmp.storage.StorageSettingsStore
import com.beykus.beygram.kmp.storage.StorageSizeLimit
import com.beykus.beygram.kmp.storage.StorageUsage
import com.beykus.beygram.kmp.storage.TdStorageRepository
import com.beykus.beygram.kmp.storage.TdStorageTransport
import com.beykus.beygram.kmp.storage.storageCategoryOf
import io.xbot.tdlib.api.ConfirmSession
import io.xbot.tdlib.api.FileTypeAudio
import io.xbot.tdlib.api.FileTypeDocument
import io.xbot.tdlib.api.FileTypePhoto
import io.xbot.tdlib.api.FileTypeSticker
import io.xbot.tdlib.api.FileTypeVideo
import io.xbot.tdlib.api.FileTypeVoiceNote
import io.xbot.tdlib.api.FileTypeWallpaper
import io.xbot.tdlib.api.GetActiveSessions
import io.xbot.tdlib.api.Ok
import io.xbot.tdlib.api.OptimizeStorage
import io.xbot.tdlib.api.Session
import io.xbot.tdlib.api.SessionDeviceTypeAndroid
import io.xbot.tdlib.api.SessionDeviceTypeChrome
import io.xbot.tdlib.api.SessionDeviceTypeWindows
import io.xbot.tdlib.api.Sessions
import io.xbot.tdlib.api.SetInactiveSessionTtl
import io.xbot.tdlib.api.StorageStatistics
import io.xbot.tdlib.api.StorageStatisticsByChat
import io.xbot.tdlib.api.StorageStatisticsByFileType
import io.xbot.tdlib.api.StorageStatisticsFast
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import io.xbot.tdlib.api.TerminateAllOtherSessions
import io.xbot.tdlib.api.TerminateSession
import io.xbot.tdlib.api.ToggleSessionCanAcceptCalls
import io.xbot.tdlib.api.ToggleSessionCanAcceptSecretChats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StorageAndSessionsTdDesktopTest {

    @Test
    fun tdStorageRepositoryCategorizesClearsAndAppliesPolicy() = runTest {
        val optimized = mutableListOf<OptimizeStorage>()
        val transport = object : TdStorageTransport {
            override suspend fun getStorageStatistics(timeoutMs: Long) = StorageStatistics(
                size = 6_000L,
                count = 6,
                byChat = listOf(
                    StorageStatisticsByChat(
                        chatId = 1L,
                        size = 6_000L,
                        count = 6,
                        byFileType = listOf(
                            StorageStatisticsByFileType(FileTypePhoto, 1_000L, 1),
                            StorageStatisticsByFileType(FileTypeVideo, 1_500L, 1),
                            StorageStatisticsByFileType(FileTypeDocument, 800L, 1),
                            StorageStatisticsByFileType(FileTypeVoiceNote, 700L, 1),
                            StorageStatisticsByFileType(FileTypeAudio, 900L, 1),
                            StorageStatisticsByFileType(FileTypeSticker, 600L, 1),
                            StorageStatisticsByFileType(FileTypeWallpaper, 500L, 1),
                        ),
                    )
                ),
            )

            override suspend fun getStorageStatisticsFast() = StorageStatisticsFast(
                filesSize = 6_000L,
                fileCount = 6,
                databaseSize = 2_000L,
                languagePackDatabaseSize = 300L,
                logSize = 200L,
            )

            override suspend fun optimizeStorage(request: OptimizeStorage, timeoutMs: Long): StorageStatistics {
                optimized += request
                return StorageStatistics(size = 1_600L, count = 2, byChat = emptyList())
            }
        }

        val repo = TdStorageRepository(transport, measureUploadBytes = { 400L })
        val usage = repo.storageUsage().getOrThrow()

        assertEquals(1_000L, usage.bytes(StorageCategory.Photos))
        assertEquals(1_500L, usage.bytes(StorageCategory.Videos))
        assertEquals(800L, usage.bytes(StorageCategory.Files))
        assertEquals(700L, usage.bytes(StorageCategory.VoiceAndVideoNotes))
        assertEquals(900L, usage.bytes(StorageCategory.Music))
        assertEquals(600L, usage.bytes(StorageCategory.Stickers))
        assertEquals(500L, usage.bytes(StorageCategory.Other))
        assertEquals(2_500L, usage.databaseBytes)
        assertEquals(400L, usage.uploadBytes)
        assertEquals(8_900L, usage.totalBytes)

        val progressEvents = mutableListOf<Pair<Int, Int>>()
        val freed = repo.clearStorage(setOf(StorageCategory.Photos, StorageCategory.Stickers)) { done, total ->
            progressEvents += done to total
        }.getOrThrow()

        assertEquals(3_200L, freed)
        assertEquals(listOf(0 to 2, 1 to 2, 2 to 2), progressEvents)
        assertEquals(2, optimized.size)
        assertEquals(0L, optimized[0].size)

        val unlimitedFreed = repo.applyCachePolicy(CachePolicy(maxBytes = null, maxAgeSeconds = null)).getOrThrow()
        assertEquals(0L, unlimitedFreed)

        repo.applyCachePolicy(CachePolicy(maxBytes = 2L * 1024 * 1024 * 1024, maxAgeSeconds = 7 * 86400)).getOrThrow()
        assertEquals(3, optimized.size)
        assertEquals(7, optimized.last().fileTypes.size)
        assertEquals(StorageCategory.Stickers, storageCategoryOf(FileTypeSticker))
    }

    @Test
    fun desktopStorageSettingsStorePersistsAndReloadsPerScope() {
        val dir = java.nio.file.Files.createTempDirectory("storage-settings-store")
        try {
            val file = dir.resolve("storage-settings-scope.properties").toFile()
            val store = com.beykus.beygram.kmp.storage.DesktopStorageSettingsStore(file)
            assertTrue(store.update { it.copy(sizeLimit = StorageSizeLimit.FiveGigabytes, retention = com.beykus.beygram.kmp.storage.StorageRetention.Week) }.isSuccess)
            val reloaded = com.beykus.beygram.kmp.storage.DesktopStorageSettingsStore(file)
            assertEquals(StorageSizeLimit.FiveGigabytes, reloaded.settings.value.sizeLimit)
            assertEquals(com.beykus.beygram.kmp.storage.StorageRetention.Week, reloaded.settings.value.retention)
            assertTrue(file.isFile)
            assertTrue(reloaded.update { it.copy(sizeLimit = StorageSizeLimit.OneGigabyte) }.isSuccess)
            assertEquals(StorageSizeLimit.OneGigabyte, com.beykus.beygram.kmp.storage.DesktopStorageSettingsStore(file).settings.value.sizeLimit)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun clearingStorageInvokesMemoryCacheCallbackButApplyingPolicyDoesNot() = runTest {
        var cleared = 0
        val transport = object : TdStorageTransport {
            override suspend fun getStorageStatistics(timeoutMs: Long) = StorageStatistics(
                size = 100L,
                count = 1,
                byChat = listOf(
                    StorageStatisticsByChat(
                        chatId = 1L,
                        size = 100L,
                        count = 1,
                        byFileType = listOf(StorageStatisticsByFileType(FileTypePhoto, 100L, 1)),
                    )
                ),
            )

            override suspend fun getStorageStatisticsFast() = StorageStatisticsFast(
                filesSize = 100L,
                fileCount = 1,
                databaseSize = 10L,
                languagePackDatabaseSize = 0L,
                logSize = 0L,
            )

            override suspend fun optimizeStorage(request: OptimizeStorage, timeoutMs: Long) =
                StorageStatistics(size = 0L, count = 0, byChat = emptyList())
        }
        val repo = TdStorageRepository(transport, onStorageCleared = { cleared++ })
        repo.applyCachePolicy(CachePolicy(maxBytes = 2L * 1024 * 1024 * 1024, maxAgeSeconds = 7 * 86400)).getOrThrow()
        assertEquals(0, cleared)
        repo.clearStorage(setOf(StorageCategory.Photos)) { _, _ -> }.getOrThrow()
        assertEquals(1, cleared)
    }

    @Test
    fun storageControllerPreservesTouchedSelectionAcrossRefresh() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val fakeRepo = object : StorageRepository {
            override suspend fun storageUsage() = Result.success(
                StorageUsage(
                    bytesByCategory = mapOf(
                        StorageCategory.Photos to 100L,
                        StorageCategory.Music to 200L,
                        StorageCategory.Stickers to 300L,
                    ),
                    databaseBytes = 50L,
                )
            )

            override suspend fun clearStorage(
                categories: Set<StorageCategory>,
                onProgress: (Int, Int) -> Unit,
            ) = Result.success(100L)

            override suspend fun applyCachePolicy(policy: CachePolicy) = Result.success(0L)
        }
        val store = object : StorageSettingsStore {
            private val state = MutableStateFlow(StoragePolicySettings())
            override val settings: StateFlow<StoragePolicySettings> = state.asStateFlow()
            override fun update(transform: (StoragePolicySettings) -> StoragePolicySettings): Result<StoragePolicySettings> {
                val next = transform(state.value)
                state.value = next
                return Result.success(next)
            }
        }

        val controller = StorageController(fakeRepo, store, scope)
        controller.refresh()
        advanceUntilIdle()
        assertEquals(setOf(StorageCategory.Photos, StorageCategory.Music, StorageCategory.Stickers), controller.selected)

        controller.toggle(StorageCategory.Music)
        assertEquals(setOf(StorageCategory.Photos, StorageCategory.Stickers), controller.selected)

        controller.refresh()
        advanceUntilIdle()
        assertEquals(setOf(StorageCategory.Photos, StorageCategory.Stickers), controller.selected)

        controller.changeSettings { it.copy(sizeLimit = StorageSizeLimit.FiveGigabytes) }
        advanceUntilIdle()
        assertEquals(StorageSizeLimit.FiveGigabytes, controller.settings.value.sizeLimit)
    }

    @Test
    fun tdSessionsRepositoryAndControllerExecuteActionsAndOrdering() = runTest {
        val sent = mutableListOf<TdFunction<out TdObject>>()
        val repo = TdSessionsRepository { fn ->
            sent += fn
            when (fn) {
                GetActiveSessions -> Sessions(
                    sessions = listOf(
                        testTdSession(id = 10L, current = false, unconfirmed = false, lastActive = 100, type = SessionDeviceTypeChrome),
                        testTdSession(id = 20L, current = false, unconfirmed = true, lastActive = 50, type = SessionDeviceTypeAndroid),
                        testTdSession(id = 30L, current = true, unconfirmed = false, lastActive = 10, type = SessionDeviceTypeWindows),
                    ),
                    inactiveSessionTtlDays = 90,
                )

                is TerminateSession,
                TerminateAllOtherSessions,
                is ConfirmSession,
                is ToggleSessionCanAcceptCalls,
                is ToggleSessionCanAcceptSecretChats,
                is SetInactiveSessionTtl,
                -> Ok

                else -> Ok
            }
        }

        val dispatcher = StandardTestDispatcher(testScheduler)
        val controller = SessionsController(repo, CoroutineScope(SupervisorJob() + dispatcher))
        controller.refresh()
        advanceUntilIdle()

        assertEquals(listOf(30L, 20L, 10L), controller.sessions.map { it.id })
        assertEquals(SessionDeviceKind.Windows, controller.currentSession?.kind)
        assertEquals(SessionDeviceKind.Android, controller.otherSessions.first().kind)
        assertEquals(SessionDeviceKind.Browser, controller.otherSessions.last().kind)
        assertEquals(90, controller.inactiveTtlDays)

        controller.askTerminate(20L)
        controller.terminateConfirmed()
        advanceUntilIdle()
        assertTrue(sent.any { it is TerminateSession && it.sessionId == 20L })

        controller.confirmThisDevice(20L)
        advanceUntilIdle()
        assertTrue(sent.any { it is ConfirmSession && it.sessionId == 20L })

        controller.setCalls(10L, false)
        advanceUntilIdle()
        assertTrue(sent.any { it is ToggleSessionCanAcceptCalls && it.sessionId == 10L && !it.canAcceptCalls })

        controller.setSecretChats(10L, true)
        advanceUntilIdle()
        assertTrue(sent.any { it is ToggleSessionCanAcceptSecretChats && it.sessionId == 10L && it.canAcceptSecretChats })

        controller.applyTtl(180)
        advanceUntilIdle()
        assertTrue(sent.any { it is SetInactiveSessionTtl && it.inactiveSessionTtlDays == 180 })

        assertTrue(repo.setInactiveSessionTtl(500).isFailure)
        assertFalse(repo.terminateAllOtherSessions().isFailure)
    }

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
