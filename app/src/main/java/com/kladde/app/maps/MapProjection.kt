package com.kladde.app.maps

import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

data class MapCamera(
    val centerLatE7: Int,
    val centerLonE7: Int,
    val zoom: Float,
)

data class TileKey(
    val z: Int,
    val x: Int,
    val y: Int,
)

data class ScreenPoint(
    val x: Float,
    val y: Float,
)

internal object MapProjection {
    const val MIN_ZOOM = 2f
    const val MAX_ZOOM = 18f
    const val TILE_SIZE_PX = 256f
    private const val MAX_MERCATOR_LAT_DEG = 85.05112878
    private const val LON_FULL_E7 = 3_600_000_000L

    val DEFAULT_CAMERA =
        MapCamera(
            centerLatE7 = 200_000_000,
            centerLonE7 = 0,
            zoom = 2.5f,
        )

    fun clampLatDeg(latDeg: Double): Double = latDeg.coerceIn(-MAX_MERCATOR_LAT_DEG, MAX_MERCATOR_LAT_DEG)

    fun clampLatE7(latE7: Int): Int = (clampLatDeg(latE7 / 1e7) * 1e7).roundToInt()

    fun worldSizePx(zoom: Float): Double = TILE_SIZE_PX * 2.0.pow(zoom.toDouble())

    fun lonToNormX(lonE7: Int): Double = (LocalMapClusterer.normalizeLonE7(lonE7) / 1e7 + 180.0) / 360.0

    fun latToNormY(latE7: Int): Double {
        val latRad = clampLatDeg(latE7 / 1e7) * PI / 180.0
        return (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0
    }

    fun normXToLonE7(normX: Double): Int {
        val wrapped = ((normX % 1.0) + 1.0) % 1.0
        val deg = wrapped * 360.0 - 180.0
        return LocalMapClusterer.normalizeLonE7((deg * 1e7).roundToInt())
    }

    fun normYToLatE7(normY: Double): Int {
        val clamped = normY.coerceIn(0.0, 1.0)
        val n = PI - 2.0 * PI * clamped
        val latDeg = clampLatDeg(atan(sinh(n)) * 180.0 / PI)
        return (latDeg * 1e7).roundToInt()
    }

    fun project(
        latE7: Int,
        lonE7: Int,
        camera: MapCamera,
        widthPx: Float,
        heightPx: Float,
    ): ScreenPoint {
        val world = worldSizePx(camera.zoom)
        var dxNorm = lonToNormX(lonE7) - lonToNormX(camera.centerLonE7)
        if (dxNorm > 0.5) dxNorm -= 1.0
        if (dxNorm < -0.5) dxNorm += 1.0
        val dyNorm = latToNormY(latE7) - latToNormY(camera.centerLatE7)
        return ScreenPoint(
            x = (widthPx / 2f + dxNorm * world).toFloat(),
            y = (heightPx / 2f + dyNorm * world).toFloat(),
        )
    }

    fun unproject(
        xPx: Float,
        yPx: Float,
        camera: MapCamera,
        widthPx: Float,
        heightPx: Float,
    ): Pair<Int, Int> {
        val world = worldSizePx(camera.zoom)
        val normX = lonToNormX(camera.centerLonE7) + (xPx - widthPx / 2f) / world
        val normY = latToNormY(camera.centerLatE7) + (yPx - heightPx / 2f) / world
        return normYToLatE7(normY) to normXToLonE7(normX)
    }

    fun pan(
        camera: MapCamera,
        dragDxPx: Float,
        dragDyPx: Float,
    ): MapCamera {
        val world = worldSizePx(camera.zoom)
        val nextX = lonToNormX(camera.centerLonE7) - dragDxPx / world
        val nextY = (latToNormY(camera.centerLatE7) - dragDyPx / world).coerceIn(0.0, 1.0)
        return camera.copy(
            centerLatE7 = normYToLatE7(nextY),
            centerLonE7 = normXToLonE7(nextX),
        )
    }

    fun zoomBy(
        camera: MapCamera,
        delta: Float,
    ): MapCamera = camera.copy(zoom = (camera.zoom + delta).coerceIn(MIN_ZOOM, MAX_ZOOM))

    fun transform(
        camera: MapCamera,
        focusX: Float,
        focusY: Float,
        panX: Float,
        panY: Float,
        scale: Float,
    ): MapCamera {
        val zoomed = if (scale == 1f) camera else zoomBy(camera, log2(scale.toDouble()).toFloat())
        val actualScale =
            if (zoomed.zoom == camera.zoom) {
                1f
            } else {
                2.0.pow((zoomed.zoom - camera.zoom).toDouble()).toFloat()
            }
        // Keep the point under the previous finger midpoint at the new midpoint after zooming.
        val dx = panX + focusX * (1f - actualScale)
        val dy = panY + focusY * (1f - actualScale)
        return if (dx == 0f && dy == 0f) zoomed else pan(zoomed, dx, dy)
    }

    /**
     * Fits all valid points into view using the shortest longitude arc across the antimeridian.
     */
    fun fitCamera(
        points: List<MapPoint>,
        fallback: MapCamera = DEFAULT_CAMERA,
    ): MapCamera {
        val valid = points.filter { it.latE7 in LocalMapClusterer.MIN_LAT_E7..LocalMapClusterer.MAX_LAT_E7 }
        if (valid.isEmpty()) return fallback
        val minLat = valid.minOf { it.latE7 }
        val maxLat = valid.maxOf { it.latE7 }
        val sortedLons = valid.map { LocalMapClusterer.normalizeLonE7(it.lonE7).toLong() }.sorted()

        var maxGap = -1L
        var gapEndIndex = 0
        for (i in sortedLons.indices) {
            val next = if (i + 1 < sortedLons.size) sortedLons[i + 1] else sortedLons[0] + LON_FULL_E7
            val gap = next - sortedLons[i]
            if (gap > maxGap) {
                maxGap = gap
                gapEndIndex = (i + 1) % sortedLons.size
            }
        }
        val lonSpanE7 = LON_FULL_E7 - maxGap
        val arcStart = sortedLons[gapEndIndex]
        val centerLonRaw = arcStart + lonSpanE7 / 2L
        val centerLonE7 =
            LocalMapClusterer.normalizeLonE7(
                (((centerLonRaw + LocalMapClusterer.LON_HALF_E7) % LON_FULL_E7 + LON_FULL_E7) % LON_FULL_E7 - LocalMapClusterer.LON_HALF_E7)
                    .toInt(),
            )
        val centerLatE7 = clampLatE7(((minLat.toLong() + maxLat.toLong()) / 2L).toInt())

        val latSpanDeg = (maxLat.toLong() - minLat.toLong()) / 1e7
        val lonSpanDeg = lonSpanE7 / 1e7
        if (latSpanDeg < 0.0005 && lonSpanDeg < 0.0005) {
            return MapCamera(centerLatE7, centerLonE7, 14f)
        }
        val dominantDeg = max(latSpanDeg * 1.6, lonSpanDeg * 1.4).coerceAtLeast(0.002)
        val fittedZoom = log2(360.0 / dominantDeg).toFloat().coerceIn(MIN_ZOOM, 16f)
        return MapCamera(centerLatE7, centerLonE7, fittedZoom)
    }

    fun visibleTiles(
        camera: MapCamera,
        widthPx: Int,
        heightPx: Int,
        maxTiles: Int = 16,
    ): List<TileKey> {
        if (widthPx <= 0 || heightPx <= 0) return emptyList()
        val z = floor(camera.zoom).toInt().coerceIn(MIN_ZOOM.toInt(), MAX_ZOOM.toInt())
        val count = 1 shl z
        val world = TILE_SIZE_PX * count
        val centerX = lonToNormX(camera.centerLonE7) * world
        val centerY = latToNormY(camera.centerLatE7) * world
        val minTileX = floor((centerX - widthPx / 2.0) / TILE_SIZE_PX).toInt()
        val maxTileX = floor((centerX + widthPx / 2.0) / TILE_SIZE_PX).toInt()
        val minTileY = floor((centerY - heightPx / 2.0) / TILE_SIZE_PX).toInt().coerceIn(0, count - 1)
        val maxTileY = floor((centerY + heightPx / 2.0) / TILE_SIZE_PX).toInt().coerceIn(0, count - 1)

        val result = ArrayList<TileKey>()
        for (ty in minTileY..maxTileY) {
            for (tx in minTileX..maxTileX) {
                val wrappedX = ((tx % count) + count) % count
                val key = TileKey(z, wrappedX, ty)
                if (key !in result) result.add(key)
                if (result.size >= maxTiles) return result
            }
        }
        return result
    }
}

internal fun <T : Any> MutableMap<TileKey, T>.retainVisibleTiles(visible: List<TileKey>) {
    keys.retainAll(visible.toSet())
}

internal inline fun <T : Any> Map<TileKey, T>.visitVisibleTiles(
    visible: List<TileKey>,
    visit: (TileKey, T) -> Unit,
): Boolean {
    var visited = false
    for (key in visible) {
        val value = get(key) ?: continue
        visit(key, value)
        visited = true
    }
    return visited
}
