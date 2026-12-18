package com.beykus.beygram.kmp.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shader

// Android always draws the same deterministic layered gradient, including before API 33.
// The workspace does not require AGSL or perform a framebuffer readback.
internal actual fun renderGlassShader(size: Size, scale: Float, tint: Color, surface: Color, treatment: Float): Shader? = null
