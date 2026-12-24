package com.kladde.app.photos

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoZoomStateTest {
    private val viewport = Size(1000f, 2000f)
    private val center = Offset(500f, 1000f)

    @Test
    fun doubleTapTogglesBetweenBaseAndZoomedAndResetsPan() {
        val base = PhotoZoomState()
        assertFalse(base.isZoomed)
        assertEquals(PhotoZoomState(scale = 2.5f), base.toggleDoubleTap())

        val zoomed = base.toggleDoubleTap(Offset(680f, 860f), viewport, viewport)
        assertTrue(zoomed.isZoomed)
        assertEquals(2.5f, zoomed.scale, 0.001f)

        assertEquals(-270f, zoomed.offsetX, 0.001f)
        assertEquals(210f, zoomed.offsetY, 0.001f)

        val reset = zoomed.toggleDoubleTap(center, viewport, viewport)
        assertFalse(reset.isZoomed)
        assertEquals(PhotoZoomState(), reset)
    }

    @Test
    fun transformClampsScaleAndPanWithinScaledBounds() {
        val zoomed =
            PhotoZoomState().transform(
                zoomChange = 10f,
                panX = 5000f,
                panY = -5000f,
                viewportWidth = viewport.width,
                viewportHeight = viewport.height,
            )
        assertEquals(4f, zoomed.scale, 0.001f)
        assertEquals(1500f, zoomed.offsetX, 0.001f)
        assertEquals(-3000f, zoomed.offsetY, 0.001f)

        val shrunk = zoomed.transform(0.1f, 50f, 50f, viewport.width, viewport.height)
        assertEquals(PhotoZoomState(), shrunk)
    }

    @Test
    fun pinchKeepsAnOffCenterImagePointUnderTheMovingFingers() {
        val zoom =
            PhotoZoomState().transform(
                zoomChange = 1.9f,
                panX = 20f,
                panY = -10f,
                viewportWidth = viewport.width,
                viewportHeight = viewport.height,
                focal = Offset(680f, 1080f),
                photo = Size(600f, 800f),
            )
        assertEquals(1.9f, zoom.scale, 0.001f)
        assertEquals(-142f, zoom.offsetX, 0.001f)
        assertEquals(-82f, zoom.offsetY, 0.001f)
        val atLimit = zoom.transform(99f, 0f, 0f, viewport.width, viewport.height, Offset(700f, 1000f))
        val attemptPastLimit = atLimit.transform(2f, 0f, 0f, viewport.width, viewport.height, Offset(700f, 1000f))
        assertEquals(atLimit, attemptPastLimit)
    }

    @Test
    fun panningCannotExposeMoreLetterboxWhenAFittedPhotoIsShorterThanTheViewport() {
        val zoom =
            PhotoZoomState().transform(
                zoomChange = 2f,
                panX = 10000f,
                panY = -10000f,
                viewportWidth = viewport.width,
                viewportHeight = viewport.height,
                photo = Size(2000f, 1000f),
            )
        assertEquals(500f, zoom.offsetX, 0.001f)
        assertEquals(0f, zoom.offsetY, 0.001f)
    }

    @Test
    fun sampleSizeDownsamplesOnlyImagesLargerThanTargetEdge() {
        assertEquals(1, displaySampleSize(512, 384, 512))
        assertEquals(2, displaySampleSize(1024, 768, 512))
        assertEquals(3, displaySampleSize(5000, 3000, 2048))
        assertEquals(1, displaySampleSize(0, 0, 512))
    }
}
