package com.beykus.beygram.kmp.sessions

actual fun formatSessionTimestamp(epochSeconds: Long): String =
    if (epochSeconds <= 0L) "Not specified" else "${epochSeconds}s"

actual fun formatSessionRelativeActivity(epochSeconds: Long): String =
    if (epochSeconds <= 0L) "Activity unknown" else "Last active: ${epochSeconds}s"
