package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.YandexTokens
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class YandexTokensStoreDesktopTest {
    @Test
    fun roundTripsTokensWithoutPlaintextOnDisk() {
        val dir = Files.createTempDirectory("beygram-tokens-test")
        try {
            val file = dir.resolve("yandex-tokens.properties")
            val store = DesktopYandexTokensStore(file)
            val tokens = YandexTokens(accessToken = "access-secret-value", refreshToken = "refresh-secret-value", expiresAtMs = 123456789L)
            store.write(tokens)
            assertTrue(Files.exists(file))
            val raw = Files.readAllBytes(file)
            val rawText = raw.decodeToString()
            assertFalse("access-secret-value" in rawText, "access token must not be stored in plaintext")
            assertFalse("refresh-secret-value" in rawText, "refresh token must not be stored in plaintext")
            val loaded = store.read()
            assertNotNull(loaded)
            assertEquals("access-secret-value", loaded.accessToken)
            assertEquals("refresh-secret-value", loaded.refreshToken)
            assertEquals(123456789L, loaded.expiresAtMs)
            store.write(null)
            assertFalse(Files.exists(file))
            assertNull(store.read())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun readsLegacyPlaintextPropertiesForMigration() {
        val dir = Files.createTempDirectory("beygram-tokens-legacy")
        try {
            val file = dir.resolve("yandex-tokens.properties")
            Files.writeString(file, "access_token=legacy-access\nrefresh_token=legacy-refresh\nexpires_at_ms=42\n")
            val store = DesktopYandexTokensStore(file)
            val loaded = store.read()
            assertNotNull(loaded)
            assertEquals("legacy-access", loaded.accessToken)
            assertEquals("legacy-refresh", loaded.refreshToken)
            // Next write migrates the file to the DPAPI/encrypted format.
            store.write(loaded)
            val text = Files.readAllBytes(file).decodeToString()
            assertFalse("legacy-access" in text)
            assertEquals("legacy-access", store.read()?.accessToken)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun corruptCiphertextReturnsNullWithoutThrowing() {
        val dir = Files.createTempDirectory("beygram-tokens-corrupt")
        try {
            val file = dir.resolve("yandex-tokens.properties")
            Files.write(file, "BGTOK2|not-a-valid-dpapi-blob".encodeToByteArray())
            val store = DesktopYandexTokensStore(file)
            assertNull(store.read())
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun dpapiRoundTripWhenAvailable() {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) return
        val plain = "secret-token-material".encodeToByteArray()
        val protectedBytes = DesktopDpapi.protect(plain)
        assertNotNull(protectedBytes, "CryptProtectData should work on Windows")
        assertFalse(protectedBytes.contentEquals(plain))
        val unprotected = DesktopDpapi.unprotect(protectedBytes)
        assertNotNull(unprotected)
        assertTrue(unprotected.contentEquals(plain))
        assertNull(DesktopDpapi.unprotect(byteArrayOf(1, 2, 3, 4)))
    }
}
