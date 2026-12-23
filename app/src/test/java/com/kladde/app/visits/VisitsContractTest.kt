package com.kladde.app.visits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class VisitsContractTest {
    private val zone = ZoneId.of("UTC")
    private val midnight = Instant.parse("2026-12-18T00:00:00Z")

    @Test
    fun stationaryJitterMergesButNeverInventsFineAccuracy() {
        val recorded =
            VisitDwell.plan(
                listOf(at(1, 0, accuracy = 70f), at(2, 2, lat = 1.0006), at(3, 6, accuracy = 260f)),
                emptySet(),
                minute(90),
            )
        val visit = recorded.completed.single()
        assertEquals(minute(0), visit.start)
        assertEquals(minute(6), visit.end)
        assertEquals(260f, visit.fix.accuracyMeters)
        assertEquals(10_000_000, visit.fix.latE7)
        assertTrue(recorded.pending.isEmpty())
    }

    @Test
    fun shortPassThroughProducesNoVisitAndSeparatesAHourLongUnknownGap() {
        val moving = listOf(at(1, 0), at(2, 2, lat = 1.03), at(3, 65, lat = 1.05))
        val plan = VisitDwell.plan(moving, emptySet(), minute(145))
        assertTrue(plan.completed.isEmpty())
        assertEquals(listOf(VisitGap(minute(2), minute(65))), plan.unknownGaps)
        assertEquals(setOf(id(1), id(2), id(3)), plan.receipts)
    }

    @Test
    fun overnightVisitIntersectsTwoDaysButMidnightEndpointDoesNotSpill() {
        val plan = VisitDwell.plan(listOf(at(1, -10), at(2, 8)), emptySet(), minute(85))
        val visit = plan.completed.single()
        assertTrue(visit.intersects(LocalDate.of(2026, 12, 17), zone))
        assertTrue(visit.intersects(LocalDate.of(2026, 12, 18), zone))
        assertFalse(visit.intersects(LocalDate.of(2026, 12, 19), zone))
        assertFalse(visit.copy(end = midnight).intersects(LocalDate.of(2026, 12, 18), zone))
    }

    @Test
    fun keepsAnOpenClusterPendingAndReplayReceiptsPreventDuplicateAfterRestart() {
        val first = at(1, 0)
        val better = at(2, 6, accuracy = 149f)
        val sameTime = at(3, 6, accuracy = 177f)
        val samples = listOf(sameTime, first, better, first)
        val open = VisitDwell.plan(samples, emptySet(), minute(10))
        assertEquals(setOf(id(1), id(2), id(3)), open.pending)
        assertTrue(open.completed.isEmpty())
        assertTrue(open.receipts.isEmpty())
        val committed = VisitDwell.plan(samples, emptySet(), minute(72))
        assertEquals(id(1), committed.completed.single().id)
        assertEquals(setOf(id(1), id(2), id(3)), committed.receipts)
        val restarted = VisitDwell.plan(samples, committed.receipts, minute(72))
        assertTrue(restarted.completed.isEmpty())
        assertTrue(restarted.receipts.isEmpty())
        assertEquals(committed.receipts, restarted.duplicateReceipts)
    }

    @Test
    fun zoneChangeDoesNotContinueAVisitAndConflictingCopiesCannotCreateOne() {
        val changed = at(2, 7).copy(zone = ZoneId.of("Asia/Kolkata"))
        val conflict = at(3, 20)
        val different = conflict.copy(at = minute(21))
        val plan = VisitDwell.plan(listOf(at(1, 0), changed, conflict, different), emptySet(), minute(90))
        assertTrue(plan.completed.isEmpty())
        assertEquals(setOf(id(3)), plan.rejected)
        assertEquals(setOf(id(1), id(2), id(3)), plan.receipts)
    }

    @Test
    fun coarsensBeforeStoringAndRejectsBadAccuracyOrCoordinates() {
        val fix = checkNotNull(VisitFix.coarse(13.1234567, -179.9998, 1f))
        assertEquals(131_230_000, fix.latE7)
        assertEquals(-1_800_000_000, fix.lonE7)
        assertEquals(150f, fix.accuracyMeters)
        assertNull(VisitFix.coarse(100.0, 0.0, 1f))
        assertNull(VisitFix.coarse(0.0, 0.0, 900f))
        assertNull(VisitFix.coarse(0.0, 0.0, Float.NaN))
    }

    @Test
    fun activationRequiresCoarseThenBackgroundAndRejectsStaleCallbackAfterStopOrRegrant() {
        val firstRegistration = VisitRegistrationToken("fixture-generation", 7)
        val active = VisitCollectionAccess(true, true, true, true, true, false)
        assertEquals(
            VisitCollectionStatus.NEEDS_FOREGROUND_PERMISSION,
            active.copy(hasCoarseForeground = false).status,
        )
        assertEquals(VisitCollectionStatus.NEEDS_BACKGROUND_PERMISSION, active.copy(hasBackground = false).status)
        assertEquals(VisitCollectionStatus.BATTERY_RESTRICTED, active.copy(batteryRestricted = true).status)
        assertEquals(VisitCollectionStatus.OFF, active.copy(deviceUnlockedSinceBoot = false).status)
        assertTrue(acceptsPassiveVisit(active, firstRegistration, firstRegistration))
        assertFalse(acceptsPassiveVisit(active.copy(optedIn = false), firstRegistration, firstRegistration))
        assertFalse(acceptsPassiveVisit(active, firstRegistration.copy(admissionRevision = 8), firstRegistration))
        assertFalse(acceptsPassiveVisit(active, firstRegistration.copy(generation = "replaced"), firstRegistration))
    }

    private fun at(
        n: Long,
        minute: Long,
        lat: Double = 1.0,
        accuracy: Float = 140f,
    ) = VisitSample(id(n), minute(minute), zone, checkNotNull(VisitFix.coarse(lat, 2.0, accuracy)))

    private fun minute(value: Long): Instant = midnight.plusSeconds(value * 60)

    private fun id(value: Long): UUID = UUID(0, value)
}
