package com.kladde.app.visits

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

@ConsistentCopyVisibility
internal data class VisitFix private constructor(
    val latE7: Int,
    val lonE7: Int,
    val accuracyMeters: Float,
) {
    companion object {
        fun coarse(
            latitude: Double,
            longitude: Double,
            accuracyMeters: Float,
        ): VisitFix? {
            if (!latitude.isFinite() || latitude !in -90.0..90.0 ||
                !longitude.isFinite() || longitude !in -180.0..180.0 ||
                !accuracyMeters.isFinite() || accuracyMeters <= 0f || accuracyMeters > 500f
            ) {
                return null
            }
            return VisitFix(
                (latitude * 1_000).roundToInt() * 10_000,
                (longitude * 1_000).roundToInt() * 10_000,
                maxOf(accuracyMeters, 150f),
            )
        }
    }
}

internal data class VisitSample(
    val operation: UUID,
    val at: Instant,
    val zone: ZoneId,
    val fix: VisitFix,
)

internal data class RecordedVisit(
    val id: UUID,
    val start: Instant,
    val end: Instant,
    val zone: ZoneId,
    val fix: VisitFix,
) {
    fun intersects(
        date: LocalDate,
        displayZone: ZoneId,
    ): Boolean =
        start < date.plusDays(1).atStartOfDay(displayZone).toInstant() &&
            end > date.atStartOfDay(displayZone).toInstant()
}

internal data class VisitGap(
    val start: Instant,
    val end: Instant,
)

internal data class VisitReplayPlan(
    val completed: List<RecordedVisit>,
    val unknownGaps: List<VisitGap>,
    val receipts: Set<UUID>,
    val pending: Set<UUID>,
    val duplicateReceipts: Set<UUID>,
    val rejected: Set<UUID>,
)

internal object VisitDwell {
    const val MAX_BATCH = 512
    const val RAW_RETENTION_MS = 7 * 24 * 60 * 60 * 1_000L
    private const val MINIMUM_STAY_MS = 5 * 60 * 1_000L
    private const val MAXIMUM_GAP_MS = 60 * 60 * 1_000L
    private const val RADIUS_METERS = 170.0

    fun plan(
        samples: List<VisitSample>,
        alreadyCommitted: Set<UUID>,
        now: Instant,
    ): VisitReplayPlan {
        require(samples.size <= MAX_BATCH)
        val replayed = linkedSetOf<UUID>()
        val rejected = linkedSetOf<UUID>()
        val oldest = now.minusMillis(RAW_RETENTION_MS)
        val candidates =
            samples.groupBy(VisitSample::operation).mapNotNull { (id, grouped) ->
                val value = grouped.first()
                when {
                    id in alreadyCommitted -> {
                        null.also { replayed += id }
                    }

                    grouped.any { it != value } || value.at < oldest || value.at > now || value.at <= Instant.EPOCH -> {
                        null.also { rejected += id }
                    }

                    else -> {
                        value
                    }
                }
            }
        val observations =
            candidates.groupBy(VisitSample::at).toSortedMap().map { (_, sameTime) ->
                val head = sameTime.minWith(compareBy<VisitSample> { it.fix.accuracyMeters }.thenBy { it.operation })
                Observation(head, sameTime.mapTo(linkedSetOf(), VisitSample::operation))
            }
        val visits = mutableListOf<RecordedVisit>()
        val gaps = mutableListOf<VisitGap>()
        val receipts = linkedSetOf<UUID>().apply { addAll(rejected) }
        val pending = linkedSetOf<UUID>()
        var cluster: Cluster? = null

        fun settle(segment: Cluster) {
            receipts += segment.operations
            if (segment.end.toEpochMilli() - segment.start.toEpochMilli() >= MINIMUM_STAY_MS) {
                val conservative =
                    checkNotNull(
                        VisitFix.coarse(
                            segment.anchor.latE7 / 1e7,
                            segment.anchor.lonE7 / 1e7,
                            segment.worstAccuracy,
                        ),
                    )
                visits += RecordedVisit(segment.id, segment.start, segment.end, segment.zone, conservative)
            }
        }

        for (event in observations) {
            val sample = event.best
            val existing = cluster
            if (existing == null) {
                cluster = Cluster(event)
                continue
            }
            val gapMs = sample.at.toEpochMilli() - existing.end.toEpochMilli()
            if (gapMs > MAXIMUM_GAP_MS || sample.zone != existing.zone ||
                distanceMeters(existing.anchor, sample.fix) > RADIUS_METERS
            ) {
                settle(existing)
                if (gapMs > MAXIMUM_GAP_MS) gaps += VisitGap(existing.end, sample.at)
                cluster = Cluster(event)
            } else {
                existing.accept(event)
            }
        }
        cluster?.let { open ->
            if (now.toEpochMilli() - open.end.toEpochMilli() > MAXIMUM_GAP_MS) {
                settle(open)
            } else {
                pending += open.operations
            }
        }
        return VisitReplayPlan(visits, gaps, receipts, pending, replayed, rejected)
    }

    private data class Observation(
        val best: VisitSample,
        val operations: Set<UUID>,
    )

    private class Cluster(
        event: Observation,
    ) {
        val id = event.best.operation
        val start = event.best.at
        val zone = event.best.zone
        val anchor = event.best.fix
        var end = start
            private set
        var worstAccuracy = anchor.accuracyMeters
            private set
        val operations = event.operations.toMutableSet()

        fun accept(event: Observation) {
            end = event.best.at
            worstAccuracy = maxOf(worstAccuracy, event.best.fix.accuracyMeters)
            operations += event.operations
        }
    }

    private fun distanceMeters(
        first: VisitFix,
        second: VisitFix,
    ): Double {
        val lat1 = Math.toRadians(first.latE7 / 1e7)
        val lat2 = Math.toRadians(second.latE7 / 1e7)
        val halfDeltaLat = (lat2 - lat1) / 2
        val halfDeltaLon = Math.toRadians((second.lonE7.toLong() - first.lonE7) / 1e7) / 2
        val chord =
            sin(halfDeltaLat) * sin(halfDeltaLat) +
                cos(lat1) * cos(lat2) * sin(halfDeltaLon) * sin(halfDeltaLon)
        return 12_742_000 * asin(sqrt(chord.coerceIn(0.0, 1.0)))
    }
}
