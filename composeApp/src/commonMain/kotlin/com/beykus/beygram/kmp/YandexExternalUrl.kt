package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable

/** Returns a best-effort opener for https URLs. Never throws; returns false when no browser could be opened. */
@Composable internal expect fun rememberExternalUrlOpener(): (String) -> Boolean
