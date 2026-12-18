package com.beykus.beygram.kmp

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** Host owns a sandbox-scoped gateway for the life of its scene. */
fun BeyGramViewController(gateway: Telegram): UIViewController = ComposeUIViewController { App(gateway) }
