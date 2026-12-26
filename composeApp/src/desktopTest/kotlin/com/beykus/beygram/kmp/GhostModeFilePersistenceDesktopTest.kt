package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ghost.GhostChatException
import com.beykus.beygram.kmp.ghost.GhostModeConfig
import com.beykus.beygram.kmp.ghost.GhostModeConfigCodec
import com.beykus.beygram.kmp.ghost.GhostModeController
import com.beykus.beygram.kmp.ghost.GhostPreset
import com.beykus.beygram.kmp.ghost.platformGhostModeStorage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GhostModeFilePersistenceDesktopTest {
    @Test fun platformStorageRoundTripsFileNextToDatabaseDirectory() {
        val root = Files.createTempDirectory("ghost-storage")
        try {
            val dbDir = root.resolve("tdlib")
            val storage = platformGhostModeStorage(dbDir.toString())
            assertEquals(null, storage.read())
            val config = GhostModeConfig(
                hideReadReceipts = true,
                hideOnline = true,
                preserveEditedMessages = true,
                chats = mapOf(-100123L to GhostChatException.Block),
            )
            storage.write(GhostModeConfigCodec.encode(config))
            val reloaded = GhostModeConfigCodec.decode(assertNotNull(platformGhostModeStorage(dbDir.toString()).read()))
            assertEquals(config, reloaded)
            assertTrue(Files.isRegularFile(root.resolve("ghost-mode.conf")))
        } finally {
            root.toFile().deleteRecursively()
        }
    }

    @Test fun gatewayAutoLoadsPersistsAndFailsClosedOnCorruptConfig() = runBlocking {
        val root = Files.createTempDirectory("ghost-gateway-persist")
        try {
            val dbDir = root.resolve("tdlib")
            Files.createDirectories(dbDir)
            val file = root.resolve("ghost-mode.conf")
            val saved = GhostModeConfig(hideTyping = true, preserveDeletedMessages = true)
            Files.writeString(file, GhostModeConfigCodec.encode(saved))

            val fixture1 = ScriptedTd()
            val gateway = TdGateway(dbDir.toString(), fixture1)
            try {
                assertEquals(saved, gateway.ghost.config)
                gateway.ghost.setPreset(GhostPreset.Maximum)
                gateway.ghost.setChatException(77L, GhostChatException.Allow)
                val expected = gateway.ghost.config
                withTimeout(4_000) {
                    while (runCatching { GhostModeConfigCodec.decode(Files.readString(file)) }.getOrNull() != expected) {
                        delay(10)
                    }
                }
                val persisted = GhostModeConfigCodec.decode(Files.readString(file))
                assertEquals(expected, persisted)
                assertEquals(GhostPreset.Maximum, persisted.preset)
                assertEquals(mapOf(77L to GhostChatException.Allow), persisted.chats)
            } finally {
                gateway.shutdown()
                fixture1.closeEvents()
            }

            val reloadFixture = ScriptedTd()
            val reloaded = TdGateway(dbDir.toString(), reloadFixture)
            try {
                assertEquals(GhostModeConfigCodec.decode(Files.readString(file)), reloaded.ghost.config)
                assertEquals(GhostPreset.Maximum, reloaded.ghost.config.preset)
                assertEquals(mapOf(77L to GhostChatException.Allow), reloaded.ghost.config.chats)
            } finally {
                reloaded.shutdown()
                reloadFixture.closeEvents()
            }

            // Explicit-controller constructor keeps the caller's controller and does not read stored settings.
            Files.writeString(file, "corrupted-document")
            val fixture2 = ScriptedTd()
            val explicit = TdGateway(dbDir.toString(), fixture2, GhostModeController(GhostModeConfig.Normal))
            try {
                assertEquals(GhostModeConfig.Normal, explicit.ghost.config)
            } finally {
                explicit.shutdown()
                fixture2.closeEvents()
            }

            // Default constructor treats unreadable stored settings as fail-closed.
            val fixture3 = ScriptedTd()
            val corrupt = TdGateway(dbDir.toString(), fixture3)
            try {
                assertTrue(corrupt.ghost.config.failClosed)
                assertEquals(GhostModeConfig.FailClosed, corrupt.ghost.config)
            } finally {
                corrupt.shutdown()
                fixture3.closeEvents()
            }
        } finally {
            root.toFile().deleteRecursively()
        }
    }
}
