package com.beykus.beygram.kmp.ui

import java.awt.HeadlessException
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

actual fun safeSetClipboardTextPlatform(text: String): Boolean? = writeClipboardWithRetry(
    maxAttempts = 5,
    baseDelayMs = 45L,
    sleep = { ms -> Thread.sleep(ms) },
    isRetryable = { it is IllegalStateException },
    isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
) {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    clipboard.setContents(StringSelection(text), null)
}
