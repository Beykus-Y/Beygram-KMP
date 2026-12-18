package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader

/** Optional host override retained for native glass shader tests; desktop chrome itself stays flat. */
val LocalGlassBrush = staticCompositionLocalOf<((WorkspacePalette) -> androidx.compose.ui.graphics.Brush?)?> { null }

/**
 * Refraction shader kept for the platform capability tests. Production desktop chrome no longer
 * paints this shader: every toolbar, panel, header and composer uses a flat semantic token.
 */
const val GlassSkSL = """
uniform float2 extent;
uniform float4 tint;
uniform float4 backdrop;
uniform float density;
uniform float treatment;

float field(float2 p) {
    float2 a = (p - float2(0.16, 0.32)) * float2(1.5, 0.7);
    float2 b = (p - float2(0.89, -0.05)) * float2(2.1, 1.1);
    return 0.27 * exp(-3.1 * dot(a, a)) + 0.14 * exp(-3.0 * dot(b,b));
}
half4 main(float2 xy) {
    float2 p = clamp(xy / max(float2(1.0), extent), 0.0, 1.0);
    float bevel = exp(-xy.y / max(1.0, 8.0*density));
    float bottom = exp(-(extent.y - xy.y) / max(1.0, 3.0*density));
    float2 ray = p + float2(0.035 * bevel * sin(p.x * 9.0), 0.16 * bevel);
    float glass = (0.11 * (1.0 - p.y) + field(ray)) * mix(1.0, 0.68, treatment);
    half3 base = mix(half3(backdrop.rgb), half3(tint.rgb), half(glass));
    return half4(mix(base, half3(1.0), half(0.11 * bevel + 0.025 * bottom)), 1.0);
}
"""

internal val PreferPortableGlass = staticCompositionLocalOf { false }

internal expect fun renderGlassShader(size: Size, scale: Float, tint: Color, surface: Color, treatment: Float = 0f): Shader?

enum class WorkspaceChrome { Header, Panel, Player }

/** Flat chrome surface: no shader, no gradient, no translucent gradient stack. */
@Composable
fun Modifier.workspaceChrome(role: WorkspaceChrome): Modifier {
    val p = workspacePalette.current
    val fill = when (role) {
        WorkspaceChrome.Header -> p.panel
        WorkspaceChrome.Panel -> p.panel
        WorkspaceChrome.Player -> p.playerBar
    }
    return background(fill)
}

@Composable
internal fun Modifier.workspaceBar(): Modifier = workspaceChrome(WorkspaceChrome.Header)

/** Accessible ink paired with the currently active BeyGram surface tokens. */
@Composable
fun workspaceColors(): WorkspacePalette = workspacePalette.current
