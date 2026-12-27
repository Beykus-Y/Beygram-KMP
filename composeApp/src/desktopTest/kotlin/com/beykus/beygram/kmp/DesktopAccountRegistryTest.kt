package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.accounts.AccountRegistry
import com.beykus.beygram.kmp.accounts.LEGACY_ACCOUNT_ID
import java.nio.file.Files
import kotlin.test.*

class DesktopAccountRegistryTest {
    @Test fun metadataNeverMovesLegacyDataAndCorruptRegistryFailsClosed() {
        val root = Files.createTempDirectory("kmp-account-registry-test")
        try {
            val legacy = Files.createDirectory(root.resolve("tdlib"))
            val marker = legacy.resolve("db-fixture")
            Files.writeString(marker, "legacy bytes")
            val storage = DesktopAccountRegistry(legacy)
            val initial = storage.load()
            assertEquals(AccountRegistry.initial(), initial)
            assertEquals(legacy, storage.directory(LEGACY_ACCOUNT_ID))
            val secondary = storage.allocate(initial)
            val selected = initial.add(secondary)
            storage.save(selected)
            val db = storage.directory(secondary)
            assertEquals(selected, DesktopAccountRegistry(legacy).load())
            assertNotEquals(legacy, db)
            assertNotEquals(legacy.parent, db.parent)
            assertEquals("legacy bytes", Files.readString(marker))
            val record = root.resolve("tdlib-accounts/.registry-v1")
            Files.writeString(record, "corrupt")
            assertFails { DesktopAccountRegistry(legacy).load() }
            assertEquals("corrupt", Files.readString(record))
            assertEquals("legacy bytes", Files.readString(marker))
            Files.delete(record)
            assertFails { DesktopAccountRegistry(legacy).load() } // existing secondary data must not be orphaned
        } finally { root.toFile().deleteRecursively() }
    }

    @Test fun metadataPinsOldWindowsLocationEvenAfterLegacySessionIsEmpty() {
        val root = Files.createTempDirectory("kmp-account-location-test")
        try {
            val home = Files.createDirectories(root.resolve("home"))
            val roaming = Files.createDirectories(root.resolve("appdata"))
            val legacy = Files.createDirectories(home.resolve(".beygram-kmp/tdlib"))
            val fresh = roaming.resolve("BeyGram-KMP/tdlib")
            val storage = DesktopAccountRegistry(legacy)
            val initial = storage.load()
            storage.save(initial.add(storage.allocate(initial)))
            assertEquals(legacy, WindowsSession.resolve(true, home, roaming))
            Files.createDirectories(fresh); Files.writeString(fresh.resolve("db-fixture"), "other")
            assertFails { WindowsSession.resolve(true, home, roaming) }
        } finally { root.toFile().deleteRecursively() }
    }
}
