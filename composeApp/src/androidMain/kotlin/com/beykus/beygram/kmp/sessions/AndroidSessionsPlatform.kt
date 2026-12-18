package com.beykus.beygram.kmp.sessions

import android.text.format.DateUtils
import java.text.DateFormat
import java.util.Date

actual fun formatSessionTimestamp(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Not specified"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(epochSeconds * 1000L))
}

actual fun formatSessionRelativeActivity(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Activity unknown"
    val millis = epochSeconds * 1000L
    val now = System.currentTimeMillis()
    val relative = if (now - millis < DateUtils.MINUTE_IN_MILLIS) {
        "just now"
    } else {
        DateUtils.getRelativeTimeSpanString(
            millis,
            now,
            DateUtils.MINUTE_IN_MILLIS,
            DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
    }
    return "Last active: $relative"
}
