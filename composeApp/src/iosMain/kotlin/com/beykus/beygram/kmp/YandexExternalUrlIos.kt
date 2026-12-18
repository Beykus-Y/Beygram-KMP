package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

internal fun openExternalUrl(url: String): Boolean = false

@Composable
internal actual fun rememberExternalUrlOpener(): (String) -> Boolean = remember {
    { url -> openExternalUrl(url) }
}
