package com.kladde.app.maps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MapVisibleTilesTest {
    @Test fun panningAndZoomingReadAndRetainOnlyTheCurrentViewport() {
        val visited = mutableSetOf<TileKey>()
        val retained = CountingTiles()
        var camera = MapCamera(0, 1_798_000_000, 11.5f)
        var mostVisible = 0
        var mostRetained = 0
        var mostExamined = 0
        var crossedAntimeridian = false
        repeat(120) { frame ->
            val before = camera
            camera = MapProjection.pan(camera, -510f, if (frame % 2 == 0) 150f else -80f)
            if (before.centerLonE7 > 0 && camera.centerLonE7 < 0) crossedAntimeridian = true
            if (frame > 0 && frame % 30 == 0) camera = MapProjection.zoomBy(camera, 1f)
            val visible = MapProjection.visibleTiles(camera, 900, 1_600)
            assertTrue(visible.isNotEmpty())
            mostVisible = maxOf(mostVisible, visible.size)
            visited.addAll(visible)

            val drawnBeforeLoad = mutableListOf<TileKey>()
            // MapCanvas can draw the new viewport before its loading effect runs.
            val prior = retained.tiles.keys.toSet()
            retained.visitVisibleTiles(visible) { key, _ -> drawnBeforeLoad += key }
            assertEquals(visible.filter { it in prior }, drawnBeforeLoad)
            retained.retainVisibleTiles(visible)
            assertEquals(prior.intersect(visible.toSet()), retained.tiles.keys)

            for (key in visible) retained.tiles[key] = key
            retained.lookups = 0
            val drawn = mutableListOf<TileKey>()
            assertTrue(
                retained.visitVisibleTiles(visible) { key, value ->
                    assertEquals(key, value)
                    drawn += key
                },
            )
            assertEquals(visible, drawn)
            assertEquals(visible.size, retained.lookups)
            mostExamined = maxOf(mostExamined, retained.lookups)
            mostRetained = maxOf(mostRetained, retained.size)
        }
        assertTrue("The path should exercise the wrapped seam", crossedAntimeridian)
        assertTrue("The same run would accumulate far more old tiles than one viewport", visited.size > mostVisible * 10)
        assertEquals(mostVisible, mostRetained)
        assertEquals(mostVisible, mostExamined)
        println("MAP_VISIBLE_TILES frames=120 historical=${visited.size} maxExamined=$mostExamined maxRetained=$mostRetained")
    }

    @Test fun emptyCurrentViewportUsesTheFallbackEvenIfOldTilesStillExist() {
        val oldTile = TileKey(11, 8, 8)
        val cache = CountingTiles()
        cache.tiles[oldTile] = oldTile

        assertFalse(cache.visitVisibleTiles(listOf(TileKey(12, 16, 16))) { _, _ -> error("Tile is not visible") })
        cache.retainVisibleTiles(emptyList())
        assertTrue(cache.isEmpty())
        cache.lookups = 0
        assertFalse(cache.visitVisibleTiles(emptyList()) { _, _ -> error("No raster when no tiles are permitted") })
        assertEquals(0, cache.lookups)
    }

    private class CountingTiles(
        val tiles: MutableMap<TileKey, TileKey> = mutableMapOf(),
    ) : MutableMap<TileKey, TileKey> by tiles {
        var lookups = 0

        override fun get(key: TileKey): TileKey? {
            lookups++
            return tiles[key]
        }
    }
}
