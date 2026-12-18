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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

enum class BeyGramThemeMode { System, Light, Dark, Amoled }
enum class BeyGramStyle { Material, LiquidGlass, MaterialClassic }

/**
 * Semantic colour tokens for the workspace shell. Classic keeps the dense Telegram Desktop flat
 * palette, Material 3 maps the same semantic roles onto tonal surface containers, and Liquid Glass
 * lowers alphas so the blurred backdrop shows through translucent panels and bubbles.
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
    val rail: Color = background,
    val panel: Color = surface,
    val feed: Color = background,
    val hover: Color = soft,
    val activeRow: Color = selection,
    val searchField: Color = soft,
    val card: Color = soft,
    val incomingBubble: Color = surface,
    val outgoingBubble: Color = outgoing,
    val playerBar: Color = soft,
    val focus: Color = accent,
    val disabled: Color = muted.copy(alpha = 0.45f),
    val online: Color = Color(0xFF4CC38A),
    /** Specular glass rim / hairline border; must stay visible in both dark and Liquid Glass Light. */
    val rim: Color = line,
    /** Off-state switch track / slider track; contrast against panels must be >= 3:1. */
    val switchTrack: Color = muted,
    /** Secondary text drawn on [outgoingBubble]. */
    val outgoingMuted: Color = muted,
    /** "Favorite/liked" accent that passes WCAG AA on light surfaces. */
    val favorite: Color = Color(0xFFC2185B),
)

/** Shape/density tokens that change visibly between Classic, Material 3 and Liquid Glass. */
@Immutable
data class WorkspaceGeometry(
    val rowRadius: Dp,
    val rowInset: Dp,
    val rowHeight: Dp,
    val railItemRadius: Dp,
    val panelRadius: Dp,
    val panelGap: Dp,
    val searchRadius: Dp,
    val searchHeight: Dp,
    val bubbleRadius: Dp,
    val bubbleInnerRadius: Dp,
    val cardRadius: Dp,
    val buttonRadius: Dp,
    val roundButtons: Boolean,
    val classic: Boolean,
    val tonal: Boolean,
    val glass: Boolean,
    val dividers: Boolean,
)

internal val classicGeometry = WorkspaceGeometry(
    rowRadius = 6.dp, rowInset = 2.dp, rowHeight = 60.dp, railItemRadius = 4.dp,
    panelRadius = 0.dp, panelGap = 0.dp, searchRadius = 6.dp, searchHeight = 34.dp,
    bubbleRadius = 10.dp, bubbleInnerRadius = 4.dp, cardRadius = 6.dp, buttonRadius = 6.dp,
    roundButtons = false, classic = true, tonal = false, glass = false, dividers = true,
)

internal val material3Geometry = WorkspaceGeometry(
    rowRadius = 16.dp, rowInset = 8.dp, rowHeight = 64.dp, railItemRadius = 16.dp,
    panelRadius = 22.dp, panelGap = 8.dp, searchRadius = 22.dp, searchHeight = 42.dp,
    bubbleRadius = 20.dp, bubbleInnerRadius = 8.dp, cardRadius = 18.dp, buttonRadius = 22.dp,
    roundButtons = true, classic = false, tonal = true, glass = false, dividers = false,
)

internal val glassGeometry = WorkspaceGeometry(
    rowRadius = 16.dp, rowInset = 4.dp, rowHeight = 62.dp, railItemRadius = 18.dp,
    panelRadius = 22.dp, panelGap = 8.dp, searchRadius = 18.dp, searchHeight = 36.dp,
    bubbleRadius = 20.dp, bubbleInnerRadius = 8.dp, cardRadius = 18.dp, buttonRadius = 18.dp,
    roundButtons = true, classic = false, tonal = false, glass = true, dividers = false,
)

internal val LocalWorkspaceGeometry = staticCompositionLocalOf { classicGeometry }

@Composable
fun workspaceGeometry(): WorkspaceGeometry = LocalWorkspaceGeometry.current

// Classic: dense flat Telegram Desktop palette.
internal val warmLight = WorkspacePalette(
    background = Color(0xFFE9ECF2), surface = Color.White, soft = Color(0xFFF4F5F8),
    line = Color(0xFFE1E4EC), text = Color(0xFF1B1D22), muted = Color(0xFF5F6B80),
    accent = Color(0xFF6A4FDC), accentInk = Color(0xFF4B33B5), onAccent = Color.White,
    selection = Color(0xFFE4E0F8), outgoing = Color(0xFFE6DFFF), rail = Color(0xFFF4F5F8),
    panel = Color.White, feed = Color(0xFFE9ECF2), hover = Color(0xFFF0F2F7),
    activeRow = Color(0xFFE4E0F8), searchField = Color(0xFFEEF1F6), card = Color(0xFFF4F5F8),
    incomingBubble = Color.White, outgoingBubble = Color(0xFFE6DFFF), playerBar = Color(0xFFF4F5F8),
    focus = Color(0xFF6A4FDC), disabled = Color(0xFFB1B7C5), online = Color(0xFF177354),
    rim = Color(0xFFB9C0CF), switchTrack = Color(0xFF6B7388), outgoingMuted = Color(0xFF4F566B),
    favorite = Color(0xFFC2185B),
)
internal val warmDark = WorkspacePalette(
    background = Color(0xFF0E1015), surface = Color(0xFF171920), soft = Color(0xFF222530),
    line = Color(0xFF232732), text = Color(0xFFECEFF4), muted = Color(0xFF8B92A5),
    accent = Color(0xFF8E7BFF), accentInk = Color(0xFFB7ABFF), onAccent = Color(0xFF111318),
    selection = Color(0xFF29263D), outgoing = Color(0xFF3B3166), rail = Color(0xFF111318),
    panel = Color(0xFF171920), feed = Color(0xFF0E1015), hover = Color(0xFF1E212B),
    activeRow = Color(0xFF29263D), searchField = Color(0xFF222530), card = Color(0xFF222530),
    incomingBubble = Color(0xFF1C1F28), outgoingBubble = Color(0xFF3B3166), playerBar = Color(0xFF1D202A),
    focus = Color(0xFF8E7BFF), disabled = Color(0xFF575D6D), online = Color(0xFF4CC38A),
    rim = Color(0x66FFFFFF), switchTrack = Color(0xFF8B92A5), outgoingMuted = Color(0xFFD6CFF0),
    favorite = Color(0xFFFF8FB3),
)

// Material 3: tonal containers, soft purple family.
internal val m3Dark = warmDark.copy(
    background = Color(0xFF101216), feed = Color(0xFF101216), rail = Color(0xFF12141A),
    panel = Color(0xFF1A1D24), surface = Color(0xFF1A1D24), soft = Color(0xFF242832),
    card = Color(0xFF242832), searchField = Color(0xFF242832), hover = Color(0xFF2A2F3B),
    activeRow = Color(0xFF332C58), selection = Color(0xFF352D5D), line = Color(0xFF343948),
    incomingBubble = Color(0xFF222630), outgoingBubble = Color(0xFF433778),
    playerBar = Color(0xFF1E222B), text = Color(0xFFE9EBF2), muted = Color(0xFFA5ABBD),
    accent = Color(0xFFA894FF), accentInk = Color(0xFFD8D0FF), onAccent = Color(0xFF17131F),
    disabled = Color(0xFF656A78), online = Color(0xFF5BD3AB),
    rim = Color(0x66FFFFFF), switchTrack = Color(0xFF8B92A5), outgoingMuted = Color(0xFFD6CFF0),
    favorite = Color(0xFFFF8FB3),
)
internal val m3Light = WorkspacePalette(
    background = Color(0xFFF5F2FA), surface = Color(0xFFFFFFFF), soft = Color(0xFFECE7F5),
    line = Color(0xFFD9D2E5), text = Color(0xFF1C1B1F), muted = Color(0xFF5D5A66),
    accent = Color(0xFF6750A4), accentInk = Color(0xFF4F378B), onAccent = Color.White,
    selection = Color(0xFFE8DEF8), outgoing = Color(0xFFEADDFF), rail = Color(0xFFECE7F5),
    panel = Color(0xFFFFFFFF), feed = Color(0xFFF5F2FA), hover = Color(0xFFE9E2F4),
    activeRow = Color(0xFFE8DEF8), searchField = Color(0xFFEEE9F7), card = Color(0xFFECE7F5),
    incomingBubble = Color.White, outgoingBubble = Color(0xFFEADDFF), playerBar = Color(0xFFF0EBF8),
    focus = Color(0xFF6750A4), disabled = Color(0xFFB7B1C2), online = Color(0xFF1B7A5D),
    rim = Color(0xFFC9C2D6), switchTrack = Color(0xFF6F6980), outgoingMuted = Color(0xFF4A4560),
    favorite = Color(0xFFC2185B),
)

// Liquid Glass: translucent surfaces over the blurred ambient backdrop.
internal val glassDark = warmDark.copy(
    background = Color(0xFF090B12), feed = Color(0xFF090B12), rail = Color(0x8011131A),
    panel = Color(0xA6171920), surface = Color(0xA6171920), soft = Color(0x66222530),
    card = Color(0x80222530), searchField = Color(0x73222530), hover = Color(0x33FFFFFF),
    activeRow = Color(0x70302A55), selection = Color(0x70403888), line = Color(0x26FFFFFF),
    incomingBubble = Color(0x8C1C202B), outgoingBubble = Color(0x993B3166),
    playerBar = Color(0x991D202A), text = Color(0xFFF2F4FA), muted = Color(0xFFC3C8D8),
    accent = Color(0xFFA493FF), accentInk = Color(0xFFE0DAFF), onAccent = Color(0xFF111318),
    focus = Color(0xFFA493FF), disabled = Color(0xFF727789), online = Color(0xFF62D6B0),
    rim = Color(0x80FFFFFF), switchTrack = Color(0xFF8D93A8), outgoingMuted = Color(0xFFD6CEF2),
    favorite = Color(0xFFFF8FB3),
)
internal val glassLight = WorkspacePalette(
    background = Color(0xFFE7EDF8), surface = Color(0xB8FFFFFF), soft = Color(0x99E9EEF7),
    line = Color(0x66FFFFFF), text = Color(0xFF151824), muted = Color(0xFF56617A),
    accent = Color(0xFF5B4CCF), accentInk = Color(0xFF4333B5), onAccent = Color.White,
    selection = Color(0x99DED6FF), outgoing = Color(0xB3E7DFFF), rail = Color(0xB3F6F7FB),
    panel = Color(0xB8FFFFFF), feed = Color(0xFFE7EDF8), hover = Color(0x99FFFFFF),
    activeRow = Color(0x99DED6FF), searchField = Color(0x99EEF2FA), card = Color(0x99FFFFFF),
    incomingBubble = Color(0xB8FFFFFF), outgoingBubble = Color(0xB3E7DFFF), playerBar = Color(0x99F4F6FC),
    focus = Color(0xFF5B4CCF), disabled = Color(0xFFA8B0C2), online = Color(0xFF167354),
    // Liquid Glass Light sits on a very bright backdrop: white specular rims and tracks vanish,
    // so use visible slate tokens (>= 3:1 against the translucent white panel).
    rim = Color(0xFF606B82), switchTrack = Color(0xFF5D6780), outgoingMuted = Color(0xFF3F4660),
    favorite = Color(0xFFC2185B),
)

// AMOLED: true black feed and wallpaper with near-black rail/panels, consistent across styles.
internal val amoledDark = warmDark.copy(
    background = Color.Black, feed = Color.Black, rail = Color(0xFF050507),
    panel = Color(0xFF0A0A0D), surface = Color(0xFF0A0A0D), soft = Color(0xFF14161C),
    card = Color(0xFF111318), searchField = Color(0xFF14161C), hover = Color(0xFF181B22),
    incomingBubble = Color(0xFF111318), outgoingBubble = Color(0xFF2A2450), playerBar = Color(0xFF0D0F14),
    selection = Color(0xFF221F36), activeRow = Color(0xFF221F36), line = Color(0xFF1F222B),
    text = Color(0xFFF1F3F8), muted = Color(0xFF9AA1B4), outgoingMuted = Color(0xFFD9D3F2),
    rim = Color(0x66FFFFFF), switchTrack = Color(0xFF7E8599),
)
internal val amoledM3Dark = m3Dark.copy(
    background = Color.Black, feed = Color.Black, rail = Color(0xFF050507),
    panel = Color(0xFF0A0A0D), surface = Color(0xFF0A0A0D), soft = Color(0xFF14161C),
    card = Color(0xFF111318), searchField = Color(0xFF14161C), hover = Color(0xFF181B22),
    incomingBubble = Color(0xFF111318), outgoingBubble = Color(0xFF2A2450), playerBar = Color(0xFF0D0F14),
    selection = Color(0xFF221F36), activeRow = Color(0xFF221F36), line = Color(0xFF1F222B),
    text = Color(0xFFF1F3F8), muted = Color(0xFF9AA1B4), outgoingMuted = Color(0xFFD9D3F2),
    accent = Color(0xFFA894FF), accentInk = Color(0xFFD8D0FF), onAccent = Color(0xFF17131F),
    disabled = Color(0xFF656A78), online = Color(0xFF5BD3AB),
    rim = Color(0x66FFFFFF), switchTrack = Color(0xFF7E8599),
)
internal val amoledGlassDark = glassDark.copy(
    background = Color.Black, feed = Color.Black, rail = Color(0xCC050507),
    panel = Color(0xE60A0A0D), surface = Color(0xE60A0A0D), soft = Color(0x6614161C),
    card = Color(0x99111318), searchField = Color(0x8014161C), hover = Color(0x26FFFFFF),
    incomingBubble = Color(0xCC111318), outgoingBubble = Color(0xCC2A2450), playerBar = Color(0xCC0D0F14),
    activeRow = Color(0x80221F36), selection = Color(0x80221F36), line = Color(0x26FFFFFF),
    text = Color(0xFFF2F4FA), muted = Color(0xFFB3B9CC), outgoingMuted = Color(0xFFD9D3F2),
    rim = Color(0x80FFFFFF), switchTrack = Color(0xFF8D93A8),
)

internal val workspacePalette = staticCompositionLocalOf { warmDark }
internal val workspaceStyle = staticCompositionLocalOf { BeyGramStyle.Material }

@Composable
fun BeyGramTheme(
    mode: BeyGramThemeMode = BeyGramThemeMode.Dark,
    style: BeyGramStyle = BeyGramStyle.Material,
    content: @Composable () -> Unit,
) {
    val amoled = mode == BeyGramThemeMode.Amoled
    val dark = when (mode) {
        BeyGramThemeMode.System -> isSystemInDarkTheme()
        BeyGramThemeMode.Light -> false
        BeyGramThemeMode.Dark, BeyGramThemeMode.Amoled -> true
    }
    val p = when (style) {
        BeyGramStyle.MaterialClassic -> if (amoled) amoledDark else if (dark) warmDark else warmLight
        BeyGramStyle.Material -> if (amoled) amoledM3Dark else if (dark) m3Dark else m3Light
        BeyGramStyle.LiquidGlass -> if (amoled) amoledGlassDark else if (dark) glassDark else glassLight
    }
    val geometry = when (style) {
        BeyGramStyle.MaterialClassic -> classicGeometry
        BeyGramStyle.Material -> material3Geometry
        BeyGramStyle.LiquidGlass -> glassGeometry
    }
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
        surfaceContainerLowest = if (style == BeyGramStyle.MaterialClassic) p.panel else p.rail,
        surfaceContainerLow = if (style == BeyGramStyle.MaterialClassic) p.panel else p.soft,
        surfaceContainer = p.panel,
        surfaceContainerHigh = p.card,
        surfaceContainerHighest = if (style == BeyGramStyle.MaterialClassic) p.card else p.hover,
        outline = p.line,
        outlineVariant = p.line,
        error = if (dark) Color(0xFFF97066) else Color(0xFFB42318),
        onError = if (dark) Color(0xFF2A0A08) else Color.White,
    )
    val shapes = when (style) {
        BeyGramStyle.MaterialClassic -> Shapes(
            RoundedCornerShape(4.dp), RoundedCornerShape(4.dp), RoundedCornerShape(6.dp),
            RoundedCornerShape(8.dp), RoundedCornerShape(10.dp),
        )
        BeyGramStyle.Material -> Shapes(
            RoundedCornerShape(8.dp), RoundedCornerShape(12.dp), RoundedCornerShape(16.dp),
            RoundedCornerShape(22.dp), RoundedCornerShape(28.dp),
        )
        BeyGramStyle.LiquidGlass -> Shapes(
            RoundedCornerShape(12.dp), RoundedCornerShape(16.dp), RoundedCornerShape(20.dp),
            RoundedCornerShape(24.dp), RoundedCornerShape(30.dp),
        )
    }
    CompositionLocalProvider(
        workspacePalette provides p,
        workspaceStyle provides style,
        LocalWorkspaceGeometry provides geometry,
    ) {
        MaterialTheme(colorScheme = scheme, shapes = shapes, content = content)
    }
}
