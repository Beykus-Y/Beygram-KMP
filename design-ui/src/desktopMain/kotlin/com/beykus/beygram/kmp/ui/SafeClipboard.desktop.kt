package com.beykus.beygram.kmp.ui

import java.awt.HeadlessException
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection

actual fun safeSetClipboardTextPlatform(text: String): Boolean? = writeClipboardWithRetry(
    // Single attempt on the caller (EDT) thread: never Thread.sleep on the UI thread.
    // A busy Windows clipboard returns false and the UI shows CLIPBOARD_BUSY_MESSAGE.
    maxAttempts = 1,
    baseDelayMs = 45L,
    sleep = {},
    isRetryable = { it is IllegalStateException },
    isSuppressed = { it is IllegalStateException || it is HeadlessException || it is SecurityException },
) {
    val clipboard = Toolkit.getDefaultToolkit().systemClipboard
    clipboard.setContents(StringSelection(text), null)
}
