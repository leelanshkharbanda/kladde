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
        val zoomed =
            PhotoZoomState().transform(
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
    fun sampleSizeDownsamplesOnlyImagesLargerThanTargetEdge() {
        assertEquals(1, displaySampleSize(512, 384, 512))
        assertEquals(2, displaySampleSize(1024, 768, 512))
        assertEquals(3, displaySampleSize(5000, 3000, 2048))
        assertEquals(1, displaySampleSize(0, 0, 512))
    }
}
