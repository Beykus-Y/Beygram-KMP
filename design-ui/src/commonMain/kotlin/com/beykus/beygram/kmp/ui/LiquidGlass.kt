package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.clip
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.lerp

/** Optional host override; null or a null result makes this chrome use its platform renderer. */
val LocalGlassBrush = staticCompositionLocalOf<((WorkspacePalette) -> Brush?)?> { null }

/**
 * Refraction of the workspace's own procedural tint field, not a captured framebuffer.
 * This shader is static: the surface pays no per-frame sampling or timer cost while idle.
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

@Composable
fun Modifier.workspaceChrome(role: WorkspaceChrome): Modifier {
    val p = workspacePalette.current
    val style = workspaceStyle.current
    if (style != BeyGramStyle.LiquidGlass) {
        if (style == BeyGramStyle.MaterialClassic && role != WorkspaceChrome.Header) {
            val shape = MaterialTheme.shapes.medium
            return shadow(2.dp, shape, clip = false).background(p.surface, shape)
        }
        return if (role == WorkspaceChrome.Header) background(p.surface) else background(p.soft, MaterialTheme.shapes.large)
    }
    val treatment = when (role) {
        WorkspaceChrome.Header -> 0f
        WorkspaceChrome.Panel -> 1f
        WorkspaceChrome.Player -> 0.55f
    }
    val custom = LocalGlassBrush.current
    val portable = PreferPortableGlass.current
    val clipped = if (role == WorkspaceChrome.Header) this else clip(MaterialTheme.shapes.large)
    return clipped.drawWithCache {
        if (size.width <= 0f || size.height <= 0f) return@drawWithCache onDrawBehind {}
        val tint = p.accent
        val surface = p.surface
        val override = custom?.invoke(p)
        val shader = if (!portable && override == null) renderGlassShader(size, density, tint, surface, treatment) else null
        val native = shader?.let { ShaderBrush(it) }
        val base = Brush.verticalGradient(
            0f to lerp(surface, tint, 0.21f - 0.05f * treatment),
            0.22f to lerp(surface, tint, 0.14f - 0.04f * treatment),
            1f to lerp(surface, tint, 0.06f - 0.02f * treatment),
        )
        val ambient = Brush.radialGradient(
            colors = listOf(tint.copy(alpha = 0.14f), Color.Transparent),
            center = Offset(size.width * 0.18f, 0f),
            radius = size.width * 0.6f,
        )
        onDrawBehind {
            when {
                override != null -> drawRect(override)
                native != null -> drawRect(native)
                else -> {
                    drawRect(base)
                    drawRect(ambient)
                }
            }
            drawLine(Color.White.copy(alpha = 0.18f), Offset(0f, 0.5f), Offset(size.width, 0.5f))
            drawLine(p.line.copy(alpha = 0.85f),
                Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f))
        }
    }
}

@Composable
internal fun Modifier.workspaceBar(): Modifier = workspaceChrome(WorkspaceChrome.Header)

/** Accessible ink paired with the currently active BeyGram surface tokens. */
@Composable
fun workspaceColors(): WorkspacePalette = workspacePalette.current
