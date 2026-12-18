package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.awt.Desktop
import java.net.URI

internal fun openExternalUrl(url: String): Boolean {
    if (!url.startsWith("https://", ignoreCase = true)) return false
    if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
    return try {
        if (!Desktop.isDesktopSupported()) return false
        val desktop = Desktop.getDesktop()
        if (!desktop.isSupported(Desktop.Action.BROWSE)) return false
        desktop.browse(URI(url))
        true
    } catch (_: Exception) {
        false
    }
}

@Composable
internal actual fun rememberExternalUrlOpener(): (String) -> Boolean = remember {
    { url -> openExternalUrl(url) }
}
