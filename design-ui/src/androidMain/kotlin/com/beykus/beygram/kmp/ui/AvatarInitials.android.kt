package com.beykus.beygram.kmp.ui

import android.icu.text.BreakIterator

internal actual fun firstInitialCluster(text: String): String {
    if (text.isEmpty()) return ""
    return BreakIterator.getCharacterInstance().run {
        setText(text)
        val end = next()
        if (end > 0) text.substring(0,end) else firstInitialClusterPortable(text)
    }
}
