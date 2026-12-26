package com.beykus.beygram.kmp.ghost

import platform.Foundation.NSUserDefaults

/** iOS persistence backed by standard user defaults keyed per database directory. Needs iOS compile check. */
internal class IosGhostModeStorage(private val key: String) : GhostModeStorage {
    private val defaults get() = NSUserDefaults.standardUserDefaults

    override fun read(): String? = defaults.stringForKey(key)

    override fun write(text: String) {
        defaults.setObject(text, forKey = key)
    }
}

internal actual fun platformGhostModeStorage(databaseDirectory: String): GhostModeStorage =
    IosGhostModeStorage("beygram.ghost.mode.$databaseDirectory")
