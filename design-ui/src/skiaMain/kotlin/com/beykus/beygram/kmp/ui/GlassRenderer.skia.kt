package com.beykus.beygram.kmp.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.asComposeShader
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder

private val workspaceEffect by lazy {
    try {
        RuntimeEffect.makeForShader(GlassSkSL)
    } catch (_: Exception) {
        null
    }
}

internal actual fun renderGlassShader(size: Size, scale: Float, tint: Color, surface: Color, treatment: Float): Shader? {
    val program = workspaceEffect ?: return null
    return try {
        val builder = RuntimeShaderBuilder(program)
        try {
            builder.uniform("extent", size.width, size.height)
            builder.uniform("density", scale)
            builder.uniform("treatment", treatment)
            builder.uniform("tint", tint.red, tint.green, tint.blue, tint.alpha)
            builder.uniform("backdrop", surface.red, surface.green, surface.blue, surface.alpha)
            builder.makeShader().asComposeShader()
        } finally {
            builder.close()
        }
    } catch (_: Exception) {
        null
    }
}
