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
    fun zoomInAndZoomOutStepAndClampWithinBounds() {
        var state = PhotoZoomState()
        assertFalse(state.isZoomed)
        assertTrue(state.canZoomIn)
        assertFalse(state.canZoomOut)

        state = state.zoomIn(viewportWidth = 1000f, viewportHeight = 800f)
        assertTrue(state.isZoomed)
        assertEquals(1.5f, state.scale, 0.001f)
        assertTrue(state.canZoomIn)
        assertTrue(state.canZoomOut)

        repeat(10) {
            state = state.zoomIn(viewportWidth = 1000f, viewportHeight = 800f)
        }
        assertEquals(4f, state.scale, 0.001f)
        assertFalse(state.canZoomIn)
        assertTrue(state.canZoomOut)

        // Pan to max bounds, then zoom out and verify pan offsets re-clamp to smaller bounds
        state = state.panBy(deltaX = 5000f, deltaY = -5000f, viewportWidth = 1000f, viewportHeight = 800f)
        assertEquals(1500f, state.offsetX, 0.001f)
        assertEquals(-1200f, state.offsetY, 0.001f)

        state = state.zoomOut(viewportWidth = 1000f, viewportHeight = 800f)
        assertEquals(3.5f, state.scale, 0.001f)
        assertEquals(1250f, state.offsetX, 0.001f)
        assertEquals(-1000f, state.offsetY, 0.001f)

        repeat(10) {
            state = state.zoomOut(viewportWidth = 1000f, viewportHeight = 800f)
        }
        assertEquals(PhotoZoomState(), state)
        assertFalse(state.isZoomed)
        assertFalse(state.canZoomOut)
    }

    @Test
    fun zoomOutResetsAtBaseZoomEpsilon() {
        val barelyZoomed = PhotoZoomState(scale = 1.02f, offsetX = 10f, offsetY = -10f)
        val reset = barelyZoomed.zoomOut(viewportWidth = 1000f, viewportHeight = 1000f, step = 0.015f)
        assertEquals(PhotoZoomState(), reset)
    }

    @Test
    fun panByIsNoOpWhenUnzoomedAndClampsWhenZoomed() {
        val unzoomed = PhotoZoomState().panBy(100f, -100f, viewportWidth = 1000f, viewportHeight = 800f)
        assertEquals(PhotoZoomState(), unzoomed)

        val zoomed = PhotoZoomState(scale = 2f)
        val panned = zoomed.panBy(deltaX = 200f, deltaY = -150f, viewportWidth = 1000f, viewportHeight = 800f)
        assertEquals(200f, panned.offsetX, 0.001f)
        assertEquals(-150f, panned.offsetY, 0.001f)

        val clamped = panned.panBy(deltaX = 2000f, deltaY = -2000f, viewportWidth = 1000f, viewportHeight = 800f)
        assertEquals(500f, clamped.offsetX, 0.001f)
        assertEquals(-400f, clamped.offsetY, 0.001f)

        // Repeated pan in the clamped direction must be a no-op so D-pad focus can exit.
        assertEquals(clamped, clamped.panBy(deltaX = 200f, deltaY = -200f, viewportWidth = 1000f, viewportHeight = 800f))

        assertEquals(PhotoZoomState(), clamped.reset())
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
