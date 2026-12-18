package com.beykus.beygram.kmp.sessions

actual fun formatSessionTimestamp(epochSeconds: Long): String =
    if (epochSeconds <= 0L) "Не указано" else "${epochSeconds} с"

actual fun formatSessionRelativeActivity(epochSeconds: Long): String =
    if (epochSeconds <= 0L) "Активность неизвестна" else "Последняя активность: ${epochSeconds} с"
