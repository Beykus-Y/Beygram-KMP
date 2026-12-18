package com.beykus.beygram.kmp.search

import platform.Foundation.NSDate
import platform.Foundation.timeIntervalSince1970

internal actual fun currentEpochSeconds(): Long = NSDate().timeIntervalSince1970.toLong()
