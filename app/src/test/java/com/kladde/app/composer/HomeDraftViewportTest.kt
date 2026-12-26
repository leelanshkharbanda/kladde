package com.kladde.app.composer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt

class HomeDraftViewportTest {
    @Test fun ordinaryRestAndFullyFocusedEndpointsKeepTheOriginalWriterLimit() {
        assertEquals(112, homeDraftViewportHeightPx(554f, 0f, 0f, 112f, 48f))
        assertEquals(193, homeDraftViewportHeightPx(386f, 168f, 1f, 112f, 48f))
        assertEquals(277, homeDraftViewportHeightPx(554f, 0f, 1f, 112f, 48f))
    }

    @Test fun imeAndHardwareProgressDoNotOvershootTheOldFocusedEndpoint() {
        for (full in listOf(96f, 170f, 260f, 450f, 554f, 740f, 960f)) {
            for (inset in listOf(0f, 42f, 168f, 220f, 350f, 500f).filter { it < full }) {
                val heights =
                    (0..20).map { frame ->
                        val progress = frame / 20f
                        val current = inset * progress
                        val available = full - current
                        homeDraftViewportHeightPx(available, current, progress, 112f, 48f).also { height ->
                            assertTrue(height in 48..(available / 2f).coerceAtLeast(48f).roundToInt())
                        }
                    }
                assertEquals((full / 2f).coerceIn(48f, 112f).roundToInt(), heights.first())
                assertEquals(((full - inset) / 2f).coerceAtLeast(48f).roundToInt(), heights.last())
                val growing = heights.last() >= heights.first()
                assertTrue(heights.zipWithNext().all { (a, b) -> if (growing) b >= a else b <= a })
            }
        }
    }
}
