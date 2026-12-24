package com.kladde.app.photos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoZoomStateTest {
    @Test
    fun doubleTapTogglesBetweenBaseAndZoomedAndResetsPan() {
        val base = PhotoZoomState()
        assertFalse(base.isZoomed)

        val zoomed = base.toggleDoubleTap()
        assertTrue(zoomed.isZoomed)
        assertEquals(2.5f, zoomed.scale, 0.001f)

        val reset = zoomed.copy(offsetX = 120f, offsetY = -80f).toggleDoubleTap()
        assertFalse(reset.isZoomed)
        assertEquals(PhotoZoomState(), reset)
    }

    @Test
    fun transformClampsScaleAndPanWithinScaledBounds() {
        val zoomed = PhotoZoomState().transform(
            zoomChange = 10f,
            panX = 5000f,
            panY = -5000f,
            viewportWidth = 1000f,
            viewportHeight = 2000f,
        )
        assertEquals(4f, zoomed.scale, 0.001f)
        assertEquals(1500f, zoomed.offsetX, 0.001f)
        assertEquals(-3000f, zoomed.offsetY, 0.001f)

        val shrunk = zoomed.transform(0.1f, 50f, 50f, 1000f, 2000f)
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

        assertEquals(PhotoZoomState(), clamped.reset())
    }

    @Test
    fun sampleSizeDownsamplesOnlyImagesLargerThanTargetEdge() {
        assertEquals(1, displaySampleSize(512, 384, 512))
        assertEquals(2, displaySampleSize(1024, 768, 512))
        assertEquals(3, displaySampleSize(5000, 3000, 2048))
        assertEquals(1, displaySampleSize(0, 0, 512))
    }
}
