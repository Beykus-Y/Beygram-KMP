package com.beykus.beygram.kmp.notifications

// iOS notification delivery is not implemented. Do not expose a working-looking settings UI
// or run a less capable word matcher for this platform.
internal actual val triggerWordsSupported = false
internal actual fun platformTriggerDisk(databaseDirectory: String): TriggerDisk = object : TriggerDisk {
    override fun read(account: Long): String? = null
    override fun write(account: Long,value: String) = error("Trigger words unsupported on iOS")
}
internal actual fun foldTriggerText(text: String,ignoreCase: Boolean): String = ""
internal actual fun containsTriggerWord(text: String,pattern: String): Boolean = false
