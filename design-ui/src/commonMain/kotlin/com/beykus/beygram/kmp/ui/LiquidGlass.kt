package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush

/** Optional platform-backed shader brush. Returning null requests the stable low-power path. */
val LocalGlassBrush = staticCompositionLocalOf<((WorkspacePalette) -> Brush?)?> { null }

/** Skia RuntimeEffect source for a bounded edge highlight, not a background blur.
 * Host binds extent in physical pixels and tint/backdrop as premultiplied RGBA.
 * No time uniform: an idle chat never needs a frame clock for its surfaces.
 */
const val GlassSkSL = """
uniform float2 extent;
uniform half4 tint;
uniform half4 backdrop;
half4 main(float2 xy) {
    float y = clamp(xy.y / max(1.0, extent.y), 0.0, 1.0);
    float edge = (1.0 - smoothstep(0.0, 2.0, xy.y));
    return mix(backdrop, tint, half(0.025 + 0.065 * (1.0 - y) + 0.08 * edge));
}
"""

@Composable
internal fun Modifier.workspaceBar():Modifier {
    val p=workspacePalette.current
    if(workspaceStyle.current!=BeyGramStyle.LiquidGlass) return background(p.surface)
    val brush = LocalGlassBrush.current?.invoke(p) ?: Brush.verticalGradient(
        listOf(androidx.compose.ui.graphics.lerp(p.surface,p.accent,0.12f),p.surface))
    return background(brush)
}
