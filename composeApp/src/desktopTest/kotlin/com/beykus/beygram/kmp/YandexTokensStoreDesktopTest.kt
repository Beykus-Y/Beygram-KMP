package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.music.YandexTokens
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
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
            val loaded = DesktopYandexTokensStore(file).read()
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
            // Next write migrates the file to the authenticated encrypted format.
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
    fun posixKeyLossTamperingAndInsecurePermissionsFailClosed() {
        val dir = Files.createTempDirectory("beygram-tokens-posix")
        try {
            if (!Files.getFileStore(dir).supportsFileAttributeView("posix")) return
            val file = dir.resolve("tokens.properties")
            val key = dir.resolve("tokens.properties.key")
            val store = DesktopYandexTokensStore(file)
            val tokens = YandexTokens("test-access", "test-refresh", 42L)
            store.write(tokens)
            val strict = PosixFilePermissions.fromString("rw-------")
            assertEquals(strict, Files.getPosixFilePermissions(file))
            assertEquals(strict, Files.getPosixFilePermissions(key))
            assertEquals(tokens, DesktopYandexTokensStore(file).read())
            val encrypted = Files.readAllBytes(file)
            store.write(tokens)
            assertFalse(encrypted.contentEquals(Files.readAllBytes(file)), "fresh AES-GCM nonce required")
            Files.write(file, encrypted.copyOf().apply { this[lastIndex] = (this[lastIndex].toInt() xor 1).toByte() })
            assertNull(store.read())
            Files.write(file, encrypted)
            Files.setPosixFilePermissions(key, strict + PosixFilePermission.GROUP_READ)
            assertNull(store.read())
            store.write(YandexTokens("replacement", null, 0L))
            assertTrue(encrypted.contentEquals(Files.readAllBytes(file)), "insecure key must not overwrite ciphertext")
            Files.setPosixFilePermissions(key, strict)
            Files.delete(key)
            assertNull(store.read())
            assertFalse(Files.exists(key), "read must not invent a key for an old ciphertext")
            val other = dir.resolve("external-key")
            Files.write(other, ByteArray(32))
            Files.createSymbolicLink(key, other)
            assertNull(store.read())
            store.write(YandexTokens("replacement", null, 0L))
            assertTrue(encrypted.contentEquals(Files.readAllBytes(file)))
            assertTrue(Files.readAllBytes(other).contentEquals(ByteArray(32)), "must never write through a key symlink")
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
