package com.beykus.beygram.kmp.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Original Android 0.0.9.0 Warm semantic colors, scoped to compact workspaces.
 * The selected style's geometry remains untouched, and explicit AMOLED is never lifted.
 */
internal fun compactWarmPalette(base: WorkspacePalette): WorkspacePalette {
    if (base.feed == Color.Black) return base
    val dark = base.feed.luminance() < 0.5f
    val canvas = if (dark) Color(0xFF161417) else Color(0xFFFAF8F5)
    val panel = if (dark) Color(0xFF1F1C21) else Color.White
    val raised = if (dark) Color(0xFF2A262C) else Color(0xFFF3EFEA)
    val line = if (dark) Color(0xFF2E2A30) else Color(0xFFECE7E0)
    val text = if (dark) Color(0xFFF3EFEA) else Color(0xFF1E1B18)
    val muted = if (dark) Color(0xFFA39C95) else Color(0xFF67625B)
    val accent = if (dark) Color(0xFFA894FF) else Color(0xFF6A4FDC)
    val selection = if (dark) Color(0xFF2D2750) else Color(0xFFEEE9FE)
    val outgoing = if (dark) Color(0xFF2E2952) else Color(0xFFE6DEFD)
    return base.copy(
        background = canvas, feed = canvas, rail = canvas,
        panel = panel, surface = panel, soft = raised, card = raised, line = line,
        text = text, muted = muted, accent = accent, focus = accent,
        accentInk = if (dark) Color(0xFFCFC4FF) else Color(0xFF4B33B5),
        onAccent = if (dark) Color(0xFF16131F) else Color.White,
        selection = selection, activeRow = selection, outgoing = outgoing,
        incomingBubble = panel, outgoingBubble = outgoing, outgoingMuted = muted,
        hover = raised, searchField = raised, playerBar = panel,
    )
}

/** A presentation-local palette, not a persisted/global theme change. */
@Composable
fun WithCompactWarmWorkspace(enabled: Boolean, content: @Composable () -> Unit) {
    val base = workspacePalette.current
    CompositionLocalProvider(
        workspacePalette provides if (enabled) compactWarmPalette(base) else base,
        content = content,
    )
}
