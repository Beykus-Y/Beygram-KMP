package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

/** Strict flat desktop metrics. */
object DesktopMetrics {
    val railWidth = 68.dp
    val railItemHeight = 56.dp
    val chatListMinWidth = 300.dp
    val chatListMaxWidth = 340.dp
    val chatListWidth = 316.dp
    val listHeaderHeight = 52.dp
    val searchHeight = 34.dp
    val chatRowHeight = 62.dp
    val chatHeaderHeight = 52.dp
    val playerHeight = 36.dp
    val composerMinHeight = 48.dp
    val inspectorWidth = 340.dp
}

enum class DesktopGlyph {
    Back, Menu, Settings, Music, Appearance, Search, Phone, Info, Paperclip, Mic, Send,
    Play, Pause, Previous, Next, Close, Expand, Copy, Check, CheckDouble, Pin,
    Image, File, Link, Users, Chat, Channel, Saved, Folder, Archive, Bell, BellOff,
    Shuffle, Repeat, RepeatOne, Heart, Volume, VolumeOff, Code,
}

@Composable
fun DesktopGlyphIcon(
    glyph: DesktopGlyph,
    tint: Color,
    modifier: Modifier = Modifier,
    strokeScale: Float = 1f,
) {
    Canvas(modifier) {
        val unit = minOf(size.width, size.height) / 24f
        val stroke = (1.9f * unit * strokeScale).coerceAtLeast(1f)
        fun o(x: Float, y: Float) = Offset(x * unit, y * unit)
        fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float = stroke) =
            drawLine(tint, o(x1, y1), o(x2, y2), strokeWidth = width, cap = StrokeCap.Round)
        fun circle(cx: Float, cy: Float, r: Float, fill: Boolean = false, width: Float = stroke) {
            drawCircle(tint, r * unit, o(cx, cy), style = if (fill) androidx.compose.ui.graphics.drawscope.Fill else Stroke(width))
        }
        fun path(fill: Boolean = false, width: Float = stroke, block: Path.() -> Unit) {
            drawPath(
                Path().apply(block), tint,
                style = if (fill) androidx.compose.ui.graphics.drawscope.Fill
                else Stroke(width, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
        when (glyph) {
            DesktopGlyph.Back -> {
                line(14.5f, 5f, 7.5f, 12f); line(7.5f, 12f, 14.5f, 19f); line(8f, 12f, 20.5f, 12f)
            }
            DesktopGlyph.Menu -> {
                line(4f, 6.5f, 20f, 6.5f); line(4f, 12f, 20f, 12f); line(4f, 17.5f, 20f, 17.5f)
            }
            DesktopGlyph.Settings -> {
                line(4f, 6f, 20f, 6f); line(4f, 12f, 20f, 12f); line(4f, 18f, 20f, 18f)
                circle(9f, 6f, 2f, fill = true); circle(15.5f, 12f, 2f, fill = true); circle(8f, 18f, 2f, fill = true)
            }
            DesktopGlyph.Music -> {
                path {
                    moveTo(9f * unit, 18f * unit); lineTo(9f * unit, 5.5f * unit)
                    lineTo(19.5f * unit, 3.5f * unit); lineTo(19.5f * unit, 15.5f * unit)
                }
                circle(6.8f, 18f, 2.4f, fill = true); circle(17.2f, 15.8f, 2.4f, fill = true)
            }
            DesktopGlyph.Appearance -> {
                circle(12f, 12f, 4.1f)
                line(12f, 2.6f, 12f, 4.7f); line(12f, 19.3f, 12f, 21.4f)
                line(2.6f, 12f, 4.7f, 12f); line(19.3f, 12f, 21.4f, 12f)
                line(5.35f, 5.35f, 6.85f, 6.85f); line(17.15f, 17.15f, 18.65f, 18.65f)
                line(5.35f, 18.65f, 6.85f, 17.15f); line(17.15f, 6.85f, 18.65f, 5.35f)
            }
            DesktopGlyph.Search -> { circle(10.5f, 10.5f, 6.2f); line(15.2f, 15.2f, 20.5f, 20.5f) }
            DesktopGlyph.Code -> {
                line(8f, 6f, 2.5f, 12f); line(2.5f, 12f, 8f, 18f)
                line(16f, 6f, 21.5f, 12f); line(21.5f, 12f, 16f, 18f)
            }
            DesktopGlyph.Phone -> path {
                moveTo(7.3f * unit, 4.2f * unit); lineTo(10f * unit, 8.4f * unit); lineTo(8.3f * unit, 10.4f * unit)
                quadraticBezierTo(10.2f * unit, 13.8f * unit, 13.6f * unit, 15.7f * unit)
                lineTo(15.6f * unit, 14f * unit); lineTo(19.8f * unit, 16.7f * unit); lineTo(19.1f * unit, 19.2f * unit)
                quadraticBezierTo(18.6f * unit, 20.5f * unit, 17f * unit, 20.3f * unit)
                quadraticBezierTo(8.6f * unit, 19.1f * unit, 4.7f * unit, 10.9f * unit)
                quadraticBezierTo(3.6f * unit, 8.6f * unit, 4.7f * unit, 5.2f * unit)
                close()
            }
            DesktopGlyph.Info -> {
                circle(12f, 12f, 8.5f); line(12f, 10.6f, 12f, 16.2f); circle(12f, 7.6f, 1.05f, fill = true)
            }
            DesktopGlyph.Paperclip -> path {
                moveTo(19.8f * unit, 11.2f * unit); lineTo(11.8f * unit, 19.2f * unit)
                quadraticBezierTo(8.4f * unit, 22.1f * unit, 5.7f * unit, 18.7f * unit)
                quadraticBezierTo(3.3f * unit, 15.7f * unit, 6.2f * unit, 12.8f * unit)
                lineTo(14.4f * unit, 4.6f * unit)
                quadraticBezierTo(16.7f * unit, 2.4f * unit, 18.9f * unit, 4.6f * unit)
                quadraticBezierTo(21f * unit, 6.8f * unit, 18.9f * unit, 9.1f * unit)
                lineTo(10.8f * unit, 17.2f * unit)
                quadraticBezierTo(9.5f * unit, 18.4f * unit, 8.4f * unit, 17.2f * unit)
                quadraticBezierTo(7.3f * unit, 16f * unit, 8.5f * unit, 14.8f * unit)
                lineTo(15.8f * unit, 7.6f * unit)
            }
            DesktopGlyph.Mic -> {
                drawRoundRect(
                    tint, o(9f, 3f), Size(6f * unit, 10.5f * unit), CornerRadius(3f * unit, 3f * unit), style = Stroke(stroke),
                )
                path {
                    moveTo(5.8f * unit, 11.2f * unit)
                    quadraticBezierTo(5.8f * unit, 16.2f * unit, 12f * unit, 16.2f * unit)
                    quadraticBezierTo(18.2f * unit, 16.2f * unit, 18.2f * unit, 11.2f * unit)
                }
                line(12f, 16.2f, 12f, 20.4f); line(8.6f, 20.4f, 15.4f, 20.4f)
            }
            DesktopGlyph.Send -> {
                path(fill = true) {
                    moveTo(3.4f * unit, 11f * unit); lineTo(20f * unit, 4f * unit); lineTo(14.2f * unit, 20f * unit)
                    lineTo(11.1f * unit, 13.3f * unit); close()
                }
                line(11.2f, 13.2f, 19.4f, 4.6f, width = stroke * 0.8f)
            }
            DesktopGlyph.Play -> path(fill = true) {
                moveTo(8.3f * unit, 5.2f * unit); lineTo(19f * unit, 12f * unit); lineTo(8.3f * unit, 18.8f * unit); close()
            }
            DesktopGlyph.Pause -> {
                line(9f, 5.8f, 9f, 18.2f, width = stroke * 1.75f); line(15f, 5.8f, 15f, 18.2f, width = stroke * 1.75f)
            }
            DesktopGlyph.Previous -> {
                path(fill = true) {
                    moveTo(18f * unit, 5.5f * unit); lineTo(9.5f * unit, 12f * unit); lineTo(18f * unit, 18.5f * unit); close()
                }
                line(5.8f, 5.5f, 5.8f, 18.5f, width = stroke * 1.45f)
            }
            DesktopGlyph.Next -> {
                path(fill = true) {
                    moveTo(6f * unit, 5.5f * unit); lineTo(14.5f * unit, 12f * unit); lineTo(6f * unit, 18.5f * unit); close()
                }
                line(18.2f, 5.5f, 18.2f, 18.5f, width = stroke * 1.45f)
            }
            DesktopGlyph.Close -> { line(6.2f, 6.2f, 17.8f, 17.8f); line(17.8f, 6.2f, 6.2f, 17.8f) }
            DesktopGlyph.Expand -> {
                path { moveTo(5.5f * unit, 14.5f * unit); lineTo(12f * unit, 8f * unit); lineTo(18.5f * unit, 14.5f * unit) }
            }
            DesktopGlyph.Copy -> {
                path {
                    moveTo(9f * unit, 9f * unit); lineTo(19f * unit, 9f * unit)
                    quadraticBezierTo(20f * unit, 9f * unit, 20f * unit, 10f * unit)
                    lineTo(20f * unit, 20f * unit)
                    quadraticBezierTo(20f * unit, 21f * unit, 19f * unit, 21f * unit)
                    lineTo(9f * unit, 21f * unit)
                    quadraticBezierTo(8f * unit, 21f * unit, 8f * unit, 20f * unit)
                    lineTo(8f * unit, 10f * unit)
                    quadraticBezierTo(8f * unit, 9f * unit, 9f * unit, 9f * unit); close()
                }
                path {
                    moveTo(16f * unit, 9f * unit); lineTo(16f * unit, 4f * unit)
                    quadraticBezierTo(16f * unit, 3f * unit, 15f * unit, 3f * unit)
                    lineTo(5f * unit, 3f * unit)
                    quadraticBezierTo(4f * unit, 3f * unit, 4f * unit, 4f * unit)
                    lineTo(4f * unit, 14f * unit)
                    quadraticBezierTo(4f * unit, 15f * unit, 5f * unit, 15f * unit)
                    lineTo(8f * unit, 15f * unit)
                }
            }
            DesktopGlyph.Check -> path {
                moveTo(6f * unit, 12.4f * unit); lineTo(10.2f * unit, 16.4f * unit); lineTo(18f * unit, 7.8f * unit)
            }
            DesktopGlyph.CheckDouble -> {
                path {
                    moveTo(4.4f * unit, 12.2f * unit); lineTo(8.1f * unit, 15.8f * unit); lineTo(15f * unit, 8f * unit)
                }
                path {
                    moveTo(10.7f * unit, 15.2f * unit); lineTo(12.4f * unit, 16.8f * unit); lineTo(19.6f * unit, 8.4f * unit)
                }
            }
            DesktopGlyph.Pin -> {
                path(fill = true) {
                    moveTo(9f * unit, 4f * unit); lineTo(15f * unit, 4f * unit); lineTo(15f * unit, 5.2f * unit)
                    lineTo(14f * unit, 9.5f * unit); lineTo(17.2f * unit, 12.5f * unit); lineTo(17.2f * unit, 14f * unit)
                    lineTo(6.8f * unit, 14f * unit); lineTo(6.8f * unit, 12.5f * unit); lineTo(10f * unit, 9.5f * unit)
                    lineTo(9f * unit, 5.2f * unit); close()
                }
                line(12f, 14f, 12f, 21f, width = stroke * 1.35f)
            }
            DesktopGlyph.Image -> {
                drawRoundRect(
                    tint, o(3.5f, 4.5f), Size(17f * unit, 15f * unit), CornerRadius(2.2f * unit, 2.2f * unit), style = Stroke(stroke),
                )
                circle(8.5f, 9.5f, 1.6f, fill = true)
                path {
                    moveTo(4.5f * unit, 17.5f * unit); lineTo(9.5f * unit, 12.5f * unit)
                    lineTo(13f * unit, 16f * unit); lineTo(15.5f * unit, 13.5f * unit); lineTo(20f * unit, 18f * unit)
                }
            }
            DesktopGlyph.File -> {
                path {
                    moveTo(6f * unit, 3.5f * unit); lineTo(14f * unit, 3.5f * unit)
                    lineTo(19f * unit, 8.5f * unit); lineTo(19f * unit, 20.5f * unit)
                    lineTo(6f * unit, 20.5f * unit); close()
                }
                line(14f, 3.5f, 14f, 8.5f); line(14f, 8.5f, 19f, 8.5f)
                line(9f, 13f, 16f, 13f); line(9f, 16.5f, 16f, 16.5f)
            }
            DesktopGlyph.Link -> {
                line(10f, 14f, 14f, 10f)
                path {
                    moveTo(8.5f * unit, 11.5f * unit); lineTo(6.5f * unit, 13.5f * unit)
                    quadraticBezierTo(3.8f * unit, 16.2f * unit, 6.5f * unit, 18.9f * unit)
                    quadraticBezierTo(9.2f * unit, 21.6f * unit, 11.9f * unit, 18.9f * unit)
                    lineTo(13.9f * unit, 16.9f * unit)
                }
                path {
                    moveTo(15.5f * unit, 12.5f * unit); lineTo(17.5f * unit, 10.5f * unit)
                    quadraticBezierTo(20.2f * unit, 7.8f * unit, 17.5f * unit, 5.1f * unit)
                    quadraticBezierTo(14.8f * unit, 2.4f * unit, 12.1f * unit, 5.1f * unit)
                    lineTo(10.1f * unit, 7.1f * unit)
                }
            }
            DesktopGlyph.Users -> {
                circle(9f, 8f, 3f)
                path {
                    moveTo(3.5f * unit, 19.5f * unit)
                    quadraticBezierTo(3.5f * unit, 13.8f * unit, 9f * unit, 13.8f * unit)
                    quadraticBezierTo(14.5f * unit, 13.8f * unit, 14.5f * unit, 19.5f * unit)
                }
                circle(17f, 7f, 2.2f)
                path { moveTo(16.5f * unit, 13.5f * unit); quadraticBezierTo(20.5f * unit, 14f * unit, 20.5f * unit, 18f * unit) }
            }
            DesktopGlyph.Chat -> path {
                moveTo(5f * unit, 5f * unit); lineTo(19f * unit, 5f * unit)
                quadraticBezierTo(21f * unit, 5f * unit, 21f * unit, 7f * unit)
                lineTo(21f * unit, 14f * unit)
                quadraticBezierTo(21f * unit, 16f * unit, 19f * unit, 16f * unit)
                lineTo(10f * unit, 16f * unit); lineTo(5f * unit, 20f * unit); lineTo(5f * unit, 16f * unit)
                quadraticBezierTo(3f * unit, 16f * unit, 3f * unit, 14f * unit)
                lineTo(3f * unit, 7f * unit)
                quadraticBezierTo(3f * unit, 5f * unit, 5f * unit, 5f * unit); close()
            }
            DesktopGlyph.Channel -> path {
                moveTo(4f * unit, 10f * unit); lineTo(4f * unit, 14f * unit); lineTo(7f * unit, 14.5f * unit)
                lineTo(9f * unit, 19f * unit); lineTo(11f * unit, 18.2f * unit); lineTo(9.2f * unit, 14.8f * unit)
                lineTo(19.5f * unit, 19f * unit); lineTo(19.5f * unit, 5f * unit); lineTo(7f * unit, 9.5f * unit)
                lineTo(4f * unit, 10f * unit)
            }
            DesktopGlyph.Saved -> path {
                moveTo(7f * unit, 4f * unit); lineTo(17f * unit, 4f * unit)
                quadraticBezierTo(18f * unit, 4f * unit, 18f * unit, 5f * unit)
                lineTo(18f * unit, 20f * unit); lineTo(12f * unit, 16f * unit); lineTo(6f * unit, 20f * unit)
                lineTo(6f * unit, 5f * unit); quadraticBezierTo(6f * unit, 4f * unit, 7f * unit, 4f * unit); close()
            }
            DesktopGlyph.Folder -> path {
                moveTo(3.5f * unit, 7f * unit); quadraticBezierTo(3.5f * unit, 5f * unit, 5.5f * unit, 5f * unit)
                lineTo(10f * unit, 5f * unit); lineTo(12f * unit, 7.2f * unit); lineTo(18.5f * unit, 7.2f * unit)
                quadraticBezierTo(20.5f * unit, 7.2f * unit, 20.5f * unit, 9.2f * unit)
                lineTo(20.5f * unit, 17.5f * unit)
                quadraticBezierTo(20.5f * unit, 19.5f * unit, 18.5f * unit, 19.5f * unit)
                lineTo(5.5f * unit, 19.5f * unit)
                quadraticBezierTo(3.5f * unit, 19.5f * unit, 3.5f * unit, 17.5f * unit); close()
            }
            DesktopGlyph.Archive -> {
                path {
                    moveTo(4f * unit, 5f * unit); lineTo(20f * unit, 5f * unit); lineTo(20f * unit, 8.5f * unit)
                    lineTo(4f * unit, 8.5f * unit); close()
                }
                path {
                    moveTo(5.5f * unit, 8.5f * unit); lineTo(5.5f * unit, 18.5f * unit)
                    lineTo(18.5f * unit, 18.5f * unit); lineTo(18.5f * unit, 8.5f * unit)
                }
                line(9.5f, 12.5f, 14.5f, 12.5f)
            }
            DesktopGlyph.Bell -> {
                path {
                    moveTo(6f * unit, 16.5f * unit); lineTo(6f * unit, 10.5f * unit)
                    quadraticBezierTo(6f * unit, 5f * unit, 12f * unit, 5f * unit)
                    quadraticBezierTo(18f * unit, 5f * unit, 18f * unit, 10.5f * unit)
                    lineTo(18f * unit, 16.5f * unit); lineTo(20f * unit, 18.5f * unit); lineTo(4f * unit, 18.5f * unit); close()
                }
                line(12f, 3.2f, 12f, 5f)
                path { moveTo(10f * unit, 21f * unit); quadraticBezierTo(12f * unit, 22.2f * unit, 14f * unit, 21f * unit) }
            }
            DesktopGlyph.Shuffle -> {
                path { moveTo(4f * unit, 7f * unit); lineTo(9f * unit, 7f * unit); quadraticBezierTo(11f * unit, 7f * unit, 12.5f * unit, 9f * unit); lineTo(15.5f * unit, 13f * unit); quadraticBezierTo(17f * unit, 15f * unit, 19f * unit, 15f * unit) }
                path { moveTo(4f * unit, 15f * unit); lineTo(9f * unit, 15f * unit); quadraticBezierTo(11f * unit, 15f * unit, 12.5f * unit, 13f * unit); lineTo(15.5f * unit, 9f * unit); quadraticBezierTo(17f * unit, 7f * unit, 19f * unit, 7f * unit) }
                path { moveTo(17f * unit, 4.5f * unit); lineTo(20f * unit, 7f * unit); lineTo(17f * unit, 9.5f * unit) }
                path { moveTo(17f * unit, 12.5f * unit); lineTo(20f * unit, 15f * unit); lineTo(17f * unit, 17.5f * unit) }
            }
            DesktopGlyph.Repeat, DesktopGlyph.RepeatOne -> {
                path {
                    moveTo(5f * unit, 10f * unit); quadraticBezierTo(5f * unit, 6.5f * unit, 8.5f * unit, 6.5f * unit)
                    lineTo(17f * unit, 6.5f * unit); lineTo(17f * unit, 4.5f * unit); lineTo(20f * unit, 7.5f * unit)
                    lineTo(17f * unit, 10.5f * unit); lineTo(17f * unit, 8.5f * unit); lineTo(8.5f * unit, 8.5f * unit)
                    quadraticBezierTo(7f * unit, 8.5f * unit, 7f * unit, 10f * unit); lineTo(7f * unit, 13f * unit)
                    quadraticBezierTo(7f * unit, 14.5f * unit, 8.5f * unit, 14.5f * unit)
                }
                path {
                    moveTo(19f * unit, 14f * unit); quadraticBezierTo(19f * unit, 17.5f * unit, 15.5f * unit, 17.5f * unit)
                    lineTo(7f * unit, 17.5f * unit); lineTo(7f * unit, 19.5f * unit); lineTo(4f * unit, 16.5f * unit)
                    lineTo(7f * unit, 13.5f * unit); lineTo(7f * unit, 15.5f * unit); lineTo(15.5f * unit, 15.5f * unit)
                    quadraticBezierTo(17f * unit, 15.5f * unit, 17f * unit, 14f * unit); lineTo(17f * unit, 11f * unit)
                    quadraticBezierTo(17f * unit, 9.5f * unit, 15.5f * unit, 9.5f * unit)
                }
                if (glyph == DesktopGlyph.RepeatOne) {
                    line(11.2f, 10.5f, 12.5f, 9.3f, width = stroke * 0.9f)
                    line(12.5f, 9.3f, 12.5f, 14.5f, width = stroke * 0.9f)
                }
            }
            DesktopGlyph.Heart -> path(fill = true) {
                moveTo(12f * unit, 20.2f * unit)
                quadraticBezierTo(3.2f * unit, 14.6f * unit, 3.2f * unit, 8.8f * unit)
                quadraticBezierTo(3.2f * unit, 5.2f * unit, 6.6f * unit, 4.6f * unit)
                quadraticBezierTo(9.8f * unit, 4f * unit, 12f * unit, 7.2f * unit)
                quadraticBezierTo(14.2f * unit, 4f * unit, 17.4f * unit, 4.6f * unit)
                quadraticBezierTo(20.8f * unit, 5.2f * unit, 20.8f * unit, 8.8f * unit)
                quadraticBezierTo(20.8f * unit, 14.6f * unit, 12f * unit, 20.2f * unit)
                close()
            }
            DesktopGlyph.Volume, DesktopGlyph.VolumeOff -> {
                path(fill = true) {
                    moveTo(4f * unit, 9.2f * unit); lineTo(7.5f * unit, 9.2f * unit)
                    lineTo(12f * unit, 5.2f * unit); lineTo(12f * unit, 18.8f * unit)
                    lineTo(7.5f * unit, 14.8f * unit); lineTo(4f * unit, 14.8f * unit); close()
                }
                if (glyph == DesktopGlyph.Volume) {
                    path { moveTo(15.2f * unit, 9f * unit); quadraticBezierTo(17.5f * unit, 12f * unit, 15.2f * unit, 15f * unit) }
                    path { moveTo(17.6f * unit, 6.8f * unit); quadraticBezierTo(21.8f * unit, 12f * unit, 17.6f * unit, 17.2f * unit) }
                } else {
                    line(15.5f, 9.5f, 20f, 14.5f)
                    line(20f, 9.5f, 15.5f, 14.5f)
                }
            }
            DesktopGlyph.BellOff -> {
                path {
                    moveTo(6f * unit, 16.5f * unit); lineTo(6f * unit, 10.5f * unit)
                    quadraticBezierTo(6f * unit, 7.2f * unit, 8.2f * unit, 5.8f * unit)
                    moveTo(10.2f * unit, 5.2f * unit); quadraticBezierTo(11f * unit, 5f * unit, 12f * unit, 5f * unit)
                    quadraticBezierTo(18f * unit, 5f * unit, 18f * unit, 10.5f * unit)
                    lineTo(18f * unit, 16.5f * unit); lineTo(20f * unit, 18.5f * unit); lineTo(4f * unit, 18.5f * unit)
                }
                line(4f, 4f, 20f, 20f)
                path { moveTo(10f * unit, 21f * unit); quadraticBezierTo(12f * unit, 22.2f * unit, 14f * unit, 21f * unit) }
            }
        }
    }
}

@Composable
fun DesktopTooltip(text: String, modifier: Modifier = Modifier) {
    val p = workspacePalette.current
    Popup(
        popupPositionProvider = remember {
            object : PopupPositionProvider {
                override fun calculatePosition(
                    anchorBounds: IntRect,
                    windowSize: IntSize,
                    layoutDirection: LayoutDirection,
                    popupContentSize: IntSize,
                ): IntOffset {
                    val maxX = (windowSize.width - popupContentSize.width - 8).coerceAtLeast(8)
                    val x = (anchorBounds.left + anchorBounds.width / 2 - popupContentSize.width / 2).coerceIn(8, maxX)
                    val below = anchorBounds.bottom + 6
                    val y = if (below + popupContentSize.height <= windowSize.height - 4) below
                    else (anchorBounds.top - popupContentSize.height - 6).coerceAtLeast(4)
                    return IntOffset(x, y)
                }
            }
        },
        properties = PopupProperties(
            focusable = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            clippingEnabled = false,
        ),
    ) {
        Box(
            modifier
                .widthIn(max = 220.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(p.text)
                .padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                text = text,
                color = p.feed,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Style-aware surface: Classic flat (+optional 1dp outline), M3 tonal, Glass translucent + specular rim + glow. */
@Composable
fun Modifier.workspaceSurface(
    shape: Shape,
    fill: Color,
    outline: Boolean = false,
    elevated: Boolean = true,
): Modifier {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    return when {
        g.glass -> {
            val base = if (elevated) shadow(10.dp, shape, clip = false, ambientColor = p.accent.copy(alpha = 0.42f), spotColor = p.accent.copy(alpha = 0.28f)) else this
            base
                .clip(shape)
                .background(fill, shape)
                .border(
                    1.dp,
                    Brush.linearGradient(
                        listOf(
                            p.rim,
                            p.rim.copy(alpha = 0.35f),
                            p.accent.copy(alpha = 0.45f),
                            p.rim.copy(alpha = 0.65f),
                        ),
                    ),
                    shape,
                )
        }
        g.tonal -> this.clip(shape).background(fill, shape).then(
            if (outline) Modifier.border(1.dp, p.line.copy(alpha = 0.7f), shape) else Modifier,
        )
        else -> this.clip(shape).background(fill, shape).then(
            if (outline) Modifier.border(1.dp, p.line, shape) else Modifier,
        )
    }
}

/** Chat bubbles sit on the feed, not the workspace chrome. Keep a little
 * translucency in Glass but let the fill, not a bright control rim, define each message.
 */
internal fun messageBubbleFill(fill: Color, geometry: WorkspaceGeometry): Color =
    if (geometry.glass) fill.copy(alpha = maxOf(fill.alpha, 0.92f)) else fill

internal fun messageBubbleRim(p: WorkspacePalette): Color =
    p.rim.copy(alpha = if (p.feed.luminance() < 0.5f) 0.16f else 0.20f)

@Composable
fun Modifier.workspaceBubble(shape: Shape, fill: Color): Modifier {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val base = this.clip(shape).background(messageBubbleFill(fill,g), shape)
    return if (g.glass) {
        val rim = messageBubbleRim(p)
        base.border(
            1.dp,
            Brush.linearGradient(
                listOf(rim, rim.copy(alpha = rim.alpha * 0.5f), rim.copy(alpha = rim.alpha * 0.75f)),
            ),
            shape,
        )
    } else base
}

/** Blurred ambient backdrop visible through translucent Liquid Glass panels. Uses real Skiko RenderEffect blur. */
@Composable
fun LiquidGlassBackdrop(modifier: Modifier = Modifier) {
    val p = workspacePalette.current
    val dark = p.feed.luminance() < 0.5f
    // Created once per composition instead of allocating a new Skia BlurEffect on every frame/layer.
    val backdropBlur = remember { BlurEffect(64f, 64f, TileMode.Clamp) }
    Box(modifier.background(p.feed)) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                renderEffect = backdropBlur
            },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(
                    color = Color(0xFF6F55E8).copy(alpha = if (dark) 0.55f else 0.38f),
                    radius = size.minDimension * 0.56f,
                    center = Offset(size.width * 0.16f, size.height * 0.18f),
                )
                drawCircle(
                    color = Color(0xFF2C9ED8).copy(alpha = if (dark) 0.36f else 0.28f),
                    radius = size.minDimension * 0.50f,
                    center = Offset(size.width * 0.86f, size.height * 0.20f),
                )
                drawCircle(
                    color = Color(0xFFC659A8).copy(alpha = if (dark) 0.30f else 0.24f),
                    radius = size.minDimension * 0.46f,
                    center = Offset(size.width * 0.54f, size.height * 0.94f),
                )
                drawCircle(
                    color = Color(0xFF3FBFA1).copy(alpha = if (dark) 0.25f else 0.22f),
                    radius = size.minDimension * 0.40f,
                    center = Offset(size.width * 0.94f, size.height * 0.74f),
                )
            }
        }
    }
}

@Composable
fun WorkspaceSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    if (g.tonal) {
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = modifier,
            colors = SwitchDefaults.colors(
                checkedThumbColor = p.onAccent,
                checkedTrackColor = p.accent,
                checkedBorderColor = p.accent,
                uncheckedThumbColor = p.muted,
                uncheckedTrackColor = p.card,
                uncheckedBorderColor = p.line,
            ),
        )
        return
    }
    if (g.classic) {
        Box(
            modifier
                .width(38.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(if (checked) p.accent else p.line)
                .border(1.dp, if (checked) p.accentInk.copy(alpha = 0.5f) else p.muted.copy(alpha = 0.45f), RoundedCornerShape(3.dp))
                .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(2.dp),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
        ) {
            Box(Modifier.size(14.dp).clip(RoundedCornerShape(2.dp)).background(if (checked) p.onAccent else p.muted))
        }
        return
    }
    Box(
        modifier
            .width(44.dp)
            .height(24.dp)
            .clip(CircleShape)
            .background(if (checked) p.accent else p.switchTrack)
            .border(1.dp, if (checked) p.accent.copy(alpha = 0.85f) else p.rim, CircleShape)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(3.dp),
        contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(Color.White),
        )
    }
}

@Composable
fun DesktopIconButton(
    glyph: DesktopGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
    filled: Boolean = false,
    size: Dp = 36.dp,
    glyphSize: Dp = 18.dp,
    tint: Color? = null,
    tooltip: String? = contentDescription,
    shape: Shape? = null,
) {
    val rowActionContext = LocalChatRowActionContext.current
    if (rowActionContext != null) {
        val p = workspacePalette.current
        // Both actual menu clicks and the accessible direct action pass
        // through the same enabled + scope/lifetime guard. A retained accessibility
        // client callback has no dependence on an already detached click node.
        val dispatch: () -> Boolean = {
            if (!enabled || !rowActionContext.close()) false
            else { onClick(); true }
        }
        DropdownMenuItem(
            text = { Text(contentDescription) },
            leadingIcon = { DesktopGlyphIcon(glyph, if (enabled) tint ?: p.text else p.disabled, Modifier.size(glyphSize)) },
            onClick = { dispatch() },
            enabled = enabled,
            modifier = modifier.heightIn(min = 48.dp).semantics {
                this.contentDescription = contentDescription
                if (enabled && rowActionContext.directAccessibleAction) {
                    customActions = listOf(CustomAccessibilityAction(contentDescription, dispatch))
                }
            },
        )
        return
    }
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val effectiveShape = shape ?: if (g.roundButtons) CircleShape else RoundedCornerShape(g.buttonRadius)
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    var showTip by remember { mutableStateOf(false) }
    var suppressed by remember { mutableStateOf(false) }
    LaunchedEffect(hovered) { if (!hovered) suppressed = false }
    LaunchedEffect(hovered, enabled, tooltip, suppressed) {
        if (hovered && enabled && !suppressed && !tooltip.isNullOrBlank()) {
            delay(360)
            showTip = true
        } else showTip = false
    }
    val container = when {
        !enabled -> Color.Transparent
        filled -> p.accent
        pressed -> p.line
        selected -> p.hover
        hovered -> p.hover
        else -> Color.Transparent
    }
    val foreground = when {
        !enabled -> p.disabled
        tint != null -> tint
        filled -> p.onAccent
        selected -> p.accent
        else -> p.text
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(effectiveShape)
            .background(container, effectiveShape)
            .then(
                when {
                    focused -> Modifier.border(1.dp, p.focus, effectiveShape)
                    g.glass && (filled || selected || hovered) -> Modifier.border(
                        1.dp,
                        Brush.linearGradient(listOf(p.rim, p.rim.copy(alpha = 0.35f), p.rim.copy(alpha = 0.75f))),
                        effectiveShape,
                    )
                    else -> Modifier
                },
            )
            .hoverable(interaction, enabled = enabled)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = {
                    suppressed = true
                    showTip = false
                    onClick()
                },
            )
            .pointerHoverIcon(if (enabled) PointerIcon.Hand else PointerIcon.Default)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        DesktopGlyphIcon(glyph, foreground, Modifier.size(glyphSize), strokeScale = 1f)
        if (showTip && !tooltip.isNullOrBlank()) DesktopTooltip(tooltip)
    }
}

@Composable
fun DesktopSearchField(
    placeholder: String = "Поиск",
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val shape = RoundedCornerShape(g.searchRadius)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(g.searchHeight)
            .then(
                Modifier.workspaceSurface(
                    shape = shape,
                    fill = if (hovered) p.hover else p.searchField,
                    outline = g.classic,
                    elevated = false,
                ),
            )
            .hoverable(interaction)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClickLabel = placeholder, onClick = onClick)
            .pointerHoverIcon(PointerIcon.Hand)
            .semantics { contentDescription = placeholder }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DesktopGlyphIcon(DesktopGlyph.Search, p.muted, Modifier.size(16.dp), strokeScale = 1f)
        Spacer(Modifier.width(7.dp))
        Text(placeholder, color = p.muted, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 1)
    }
}

data class SlimPlayerTags(
    val root: String = "miniPlayer",
    val previous: String = "miniPrev",
    val playPause: String = "miniPlayPause",
    val next: String = "miniNext",
    val expand: String = "",
    val close: String = "miniClose",
    val progress: String = "musicClock",
)

/**
 * Thin 36dp flat player strip placed directly below the chat header. No card, no gradient:
 * transport on the left, "Artist — Title" centered, expand/close on the right, 2dp progress on
 * the bottom edge.
 */
@Composable
fun SlimMusicPlayerBar(
    title: String,
    artist: String,
    playing: Boolean,
    progress: Float,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    onPrevious: (() -> Unit)? = null,
    onNext: (() -> Unit)? = null,
    onExpand: (() -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    previousEnabled: Boolean = onPrevious != null,
    nextEnabled: Boolean = onNext != null,
    toggleEnabled: Boolean = true,
    closeEnabled: Boolean = true,
    tags: SlimPlayerTags = SlimPlayerTags(),
) {
    val p = workspacePalette.current
    val g = workspaceGeometry()
    val fraction = progress.coerceIn(0f, 1f)
    val barShape: Shape = if (g.classic) RectangleShape else RoundedCornerShape(if (g.tonal) 16.dp else 14.dp)
    Box(
        modifier = modifier
            .padding(horizontal = if (g.classic) 0.dp else 8.dp)
            .fillMaxWidth()
            .height(DesktopMetrics.playerHeight)
            .workspaceSurface(barShape, p.playerBar, elevated = !g.classic)
            .then(
                if (g.classic) Modifier.drawBehind {
                    drawLine(p.line, Offset(0f, size.height - 0.5f), Offset(size.width, size.height - 0.5f), 1.dp.toPx())
                } else Modifier,
            )
            .then(
                if (onExpand != null) {
                    Modifier
                        .clickable(role = Role.Button, onClickLabel = "Открыть плеер", onClick = onExpand)
                        .pointerHoverIcon(PointerIcon.Hand)
                } else Modifier,
            )
            .testTag(tags.root),
    ) {
        Row(
            Modifier.fillMaxSize().padding(start = if (g.classic) 6.dp else 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onPrevious != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Previous,
                    contentDescription = "Предыдущий трек",
                    onClick = onPrevious,
                    enabled = previousEnabled,
                    size = 28.dp,
                    glyphSize = 13.dp,
                    tooltip = "Предыдущий трек",
                    modifier = Modifier.testTag(tags.previous),
                )
            }
            DesktopIconButton(
                glyph = if (playing) DesktopGlyph.Pause else DesktopGlyph.Play,
                contentDescription = if (playing) "Пауза" else "Воспроизвести",
                onClick = onToggle,
                enabled = toggleEnabled,
                size = 28.dp,
                glyphSize = 14.dp,
                tint = if (playing) p.accent else null,
                tooltip = if (playing) "Пауза" else "Воспроизвести",
                modifier = Modifier.testTag(tags.playPause),
            )
            if (onNext != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Next,
                    contentDescription = "Следующий трек",
                    onClick = onNext,
                    enabled = nextEnabled,
                    size = 28.dp,
                    glyphSize = 13.dp,
                    tooltip = "Следующий трек",
                    modifier = Modifier.testTag(tags.next),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "$artist — $title",
                modifier = Modifier.weight(1f),
                color = p.text,
                fontSize = 12.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.width(6.dp))
            if (onExpand != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Expand,
                    contentDescription = "Открыть плеер",
                    onClick = onExpand,
                    size = 28.dp,
                    glyphSize = 14.dp,
                    tooltip = "Открыть плеер",
                    modifier = if (tags.expand.isNotBlank()) Modifier.testTag(tags.expand) else Modifier,
                )
            }
            if (onClose != null) {
                DesktopIconButton(
                    glyph = DesktopGlyph.Close,
                    contentDescription = "Закрыть",
                    onClick = onClose,
                    enabled = closeEnabled,
                    size = 28.dp,
                    glyphSize = 12.dp,
                    tooltip = "Закрыть",
                    modifier = Modifier.testTag(tags.close),
                )
            }
        }
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(fraction)
                .height(2.dp)
                .background(p.accent)
                .testTag(tags.progress)
                .semantics { stateDescription = "${(fraction * 100).toInt()}%" },
        )
    }
}
