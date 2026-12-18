package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

enum class BeyGramThemeMode { System, Light, Dark, Amoled }
enum class BeyGramStyle { Material, LiquidGlass, MaterialClassic }

@Immutable
data class WorkspacePalette(
    val background: Color, val surface: Color, val soft: Color, val line: Color,
    val text: Color, val muted: Color, val accent: Color, val accentInk: Color,
    val onAccent: Color, val selection: Color, val outgoing: Color,
)

// Warm presets ported from the Android client's ui/theme/Color.kt.
internal val warmLight = WorkspacePalette(
    Color(0xFFFAF8F5), Color.White, Color(0xFFF3EFEA), Color(0xFFECE7E0),
    Color(0xFF1E1B18), Color(0xFF67625B), Color(0xFF6A4FDC), Color(0xFF4B33B5),
    Color.White, Color(0xFFEEE9FE), Color(0xFFE6DEFD),
)
internal val warmDark = WorkspacePalette(
    Color(0xFF161417), Color(0xFF1F1C21), Color(0xFF2A262C), Color(0xFF2E2A30),
    Color(0xFFF3EFEA), Color(0xFFA39C95), Color(0xFFA894FF), Color(0xFFCFC4FF),
    Color(0xFF16131F), Color(0xFF2D2750), Color(0xFF2E2952),
)
internal val workspacePalette = staticCompositionLocalOf { warmLight }
internal val workspaceStyle = staticCompositionLocalOf { BeyGramStyle.Material }

@Composable
fun BeyGramTheme(
    mode: BeyGramThemeMode = BeyGramThemeMode.System,
    style: BeyGramStyle = BeyGramStyle.LiquidGlass,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        BeyGramThemeMode.System -> isSystemInDarkTheme()
        BeyGramThemeMode.Light -> false
        else -> true
    }
    val p = when {
        mode == BeyGramThemeMode.Amoled -> warmDark.copy(background = Color.Black, surface = Color(0xFF141419))
        dark -> warmDark
        else -> warmLight
    }
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(primary = p.accent, onPrimary = p.onAccent,
        primaryContainer = p.selection, onPrimaryContainer = p.accentInk,
        background = p.background, onBackground = p.text, surface = p.surface,
        onSurface = p.text, surfaceVariant = p.soft, onSurfaceVariant = p.muted,
        outlineVariant = p.line)
    val shapes = when (style) {
        BeyGramStyle.MaterialClassic -> Shapes(RoundedCornerShape(4.dp), RoundedCornerShape(6.dp),
            RoundedCornerShape(8.dp), RoundedCornerShape(10.dp), RoundedCornerShape(12.dp))
        BeyGramStyle.Material -> Shapes()
        BeyGramStyle.LiquidGlass -> Shapes(RoundedCornerShape(8.dp), RoundedCornerShape(12.dp),
            RoundedCornerShape(18.dp), RoundedCornerShape(22.dp), RoundedCornerShape(26.dp))
    }
    CompositionLocalProvider(workspacePalette provides p, workspaceStyle provides style) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
    }
}
