package com.beykus.beygram.kmp

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController

/** Host owns a sandbox-scoped gateway for the life of its scene. */
fun BeyGramViewController(gateway: Telegram): UIViewController = ComposeUIViewController { App(gateway) }

/** The iOS host supplies an application-private storage path and owns this gateway's lifecycle. */
fun createBeyGramGateway(databaseDirectory: String): Telegram {
    require(databaseDirectory.isNotBlank())
    return TdGateway(databaseDirectory)
}
