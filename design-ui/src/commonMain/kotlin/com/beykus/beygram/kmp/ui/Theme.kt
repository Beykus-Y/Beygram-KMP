package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

enum class BeyGramThemeMode { System, Light, Dark, Amoled }
enum class BeyGramStyle { Material, LiquidGlass, MaterialClassic }

/**
 * Flat semantic tokens for the Telegram-Desktop-density workspace.
 * The legacy names (background, surface, soft, selection, outgoing...) are kept so dialogs and
 * secondary screens keep compiling; the desktop chrome reads the explicit panel/rail/feed tokens.
 */
@Immutable
data class WorkspacePalette(
    val background: Color,
    val surface: Color,
    val soft: Color,
    val line: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accentInk: Color,
    val onAccent: Color,
    val selection: Color,
    val outgoing: Color,
    /** Left folder rail fill. */
    val rail: Color = background,
    /** Chat list, chat header, composer and profile inspector fill. */
    val panel: Color = surface,
    /** Message feed body; darker than the side panels in dark mode. */
    val feed: Color = background,
    /** Flat row / control hover fill. */
    val hover: Color = soft,
    /** Selected chat row fill (never outlined). */
    val activeRow: Color = selection,
    /** Flat search field fill. */
    val searchField: Color = soft,
    /** Flat action tile fill. */
    val card: Color = soft,
    /** Incoming / outgoing bubble fills. */
    val incomingBubble: Color = surface,
    val outgoingBubble: Color = outgoing,
    /** Slim player strip fill. */
    val playerBar: Color = soft,
    val focus: Color = accent,
    val disabled: Color = muted.copy(alpha = 0.45f),
    val online: Color = Color(0xFF4CC38A),
)

internal val warmDark = WorkspacePalette(
    background = Color(0xFF0E1015),
    surface = Color(0xFF171920),
    soft = Color(0xFF222530),
    line = Color(0xFF232732),
    text = Color(0xFFECEFF4),
    muted = Color(0xFF8B92A5),
    accent = Color(0xFF8E7BFF),
    accentInk = Color(0xFFB7ABFF),
    onAccent = Color(0xFF111318),
    selection = Color(0xFF29263D),
    outgoing = Color(0xFF3B3166),
    rail = Color(0xFF111318),
    panel = Color(0xFF171920),
    feed = Color(0xFF0E1015),
    hover = Color(0xFF1E212B),
    activeRow = Color(0xFF29263D),
    searchField = Color(0xFF222530),
    card = Color(0xFF222530),
    incomingBubble = Color(0xFF1C1F28),
    outgoingBubble = Color(0xFF3B3166),
    playerBar = Color(0xFF1D202A),
    focus = Color(0xFF8E7BFF),
    disabled = Color(0xFF575D6D),
    online = Color(0xFF4CC38A),
)

internal val warmLight = WorkspacePalette(
    background = Color(0xFFE9ECF2),
    surface = Color(0xFFFFFFFF),
    soft = Color(0xFFF4F5F8),
    line = Color(0xFFE1E4EC),
    text = Color(0xFF1B1D22),
    muted = Color(0xFF5F6B80),
    accent = Color(0xFF6A4FDC),
    accentInk = Color(0xFF4B33B5),
    onAccent = Color(0xFFFFFFFF),
    selection = Color(0xFFE4E0F8),
    outgoing = Color(0xFFE6DFFF),
    rail = Color(0xFFF4F5F8),
    panel = Color(0xFFFFFFFF),
    feed = Color(0xFFE9ECF2),
    hover = Color(0xFFF0F2F7),
    activeRow = Color(0xFFE4E0F8),
    searchField = Color(0xFFEEF1F6),
    card = Color(0xFFF4F5F8),
    incomingBubble = Color(0xFFFFFFFF),
    outgoingBubble = Color(0xFFE6DFFF),
    playerBar = Color(0xFFF4F5F8),
    focus = Color(0xFF6A4FDC),
    disabled = Color(0xFFB1B7C5),
    online = Color(0xFF177354),
)

internal val workspacePalette = staticCompositionLocalOf { warmDark }
internal val workspaceStyle = staticCompositionLocalOf { BeyGramStyle.Material }

@Composable
fun BeyGramTheme(
    mode: BeyGramThemeMode = BeyGramThemeMode.Dark,
    style: BeyGramStyle = BeyGramStyle.Material,
    content: @Composable () -> Unit,
) {
    val dark = when (mode) {
        BeyGramThemeMode.System -> isSystemInDarkTheme()
        BeyGramThemeMode.Light -> false
        else -> true
    }
    val p = if (dark) warmDark else warmLight
    val base = if (dark) darkColorScheme() else lightColorScheme()
    val scheme = base.copy(
        primary = p.accent,
        onPrimary = p.onAccent,
        primaryContainer = p.selection,
        onPrimaryContainer = p.accentInk,
        secondary = p.accent,
        onSecondary = p.onAccent,
        secondaryContainer = p.selection,
        onSecondaryContainer = p.accentInk,
        background = p.feed,
        onBackground = p.text,
        surface = p.panel,
        onSurface = p.text,
        surfaceVariant = p.card,
        onSurfaceVariant = p.muted,
        outline = p.line,
        outlineVariant = p.line,
        error = if (dark) Color(0xFFF97066) else Color(0xFFB42318),
        onError = if (dark) Color(0xFF2A0A08) else Color.White,
    )
    val shapes = when (style) {
        BeyGramStyle.MaterialClassic -> Shapes(
            RoundedCornerShape(4.dp), RoundedCornerShape(6.dp),
            RoundedCornerShape(8.dp), RoundedCornerShape(10.dp), RoundedCornerShape(12.dp),
        )
        BeyGramStyle.Material -> Shapes()
        BeyGramStyle.LiquidGlass -> Shapes(
            RoundedCornerShape(8.dp), RoundedCornerShape(12.dp),
            RoundedCornerShape(18.dp), RoundedCornerShape(22.dp), RoundedCornerShape(26.dp),
        )
    }
    CompositionLocalProvider(workspacePalette provides p, workspaceStyle provides style) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
    }
}
