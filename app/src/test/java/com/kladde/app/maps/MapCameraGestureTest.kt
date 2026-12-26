package com.kladde.app.maps

import org.junit.Assert.assertEquals
import org.junit.Test

class MapCameraGestureTest {
    @Test fun pinchAndPanAcrossTheDateLineUseOnlyTheZoomStillAvailable() {
        val start = MapCamera(0, 1_799_999_000, 17.5f)
        val (lat, lon) = MapProjection.unproject(250f, 160f, start, 400f, 500f)

        val end = MapProjection.transform(start, 50f, -90f, 30f, 20f, 2f)
        val point = MapProjection.project(lat, lon, end, 400f, 500f)

        assertEquals(18f, end.zoom, 0f)
        assertEquals(280f, point.x, 0.05f)
        assertEquals(180f, point.y, 0.05f)
    }
}
