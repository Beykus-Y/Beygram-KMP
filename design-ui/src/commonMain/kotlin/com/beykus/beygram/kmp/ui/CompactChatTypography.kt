package com.beykus.beygram.kmp.ui

import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Android 0.0.9.0 Type.kt: the three implemented styles all use the platform
 * default family (Roboto on Android). Their bodyLarge tracking is M2 0sp,
 * M3 0.5sp, Liquid Glass -0.05sp; bodyLarge line heights are 24/24/21sp.
 * Never install a Font or apply this scope to the wide workspace/theme.
 * Explicit component sizes/line boxes still take precedence over this base.
 */
internal fun compactChatTextStyle(geometry: WorkspaceGeometry): TextStyle = TextStyle(
    fontFamily = FontFamily.Default,
    fontWeight = FontWeight.Normal,
    fontSize = 16.sp,
    lineHeight = if (geometry.glass) 21.sp else 24.sp,
    letterSpacing = when {
        geometry.glass -> (-0.05).sp
        geometry.tonal -> 0.5.sp
        else -> 0.sp
    },
)

@Composable
internal fun workspaceChatTextStyle(compact: Boolean = true): TextStyle =
    if (compact) compactChatTextStyle(workspaceGeometry()) else LocalTextStyle.current
