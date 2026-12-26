package com.kladde.app.maps

import com.kladde.app.database.NamedPlaceRow
import com.kladde.app.navigation.KladdeRoute
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

internal sealed interface MapScope {
    data object Journal : MapScope

    data class Month(
        val yearMonth: String,
    ) : MapScope

    data class Day(
        val localDay: String,
    ) : MapScope

    data class Entry(
        val entryId: String,
    ) : MapScope

    fun toRoute(): KladdeRoute.MapView =
        when (this) {
            Journal -> KladdeRoute.MapView("journal", null)
            is Month -> KladdeRoute.MapView("month", yearMonth)
            is Day -> KladdeRoute.MapView("day", localDay)
            is Entry -> KladdeRoute.MapView("entry", entryId)
        }

    companion object {
        fun fromRoute(route: KladdeRoute.MapView): MapScope =
            when (route.scope) {
                "month" -> route.targetId?.let(::Month) ?: Journal
                "day" -> route.targetId?.let(::Day) ?: Journal
                "entry" -> route.targetId?.let(::Entry) ?: Journal
                else -> Journal
            }
    }
}

internal data class NamedPlaceCursor(
    val localDay: String,
    val occurredMs: Long,
    val entryId: String,
)

internal data class NamedPlacePage(
    val rows: List<NamedPlaceRow>,
    val next: NamedPlaceCursor?,
)

enum class MapPointKind(
    val sortOrder: Int,
) {
    ENTRY(0),
    PHOTO(1),
    VISIT(2),
}

data class MapPoint(
    val id: String,
    val latE7: Int,
    val lonE7: Int,
    val label: String,
    val localDay: String,
    val kind: MapPointKind = MapPointKind.ENTRY,
    val entryId: String? = null,
    val mediaId: String? = null,
    val accuracyM: Float? = null,
) {
    val isVisit: Boolean get() = kind == MapPointKind.VISIT
}

data class MapCluster(
    val id: String,
    val centerLatE7: Int,
    val centerLonE7: Int,
    val points: List<MapPoint>,
) {
    val count: Int get() = points.size
    internal val normX: Double = MapProjection.lonToNormX(centerLonE7)
    internal val normY: Double = MapProjection.latToNormY(centerLatE7)
    internal val allVisits: Boolean = points.all { it.isVisit }
}

/**
 * Deterministic local grid clusterer so map pin clustering never depends on remote servers (K32).
 */
object LocalMapClusterer {
    const val MIN_LAT_E7: Int = -900_000_000
    const val MAX_LAT_E7: Int = 900_000_000
    const val LON_HALF_E7: Int = 1_800_000_000
    private const val LON_FULL_E7: Long = 3_600_000_000L

    fun normalizeLonE7(lonE7: Int): Int {
        val wrapped = ((lonE7.toLong() + LON_HALF_E7) % LON_FULL_E7 + LON_FULL_E7) % LON_FULL_E7
        return (wrapped - LON_HALF_E7).toInt()
    }

    fun cellSizeForZoom(zoom: Float): Int =
        when {
            zoom < 3.5f -> 200_000_000
            zoom < 5.5f -> 60_000_000
            zoom < 7.5f -> 15_000_000
            zoom < 9.5f -> 4_000_000
            zoom < 11.5f -> 1_000_000
            zoom < 13.5f -> 200_000
            zoom < 15.5f -> 50_000
            zoom < 17f -> 12_000
            else -> 3_000
        }

    fun cluster(
        points: List<MapPoint>,
        cellSizeE7: Int = 50_000,
    ): List<MapCluster> {
        require(cellSizeE7 > 0) { "Cluster cell size must be positive" }
        val groups = HashMap<Long, ArrayList<MapPoint>>()
        for (p in points) {
            if (p.latE7 !in MIN_LAT_E7..MAX_LAT_E7) continue
            val gx = Math.floorDiv(p.latE7, cellSizeE7)
            val gy = Math.floorDiv(normalizeLonE7(p.lonE7), cellSizeE7)
            val packed = (gx.toLong() shl 32) or (gy.toLong() and 0xFFFF_FFFFL)
            groups.getOrPut(packed) { ArrayList() }.add(p)
        }
        if (groups.isEmpty()) return emptyList()
        val pointOrder =
            compareByDescending<MapPoint> { it.localDay }
                .thenBy { it.kind.sortOrder }
                .thenBy { it.id }
        val clusters = ArrayList<MapCluster>(groups.size)
        for ((packed, members) in groups) {
            members.sortWith(pointOrder)
            var latSum = 0L
            for (m in members) latSum += m.latE7.toLong()
            val avgLat = (latSum.toDouble() / members.size).toInt()
            val avgLon = circularMeanLonE7(members)
            val gx = (packed shr 32).toInt()
            val gy = packed.toInt()
            clusters.add(
                MapCluster(
                    id = "$gx:$gy",
                    centerLatE7 = avgLat,
                    centerLonE7 = avgLon,
                    points = members,
                ),
            )
        }
        clusters.sortBy { it.id }
        return clusters
    }

    private fun circularMeanLonE7(members: List<MapPoint>): Int {
        var minLon = Int.MAX_VALUE
        var maxLon = Int.MIN_VALUE
        var lonSum = 0L
        for (m in members) {
            val lon = normalizeLonE7(m.lonE7)
            if (lon < minLon) minLon = lon
            if (lon > maxLon) maxLon = lon
            lonSum += lon.toLong()
        }
        if (maxLon.toLong() - minLon.toLong() <= LON_HALF_E7) {
            return (lonSum.toDouble() / members.size).toInt()
        }
        var sinSum = 0.0
        var cosSum = 0.0
        for (m in members) {
            val lon = normalizeLonE7(m.lonE7)
            val rad = (lon / 1e7) * (PI / 180.0)
            sinSum += sin(rad)
            cosSum += cos(rad)
        }
        val angleDeg = atan2(sinSum, cosSum) * (180.0 / PI)
        return normalizeLonE7((angleDeg * 1e7).roundToInt())
    }
}
