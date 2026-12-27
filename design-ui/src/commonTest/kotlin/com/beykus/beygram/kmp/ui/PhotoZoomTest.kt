package com.beykus.beygram.kmp.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import kotlin.test.Test
import kotlin.test.assertEquals

class PhotoZoomTest {
    private val viewport = IntSize(400, 400)
    private val square = IntSize(100, 100)

    @Test fun focalZoomKeepsTheTouchedPointUntilBoundsAndResetsAtUnitScale() {
        val focused = PhotoZoom().zoomTo(2.5f, viewport, square, focalPoint = Offset(300f, 250f))
        assertEquals(2.5f, focused.scale)
        assertEquals(Offset(-150f, -75f), focused.offset)
        val centered = focused.zoomTo(5f, viewport, square)
        assertEquals(Offset(-300f, -150f), centered.offset)
        assertEquals(PhotoZoom(), centered.zoomTo(1f, viewport, square, pan = Offset(500f, 600f)))
    }

    @Test fun panIsLimitedByFitGeometryAndResizeReclamps() {
        val portrait = IntSize(100, 400) // fitted width = 100, height = 400
        val first = PhotoZoom().zoomTo(2f, viewport, portrait, pan = Offset(1000f, -1000f))
        assertEquals(Offset(0f, -200f), first.offset)
        val maxed = first.zoomTo(50f, viewport, portrait, pan = Offset(1000f, -1000f))
        assertEquals(PHOTO_MAX_ZOOM, maxed.scale)
        assertEquals(Offset(50f, -800f), maxed.offset)
        // Wide window: narrow image remains centered; vertical pan clamps to the new height.
        assertEquals(Offset(0f, -400f), maxed.bounded(IntSize(800, 200), portrait).offset)
    }

    @Test fun invalidGestureOrViewportCannotCreateInvalidTransform() {
        val current = PhotoZoom(2f, Offset(30f, 40f))
        assertEquals(current, current.zoomTo(Float.NaN, viewport, square))
        assertEquals(current, current.zoomTo(3f, viewport, square, pan = Offset(Float.POSITIVE_INFINITY, 0f)))
        assertEquals(PhotoZoom(2f), current.bounded(IntSize.Zero, square))
        assertEquals(PhotoZoom(), PhotoZoom(Float.NaN, Offset(Float.NaN, Float.NaN)).bounded(viewport, square))
    }
}
