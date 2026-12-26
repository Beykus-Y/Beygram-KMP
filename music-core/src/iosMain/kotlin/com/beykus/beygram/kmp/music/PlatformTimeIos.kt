package com.beykus.beygram.kmp.music

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

internal actual fun platformTimeMillis(): Long = (NSDate().timeIntervalSince1970 * 1000.0).toLong()
