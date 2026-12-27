package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal const val PHOTO_MIN_ZOOM = 1f
internal const val PHOTO_MAX_ZOOM = 5f
internal const val PHOTO_DOUBLE_TAP_ZOOM = 2.5f
internal const val PHOTO_ZOOM_STEP = 1.5f

/**
 * Geometry for a centered ContentScale.Fit photo. Based on BeyGram Android 0.0.9.0
 * MediaViews.ZoomableImage / offsetAroundPoint; constrain pan against the fitted
 * image rather than the whole viewport (portrait/landscape letterbox axes differ).
 * Stores only viewport-relative scale and translation, never a bitmap or media grant.
 */
internal data class PhotoZoom(
    val scale: Float = PHOTO_MIN_ZOOM,
    val offset: Offset = Offset.Zero,
) {
    fun bounded(viewport: IntSize, image: IntSize): PhotoZoom {
        val safeScale = if (scale.isFinite()) scale.coerceIn(PHOTO_MIN_ZOOM, PHOTO_MAX_ZOOM) else PHOTO_MIN_ZOOM
        if (viewport.width <= 0 || viewport.height <= 0 || image.width <= 0 || image.height <= 0 ||
            safeScale == PHOTO_MIN_ZOOM) return PhotoZoom(safeScale)

        val fit = minOf(viewport.width.toFloat() / image.width, viewport.height.toFloat() / image.height)
        val maxX = ((image.width * fit * safeScale - viewport.width) / 2f).coerceAtLeast(0f)
        val maxY = ((image.height * fit * safeScale - viewport.height) / 2f).coerceAtLeast(0f)
        return PhotoZoom(safeScale, Offset(
            if (offset.x.isFinite()) offset.x.coerceIn(-maxX, maxX) else 0f,
            if (offset.y.isFinite()) offset.y.coerceIn(-maxY, maxY) else 0f,
        ))
    }

    /** Anchor the requested viewport point while zooming; clamp only at the image edge. */
    fun zoomTo(target: Float, viewport: IntSize, image: IntSize, focalPoint: Offset? = null,
        pan: Offset = Offset.Zero): PhotoZoom {
        val current = bounded(viewport, image)
        if (!target.isFinite() || !pan.x.isFinite() || !pan.y.isFinite() ||
            (focalPoint != null && (!focalPoint.x.isFinite() || !focalPoint.y.isFinite()))) return current
        val next = target.coerceIn(PHOTO_MIN_ZOOM, PHOTO_MAX_ZOOM)
        val center = Offset(viewport.width / 2f, viewport.height / 2f)
        val relative = (focalPoint ?: center) - center
        val translated = relative - (relative - current.offset) * (next / current.scale) + pan
        return PhotoZoom(next, translated).bounded(viewport, image)
    }
}

/**
 * Consumes only the bitmap already emitted by PhotoViewer's owner-scoped loader.
 * No additional file fetch, cache, save or native operation. Its composition is
 * removed when the transfer is revoked/unavailable; all gesture state is local.
 */
@Composable
internal fun ZoomablePhoto(image: ImageBitmap) {
    var zoom by remember(image) { mutableStateOf(PhotoZoom()) }
    var viewport by remember(image) { mutableStateOf(IntSize.Zero) }
    val dimensions = remember(image) { IntSize(image.width, image.height) }
    val transform = rememberTransformableState { centroid, factor, pan, _ ->
        // The exact Compose 1.13 centroid-aware overload also supports desktop
        // Ctrl-scroll / trackpad gestures; Unspecified means the viewport center.
        val focalPoint = centroid.takeUnless { it == Offset.Unspecified }
        zoom = zoom.zoomTo(zoom.scale * factor, viewport, dimensions, focalPoint = focalPoint, pan = pan)
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().weight(1f)
                .clipToBounds()
                .onSizeChanged {
                    viewport = it
                    zoom = zoom.bounded(it, dimensions)
                }
                // The input is attached to the fixed viewport, not the transformed child.
                .transformable(transform, canPan = { zoom.scale > PHOTO_MIN_ZOOM }, lockRotationOnZoomPan = true)
                .pointerInput(image) {
                    detectTapGestures(onDoubleTap = { point ->
                        val target = if (zoom.scale > PHOTO_MIN_ZOOM) PHOTO_MIN_ZOOM else PHOTO_DOUBLE_TAP_ZOOM
                        zoom = zoom.zoomTo(target, viewport, dimensions, point)
                    })
                }
                .testTag("photoZoomViewport"),
            contentAlignment = Alignment.Center,
        ) {
            Image(image, "Фото",
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom.scale
                    scaleY = zoom.scale
                    translationX = zoom.offset.x
                    translationY = zoom.offset.y
                }.testTag("photoViewerImage"),
                contentScale = ContentScale.Fit,
            )
        }
        // Keep discrete zoom controls reachable with a mouse, keyboard or TalkBack.
        // They are outside the gesture viewport and don't consume pan/pinch gestures.
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center) {
            TextButton(
                onClick = { zoom = zoom.zoomTo(zoom.scale / PHOTO_ZOOM_STEP, viewport, dimensions) },
                enabled = zoom.scale > PHOTO_MIN_ZOOM,
                modifier = Modifier.testTag("photoZoomOut").semantics { contentDescription = "Уменьшить фото" },
            ) { Text("−", color = Color.White.copy(alpha = if (zoom.scale > PHOTO_MIN_ZOOM) 1f else 0.38f)) }
            Text("${(zoom.scale * 100).roundToInt()}%", color = Color.White,
                modifier = Modifier.testTag("photoZoomLevel"))
            TextButton(
                onClick = { zoom = zoom.zoomTo(zoom.scale * PHOTO_ZOOM_STEP, viewport, dimensions) },
                enabled = zoom.scale < PHOTO_MAX_ZOOM,
                modifier = Modifier.testTag("photoZoomIn").semantics { contentDescription = "Увеличить фото" },
            ) { Text("+", color = Color.White.copy(alpha = if (zoom.scale < PHOTO_MAX_ZOOM) 1f else 0.38f)) }
        }
    }
}
