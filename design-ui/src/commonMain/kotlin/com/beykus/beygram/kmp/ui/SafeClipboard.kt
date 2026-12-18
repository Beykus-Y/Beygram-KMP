package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString

const val CLIPBOARD_BUSY_MESSAGE = "Буфер обмена занят, попробуйте ещё раз"

/**
 * Retries a clipboard write operation up to [maxAttempts] times when the OS clipboard is temporarily
 * locked (e.g. Windows `IllegalStateException: cannot open system clipboard`).
 * Never throws; returns `true` only when the write actually succeeded.
 */
internal fun writeClipboardWithRetry(
    maxAttempts: Int = 5,
    baseDelayMs: Long = 45L,
    sleep: (Long) -> Unit = {},
    isRetryable: (Throwable) -> Boolean = { it is IllegalStateException },
    isSuppressed: (Throwable) -> Boolean = { it is IllegalStateException || it is SecurityException },
    writer: () -> Unit,
): Boolean {
    val attempts = maxAttempts.coerceAtLeast(1)
    for (attempt in 1..attempts) {
        try {
            writer()
            return true
        } catch (t: Throwable) {
            if (!isSuppressed(t)) return false
            if (!isRetryable(t) || attempt >= attempts) return false
            try {
                sleep(baseDelayMs + (attempt - 1) * 10L)
            } catch (_: Throwable) {
                return false
            }
        }
    }
    return false
}

/**
 * Platform-native safe clipboard write. On Desktop writes directly to the AWT system clipboard with
 * retry/backoff and returns `true`/`false` without showing native Swing error dialogs.
 * Returns `null` when the platform should delegate to Compose's [LocalClipboardManager].
 */
expect fun safeSetClipboardTextPlatform(text: String): Boolean?

/**
 * Safe one-shot clipboard write helper for non-Composable code.
 */
fun safeSetClipboardText(text: String): Boolean = safeSetClipboardTextPlatform(text) ?: false

/**
 * Composable helper that safely writes plain text to the system clipboard and returns `true` only
 * when the write succeeded. On Desktop uses [safeSetClipboardTextPlatform] (with retry/backoff);
 * on Android/iOS wraps [LocalClipboardManager.setText] in a non-throwing guard.
 */
@Composable
fun rememberSafeClipboardCopy(): (String) -> Boolean {
    val fallbackClipboard = LocalClipboardManager.current
    return remember(fallbackClipboard) {
        { text: String ->
            val nativeResult = safeSetClipboardTextPlatform(text)
            if (nativeResult != null) {
                nativeResult
            } else {
                try {
                    fallbackClipboard.setText(AnnotatedString(text))
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }
}
