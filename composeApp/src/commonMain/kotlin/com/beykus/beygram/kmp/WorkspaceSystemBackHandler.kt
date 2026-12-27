package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable

/** In-app Back only on platforms that have a system back dispatcher. */
@Composable
internal expect fun WorkspaceSystemBackHandler(enabled: Boolean, onBack: () -> Unit)
