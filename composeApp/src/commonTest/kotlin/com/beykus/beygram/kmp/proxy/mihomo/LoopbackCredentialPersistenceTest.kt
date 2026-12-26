package com.beykus.beygram.kmp.proxy.mihomo

import kotlin.test.*

class LoopbackCredentialPersistenceTest {
    @Test fun encryptionFailureNeverWritesEitherMember() {
        for (failOn in listOf("fixture-user", "fixture-password")) {
            var writes = 0
            assertFailsWith<IllegalStateException> {
                persistEncryptedLoopbackCredentials(
                    "fixture-user", "fixture-password",
                    { if (it == failOn) null else "enc1:encrypted" },
                    { it.startsWith("enc1:") },
                ) { _, _ -> writes++; true }
            }
            assertEquals(0, writes)
        }
    }

    @Test fun successfulPairWriteAndCommitFailureAreDistinguished() {
        val pairs = mutableListOf<Pair<String, String>>()
        val encrypt: (String) -> String = { if (it == "user") "enc1:a" else "enc1:b" }
        val encrypted: (String) -> Boolean = { it.startsWith("enc1:") }
        persistEncryptedLoopbackCredentials("user", "password", encrypt, encrypted) { u,p ->
            pairs += u to p
            true
        }
        assertEquals(listOf("enc1:a" to "enc1:b"), pairs)
        assertFailsWith<IllegalStateException> {
            persistEncryptedLoopbackCredentials("user", "password", encrypt, encrypted) { _,_ -> false }
        }
        assertFailsWith<IllegalStateException> {
            persistEncryptedLoopbackCredentials("user", "password", { it }, encrypted) { _,_ ->
                fail("Plaintext must not be written")
            }
        }
    }
}
