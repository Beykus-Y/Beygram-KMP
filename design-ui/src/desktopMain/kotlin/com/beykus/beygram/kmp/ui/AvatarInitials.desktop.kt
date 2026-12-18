package com.beykus.beygram.kmp.ui

private val grapheme = Regex("\\X")
internal actual fun firstInitialCluster(text: String): String =
    grapheme.find(text)?.value.orEmpty()
