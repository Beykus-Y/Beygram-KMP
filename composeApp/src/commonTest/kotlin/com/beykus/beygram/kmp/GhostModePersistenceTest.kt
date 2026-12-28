package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeConfigCodec
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostModePersistence
import com.beykus.beygram.kmp.ghost.GhostModeStorage
import com.beykus.beygram.kmp.ghost.GhostPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeGhostStorage(initial: String? = null) : GhostModeStorage {
    var stored: String? = initial
    var failRead = false
    var failWrite = false
    var writes = 0

    override fun read(): String? {
        if (failRead) throw IllegalStateException("unreadable")
        return stored
    }

    override fun write(text: String) {
        if (failWrite) throw IllegalStateException("unwritable")
        stored = text
        writes++
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class GhostModePersistenceTest {
    @Test fun missingDocumentLoadsNormal() {
        val controller = GhostModePersistence.fromStorage(FakeGhostStorage())
        assertEquals(GhostModeConfig.Normal, controller.config)
        assertFalse(controller.config.failClosed)
    }

    @Test fun savedDocumentIsRestored() {
        val saved = GhostModeConfig(
            hideReadReceipts = true,
            hideTyping = true,
            hideOpenContent = true,
            preserveDeletedMessages = true,
            chats = mapOf(7L to GhostChatException.Allow),
        )
        val controller = GhostModePersistence.fromStorage(FakeGhostStorage(GhostModeConfigCodec.encode(saved)))
        assertEquals(saved, controller.config)
    }

    @Test fun scopedExceptionsRoundTripAndLegacyRecordsDoNotAcquireAnOwner() {
        val legacy = GhostModeConfig(chats = mapOf(7L to GhostChatException.Allow, 8L to GhostChatException.Block))
        val legacyStorage = FakeGhostStorage(GhostModeConfigCodec.encode(legacy))
        val legacyConfig = GhostModePersistence.load(legacyStorage).config
        assertEquals(legacy.chats, legacyConfig.chats)
        assertEquals(mapOf(8L to GhostChatException.Block), legacyConfig.chatExceptionsFor(5L))
        assertEquals(emptyMap(), legacyConfig.chatExceptionsFor(0L))
        val scoped = legacy.copy(chatExceptionOwner = 5L, hideOnline = true)
        val decoded = GhostModePersistence.load(FakeGhostStorage(GhostModeConfigCodec.encode(scoped))).config
        assertEquals(scoped, decoded)
        assertEquals(scoped.chats, decoded.chatExceptionsFor(5L))
        assertEquals(emptyMap(), decoded.chatExceptionsFor(6L))
        assertTrue(GhostModePersistence.load(FakeGhostStorage(
            GhostModeConfigCodec.encode(scoped).replace("chat_owner=5", "chat_owner=0"),
        )).config.failClosed)
    }

    @Test fun corruptOrUnreadableStorageFailsClosed() {
        val corrupt = GhostModePersistence.fromStorage(FakeGhostStorage("garbage"))
        assertTrue(corrupt.config.failClosed)
        assertEquals(GhostModeConfig.FailClosed, corrupt.config)

        val storage = FakeGhostStorage().apply { failRead = true }
        val unreadable = GhostModePersistence.fromStorage(storage)
        assertTrue(unreadable.config.failClosed)
        assertEquals(GhostModeConfig.FailClosed, unreadable.config)
    }

    @Test fun attachPersistsEveryChangeAfterInitialSnapshot() = runTest {
        val storage = FakeGhostStorage()
        val controller = GhostModeController()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val job = GhostModePersistence(storage, controller).attach(scope)
        assertEquals(0, storage.writes)
        controller.setPreset(GhostPreset.Maximum)
        assertEquals(GhostPreset.Maximum, GhostModeConfigCodec.decode(storage.stored!!).preset)
        controller.setPreserveDeletedMessages(true)
        controller.setChatException(55L, GhostChatException.Block)
        val decoded = GhostModeConfigCodec.decode(storage.stored!!)
        assertEquals(GhostPreset.Maximum, decoded.preset)
        assertTrue(decoded.preserveDeletedMessages)
        assertEquals(mapOf(55L to GhostChatException.Block), decoded.chats)
        assertEquals(3, storage.writes)
        job.cancel()
    }

    @Test fun writeFailuresDoNotBreakControllerAndRetryOnNextChange() = runTest {
        val storage = FakeGhostStorage().apply { failWrite = true }
        val controller = GhostModeController()
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val job = GhostModePersistence(storage, controller).attach(scope)
        controller.setHideTyping(true)
        assertEquals(0, storage.writes)
        storage.failWrite = false
        controller.setHideTyping(false)
        assertEquals(1, storage.writes)
        assertFalse(GhostModeConfigCodec.decode(storage.stored!!).hideTyping)
        job.cancel()
    }
}
