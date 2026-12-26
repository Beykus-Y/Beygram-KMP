package com.beykus.beygram.kmp

import androidx.compose.ui.Modifier

/**
 * Root opt-in for Android UI Automator: with testTagsAsResourceId Compose exposes Modifier.testTag
 * values as `resource-id` in `uiautomator dump`. Inert on Desktop/iOS.
 */
internal expect fun Modifier.appTestTagsAsResourceId(): Modifier
