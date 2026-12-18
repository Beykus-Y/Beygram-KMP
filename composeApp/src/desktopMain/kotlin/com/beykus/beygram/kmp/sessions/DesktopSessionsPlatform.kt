package com.beykus.beygram.kmp.sessions

import java.text.DateFormat
import java.util.Date

actual fun formatSessionTimestamp(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Not specified"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(epochSeconds * 1000L))
}

actual fun formatSessionRelativeActivity(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Activity unknown"
    val diffSec = ((System.currentTimeMillis() / 1000L) - epochSeconds).coerceAtLeast(0L)
    val relative = when {
        diffSec < 60L -> "just now"
        diffSec < 3_600L -> "${diffSec / 60L}m ago"
        diffSec < 86_400L -> "${diffSec / 3_600L}h ago"
        diffSec < 86_400L * 30L -> "${diffSec / 86_400L}d ago"
        else -> formatSessionTimestamp(epochSeconds)
    }
    return "Last active: $relative"
}
