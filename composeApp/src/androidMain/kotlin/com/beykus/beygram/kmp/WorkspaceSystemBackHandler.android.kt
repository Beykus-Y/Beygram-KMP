package com.beykus.beygram.kmp

import androidx.compose.runtime.Composable

import androidx.activity.compose.BackHandler

@Composable
internal actual fun WorkspaceSystemBackHandler(enabled: Boolean, onBack: () -> Unit) {
    BackHandler(enabled = enabled, onBack = onBack)
}
