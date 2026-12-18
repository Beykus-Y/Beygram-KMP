package com.beykus.beygram.kmp

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

internal fun openExternalUrl(context: Context, url: String): Boolean {
    if (!url.startsWith("https://", ignoreCase = true)) return false
    if (url.any { it.isWhitespace() || it.code < 0x20 }) return false
    return try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (_: Exception) {
        false
    }
}

@Composable
internal actual fun rememberExternalUrlOpener(): (String) -> Boolean {
    val context = LocalContext.current
    return remember(context) {
        { url -> openExternalUrl(context, url) }
    }
}
