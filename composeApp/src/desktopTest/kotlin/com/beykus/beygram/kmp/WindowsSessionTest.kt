package com.beykus.beygram.kmp

import java.nio.file.Files
import kotlin.test.*

class WindowsSessionTest {
    @Test fun onlyDisposableProfilesAreUsed() {
        val temp = Files.createTempDirectory("bg-session-test")
        try {
            val home = temp.resolve("home"); val roaming = temp.resolve("roaming")
            val fresh = roaming.resolve("BeyGram-KMP/tdlib"); val old = home.resolve(".beygram-kmp/tdlib")
            assertEquals(fresh, WindowsSession.resolve(true,home,roaming))
            assertFalse(Files.exists(fresh))
            Files.createDirectories(old); Files.writeString(old.resolve("db"), "owner-fixture")
            assertEquals(old, WindowsSession.resolve(true,home,roaming))
            assertEquals(old, WindowsSession.resolve(true,home,null))
            WindowsSession.lock(old).use { assertFails { WindowsSession.lock(old) } }
            Files.createDirectories(fresh); Files.writeString(fresh.resolve("db"), "other-fixture")
            assertFails { WindowsSession.resolve(true,home,roaming) }
            assertEquals("owner-fixture", Files.readString(old.resolve("db")))
            assertEquals("other-fixture", Files.readString(fresh.resolve("db")))
        } finally { temp.toFile().deleteRecursively() }
    }
}
