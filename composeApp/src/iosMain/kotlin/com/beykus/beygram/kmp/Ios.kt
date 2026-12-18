package com.beykus.beygram.kmp

import androidx.compose.ui.window.ComposeUIViewController
import platform.UIKit.UIViewController
import platform.Foundation.NSUserDefaults
import com.beykus.beygram.kmp.ui.AppearanceStore

/** Host owns a sandbox-scoped gateway for the life of its scene. */
fun BeyGramViewController(gateway: Telegram): UIViewController =
    ComposeUIViewController { App(gateway, appearanceStore = IosAppearance) }

private object IosAppearance : AppearanceStore {
    private const val Key = "com.beykus.beygram.kmp.workspace.appearance"
    private val preferences get() = NSUserDefaults.standardUserDefaults
    override fun read(): String? = preferences.stringForKey(Key)
    override fun write(record: String) { preferences.setObject(record, forKey = Key) }
}

/** The iOS host supplies an application-private storage path and owns this gateway's lifecycle. */
fun createBeyGramGateway(databaseDirectory: String): Telegram {
    require(databaseDirectory.isNotBlank())
    return TdGateway(databaseDirectory)
}
