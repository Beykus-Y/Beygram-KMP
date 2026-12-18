package com.beykus.beygram.kmp.sessions

import java.text.DateFormat
import java.util.Date

actual fun formatSessionTimestamp(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Не указано"
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        .format(Date(epochSeconds * 1000L))
}

actual fun formatSessionRelativeActivity(epochSeconds: Long): String {
    if (epochSeconds <= 0L) return "Активность неизвестна"
    val diffSec = ((System.currentTimeMillis() / 1000L) - epochSeconds).coerceAtLeast(0L)
    val relative = when {
        diffSec < 60L -> "только что"
        diffSec < 3_600L -> "${diffSec / 60L} мин назад"
        diffSec < 86_400L -> "${diffSec / 3_600L} ч назад"
        diffSec < 86_400L * 30L -> "${diffSec / 86_400L} дн. назад"
        else -> formatSessionTimestamp(epochSeconds)
    }
    return "Последняя активность: $relative"
}
