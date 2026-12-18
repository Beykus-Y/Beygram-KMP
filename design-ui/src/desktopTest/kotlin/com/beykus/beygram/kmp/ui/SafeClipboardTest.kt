package com.beykus.beygram.kmp.ui

import java.awt.HeadlessException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SafeClipboardTest {
    @Test
    fun retriesWhenWindowsClipboardIsBusyAndSucceeds() {
        var attempts = 0
        val delays = mutableListOf<Long>()
        val ok = writeClipboardWithRetry(
            maxAttempts = 5,
            baseDelayMs = 40L,
            sleep = { delays += it },
            isRetryable = { it is IllegalStateException },
            isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
        ) {
            attempts++
            if (attempts <= 2) throw IllegalStateException("cannot open system clipboard")
        }
        assertTrue(ok)
        assertEquals(3, attempts)
        assertEquals(listOf(40L, 50L), delays)
    }

    @Test
    fun singleAttemptModeNeverSleepsAndReportsFailure() {
        var attempts = 0
        val ok = writeClipboardWithRetry(
            maxAttempts = 1,
            baseDelayMs = 45L,
            sleep = { error("single-attempt clipboard write must not sleep") },
            isRetryable = { it is IllegalStateException },
            isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
        ) {
            attempts++
            throw IllegalStateException("cannot open system clipboard")
        }
        assertFalse(ok)
        assertEquals(1, attempts)
    }

    @Test
    fun returnsFalseWithoutThrowingWhenAllRetriesFail() {
        var attempts = 0
        val delays = mutableListOf<Long>()
        val ok = writeClipboardWithRetry(
            maxAttempts = 5,
            baseDelayMs = 35L,
            sleep = { delays += it },
            isRetryable = { it is IllegalStateException },
            isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
        ) {
            attempts++
            throw IllegalStateException("cannot open system clipboard")
        }
        assertFalse(ok)
        assertEquals(5, attempts)
        assertEquals(4, delays.size)
    }

    @Test
    fun returnsFalseImmediatelyOnHeadlessOrSecurityException() {
        var attempts = 0
        val okHeadless = writeClipboardWithRetry(
            maxAttempts = 5,
            sleep = { error("should not sleep") },
            isRetryable = { it is IllegalStateException },
            isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
        ) {
            attempts++
            throw HeadlessException("no display")
        }
        assertFalse(okHeadless)
        assertEquals(1, attempts)

        var secAttempts = 0
        val okSecurity = writeClipboardWithRetry(
            maxAttempts = 5,
            sleep = { error("should not sleep") },
            isRetryable = { it is IllegalStateException },
            isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
        ) {
            secAttempts++
            throw SecurityException("denied")
        }
        assertFalse(okSecurity)
        assertEquals(1, secAttempts)
    }
}
