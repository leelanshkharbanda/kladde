package com.kladde.app.maps

import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.VisitEntity
import com.kladde.app.placement.formatCoordinates
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

internal class MapRepository(
    private val database: KladdeDatabase,
    private val vault: VaultSession? = null,
) {
    fun observePoints(
        scope: MapScope,
        includeVisits: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        extraPoints: List<MapPoint> = emptyList(),
    ): Flow<List<MapPoint>> =
        database.invalidationTracker
            .createFlow("entry", "entry_place", "entry_media", "media", "visit")
            .map { readPoints(scope, includeVisits, zone, extraPoints) }
            .distinctUntilChanged()

    internal suspend fun readPoints(
        scope: MapScope,
        includeVisits: Boolean = true,
        zone: ZoneId = ZoneId.systemDefault(),
        extraPoints: List<MapPoint> = emptyList(),
    ): List<MapPoint> {
        checkVaultOpen()
        return try {
            val rows =
                when (scope) {
                    MapScope.Journal -> {
                        database.entryPlaceDao().getJournalPlacedEntries()
                    }

                    is MapScope.Month -> {
                        val month = YearMonth.parse(scope.yearMonth)
                        database.entryPlaceDao().getMonthPlacedEntries(
                            month.atDay(1).toString(),
                            month.atEndOfMonth().toString(),
                        )
                    }

                    is MapScope.Day -> {
                        database.entryPlaceDao().getDayPlacedEntries(scope.localDay)
                    }

                    is MapScope.Entry -> {
                        database.entryPlaceDao().getEntryPlacedRows(scope.entryId)
                    }
                }
            checkVaultOpen()

            val points = ArrayList<MapPoint>(rows.size + extraPoints.size)
            val seenEntryIds = HashSet<String>()
            for (row in rows) {
                val lat = row.latE7 ?: continue
                val lon = row.lonE7 ?: continue
                val displayLabel =
                    row.placeLabel?.takeIf(String::isNotBlank)
                        ?: row.body
                            .lineSequence()
                            .firstOrNull { it.isNotBlank() }
                            ?.trim()
                            ?.take(60)
                        ?: formatCoordinates(lat, lon).orEmpty()
                if (seenEntryIds.add(row.entryId)) {
                    points.add(
                        MapPoint(
                            id = "entry:${row.entryId}",
                            latE7 = lat,
                            lonE7 = lon,
                            label = displayLabel,
                            localDay = row.localDay,
                            kind = MapPointKind.ENTRY,
                            entryId = row.entryId,
                            accuracyM = row.accuracyM,
                        ),
                    )
                }
                val photoId = row.photoMediaId
                if (photoId != null) {
                    points.add(
                        MapPoint(
                            id = "photo:$photoId",
                            latE7 = lat,
                            lonE7 = lon,
                            label = displayLabel,
                            localDay = row.localDay,
                            kind = MapPointKind.PHOTO,
                            entryId = row.entryId,
                            mediaId = photoId,
                            accuracyM = row.accuracyM,
                        ),
                    )
                }
            }

            if (includeVisits && scope !is MapScope.Entry) {
                val visits = loadVisits(scope, zone)
                checkVaultOpen()
                visits.forEach { visit ->
                    val visitDay =
                        Instant
                            .ofEpochMilli(visit.startMs)
                            .atZone(runCatching { ZoneId.of(visit.zoneId) }.getOrDefault(zone))
                            .toLocalDate()
                            .toString()
                    points.add(
                        MapPoint(
                            id = "visit:${visit.id}",
                            latE7 = visit.latE7,
                            lonE7 = visit.lonE7,
                            label =
                                visit.label?.takeIf(String::isNotBlank)
                                    ?: formatCoordinates(visit.latE7, visit.lonE7).orEmpty(),
                            localDay = visitDay,
                            kind = MapPointKind.VISIT,
                            accuracyM = visit.accuracyM,
                        ),
                    )
                }
            }

            points.addAll(extraPoints)
            checkVaultOpen()
            points
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            checkVaultOpen()
            throw error
        }
    }

    fun observeNamedPlaces(
        scope: MapScope,
        before: NamedPlaceCursor?,
    ): Flow<NamedPlacePage> =
        database.invalidationTracker
            .createFlow("entry", "entry_place")
            .map { readNamedPlaces(scope, before) }
            .distinctUntilChanged()

    internal suspend fun readNamedPlaces(
        scope: MapScope,
        before: NamedPlaceCursor?,
    ): NamedPlacePage {
        checkVaultOpen()
        val dao = database.entryPlaceDao()
        val pageSize = 32
        val rows =
            if (scope is MapScope.Entry) {
                dao.getNamedPlaceEntry(scope.entryId)
            } else {
                val (firstDay, lastDay) =
                    when (scope) {
                        MapScope.Journal -> "0000-01-01" to "9999-12-31"
                        is MapScope.Day -> scope.localDay to scope.localDay
                        is MapScope.Month -> YearMonth.parse(scope.yearMonth).let { it.atDay(1).toString() to it.atEndOfMonth().toString() }
                        is MapScope.Entry -> error("Entry scope is read by its exact ID")
                    }
                val cursor = before ?: NamedPlaceCursor("9999-12-31", Long.MAX_VALUE, "")
                dao.getNamedPlacePage(firstDay, lastDay, cursor.localDay, cursor.occurredMs, cursor.entryId, pageSize + 1)
            }
        checkVaultOpen()
        val page = rows.take(pageSize)
        val next = if (rows.size > page.size) page.last().let { NamedPlaceCursor(it.localDay, it.occurredMs, it.entryId) } else null
        return NamedPlacePage(page, next)
    }

    private suspend fun loadVisits(
        scope: MapScope,
        zone: ZoneId,
    ): List<VisitEntity> =
        when (scope) {
            MapScope.Journal -> {
                database.daySourceDao().getAllVisits()
            }

            is MapScope.Day -> {
                val day = LocalDate.parse(scope.localDay)
                val startMs = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val endMs =
                    day
                        .plusDays(1)
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli()
                database.daySourceDao().getVisitsOverlapping(startMs, endMs)
            }

            is MapScope.Month -> {
                val month = YearMonth.parse(scope.yearMonth)
                val startMs =
                    month
                        .atDay(1)
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli()
                val endMs =
                    month
                        .plusMonths(1)
                        .atDay(1)
                        .atStartOfDay(zone)
                        .toInstant()
                        .toEpochMilli()
                database.daySourceDao().getVisitsOverlapping(startMs, endMs)
            }

            is MapScope.Entry -> {
                emptyList()
            }
        }

    private fun checkVaultOpen() {
        if (vault != null && !vault.isOpen) throw CancellationException("Vault session is closed")
    }
}
