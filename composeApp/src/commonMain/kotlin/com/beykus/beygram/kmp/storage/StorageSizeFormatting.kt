package com.beykus.beygram.kmp.storage

import kotlin.math.roundToLong

fun formatStorageSize(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = arrayOf("B", "KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    return if (unitIndex == 0) {
        "$bytes B"
    } else {
        val tenths = (value * 10.0).roundToLong()
        val whole = tenths / 10L
        val frac = tenths % 10L
        if (frac == 0L || whole >= 100L) "$whole ${units[unitIndex]}" else "$whole.$frac ${units[unitIndex]}"
    }
}
