package com.beykus.beygram.kmp

import androidx.compose.runtime.staticCompositionLocalOf

/** An extracted launcher smoke may exercise the real app without configuring TDLib credentials. */
internal val AllowEmbeddedTelegramIdentity = staticCompositionLocalOf { true }

/** Application identity is extractable from builds; account tokens/credentials never belong here. */
internal class TelegramAppIdentity(val id: Int, val hash: String)
