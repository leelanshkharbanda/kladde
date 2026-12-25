package com.kladde.app.health

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HealthContractTest {
    private val zone = ZoneId.of("America/New_York")
    private val spring = HealthDayWindow(LocalDate.of(2024, 3, 10), zone)
    private val dayBefore = HealthDayWindow(spring.date.minusDays(1), zone)
    private val all = HealthKind.entries.toSet()
    private val present = instant("2024-03-12T12:00:00Z")

    @Test
    fun oneProviderAggregateForStepsPreservesZeroVersusMissingDuringDst() =
        runBlocking {
            val gateway =
                SyntheticGateway().apply {
                    access = setOf(HealthKind.STEPS)
                    total = 0L
                }
            val reader = HealthDayReader(gateway, grant = { HealthGrant(true, all, false, 0) }, now = { present })
            assertEquals(HealthResult.Ready(HealthValue.Steps(0)), reader.read(HealthKind.STEPS, spring))
            assertEquals(listOf(HealthInterval(spring.start, spring.endExclusive)), gateway.stepCalls)
            assertEquals(
                23L,
                gateway.stepCalls
                    .single()
                    .duration
                    .toHours(),
            )
            assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), reader.read(HealthKind.SLEEP, spring))
            assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), reader.read(HealthKind.WORKOUTS, spring))
            assertEquals(emptyList<HealthInterval>(), gateway.intervalCalls)
            gateway.total = null
            assertEquals(HealthResult.Missing, reader.read(HealthKind.STEPS, spring))
        }

    @Test
    fun sourceOptInOsHistoryGrantAndMissingServiceStayIndependent() =
        runBlocking {
            val gateway =
                SyntheticGateway().apply {
                    supported = false
                    access = all
                }
            var grant = HealthGrant(true, setOf(HealthKind.STEPS), false, 0)
            val reader = HealthDayReader(gateway, grant = { grant }, now = { present })
            val old = HealthDayWindow(LocalDate.of(2024, 1, 1), zone)
            assertEquals(HealthResult.Disabled, reader.read(HealthKind.SLEEP, old))
            assertEquals(HealthResult.Unavailable(HealthProblem.UNSUPPORTED), reader.read(HealthKind.STEPS, old))
            gateway.supported = true
            assertEquals(HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE), reader.read(HealthKind.STEPS, old))
            gateway.history = true
            assertEquals(HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE), reader.read(HealthKind.STEPS, old))
            assertEquals(emptyList<HealthInterval>(), gateway.stepCalls)
            grant = grant.copy(historyEnabled = true, revision = 1)
            gateway.total = 17L
            assertEquals(HealthResult.Ready(HealthValue.Steps(17)), reader.read(HealthKind.STEPS, old))
            gateway.history = false
            assertEquals(HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE), reader.read(HealthKind.STEPS, old))
            assertEquals(listOf(HealthInterval(old.start, old.endExclusive)), gateway.stepCalls)
        }

    @Test
    fun wakingAcrossMidnightCountsOnceAndOverlappingAwakeNeverCountsAsSleep() {
        val start = instant("2024-03-10T02:00:00Z")
        val end = instant("2024-03-10T10:00:00Z")
        val record =
            SleepRecord(
                "a",
                HealthInterval(start, end),
                listOf(
                    stage("2024-03-10T02:00:00Z", "2024-03-10T04:00:00Z", SleepKind.DEEP),
                    stage("2024-03-10T03:30:00Z", "2024-03-10T04:00:00Z", SleepKind.AWAKE),
                    stage("2024-03-10T04:00:00Z", "2024-03-10T08:00:00Z", SleepKind.LIGHT),
                    stage("2024-03-10T08:00:00Z", "2024-03-10T09:00:00Z", SleepKind.REM),
                ),
            )
        val trackerDuplicate = SleepRecord("b", HealthInterval(start, end), emptyList())
        val shortUnknown = SleepRecord("c", HealthInterval(end.minusSeconds(60), end), emptyList())
        val candidates = listOf(trackerDuplicate, shortUnknown, record)
        val sleep = candidates.sleepFor(spring).single()
        assertEquals("a", sleep.id)
        assertEquals(Duration.ofMinutes(390), sleep.recordedAsleep)
        assertEquals(Duration.ofHours(1), sleep.unknownDuration)
        assertNull(sleep.totalAsleep)
        assertEquals(emptyList<SleepSummary>(), candidates.sleepFor(dayBefore))
        assertNull(listOf(trackerDuplicate).sleepFor(spring).single().totalAsleep)
    }

    @Test
    fun aBetterStagedOverlappingSleepFromYesterdayCannotHideTheSelectedWake() {
        val midnight = spring.start
        val previousTime = HealthInterval(midnight.minusSeconds(21_600), midnight.minusSeconds(1_800))
        val selectedTime = HealthInterval(midnight.minusSeconds(3_600), midnight.plusSeconds(3_600))
        val previous = SleepRecord("previous", previousTime, listOf(SleepStage(previousTime, SleepKind.DEEP)))
        val selected = SleepRecord("selected", selectedTime, listOf(SleepStage(selectedTime, SleepKind.ASLEEP)))
        val duplicate =
            SleepRecord(
                "duplicate",
                HealthInterval(midnight.minusSeconds(2_700), selectedTime.end),
                emptyList(),
            )
        val sessions = listOf(duplicate, selected, previous)

        assertEquals(listOf("selected"), sessions.sleepFor(spring).map { it.id })
        assertEquals(Duration.ofHours(2), sessions.sleepFor(spring).single().totalAsleep)
        assertEquals(listOf("previous"), sessions.sleepFor(dayBefore).map { it.id })
    }

    @Test
    fun dateBoundaryAndExplicitlyAwakeStagesAreNotInferredSleep() {
        val wake = spring.start
        val actual = HealthInterval(wake.minusSeconds(3600), wake)
        val awake = SleepRecord("midnight", actual, listOf(SleepStage(actual, SleepKind.AWAKE)))
        assertEquals(Duration.ZERO, listOf(awake).sleepFor(spring).single().totalAsleep)
        assertEquals(emptyList<SleepSummary>(), listOf(awake).sleepFor(dayBefore))
        val unknown = awake.copy(stages = listOf(SleepStage(actual, SleepKind.UNKNOWN)))
        assertNull(listOf(unknown).sleepFor(spring).single().totalAsleep)
    }

    @Test
    fun exerciseOnlyRetainsMeasuredOverlapAndDoesNotCollapseDistinctExerciseIntervals() =
        runBlocking {
            val time = HealthInterval(spring.start.minusSeconds(10), spring.start.plusSeconds(10))
            val looping = WorkoutRecord("a", time, 40)
            val duplicate = WorkoutRecord("b", time, 40)
            val different = WorkoutRecord("c", time, 41)
            val touching = WorkoutRecord("d", HealthInterval(time.start, spring.start), 40)
            val gateway =
                SyntheticGateway().apply {
                    access = setOf(HealthKind.WORKOUTS)
                    activity = listOf(looping, duplicate, different, touching)
                }
            val reader = HealthDayReader(gateway, grant = { HealthGrant(true, all, false, 0) }, now = { present })
            assertEquals(
                HealthResult.Ready(HealthValue.Workouts(listOf(looping, different))),
                reader.read(HealthKind.WORKOUTS, spring),
            )
            assertEquals(listOf(HealthInterval(dayBefore.start, spring.endExclusive)), gateway.intervalCalls)
            assertEquals(20L, time.duration.seconds)
            assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), reader.read(HealthKind.STEPS, spring))
        }

    @Test
    fun sourceRevocationAndForegroundRevisionDiscardInFlightValues() =
        runBlocking {
            var grant = HealthGrant(true, all, false, 0)
            val gateway =
                SyntheticGateway().apply {
                    access = all
                    total = 127L
                }
            val reader = HealthDayReader(gateway, grant = { grant }, now = { present })
            gateway.afterRead = { gateway.access = emptySet() }
            assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), reader.read(HealthKind.STEPS, spring))
            gateway.access = all
            gateway.afterRead = { grant = grant.copy(foreground = false, revision = 1) }
            assertEquals(HealthResult.Disabled, reader.read(HealthKind.STEPS, spring))
            gateway.afterRead = { error("No provider call while backgrounded") }
            assertEquals(HealthResult.Disabled, reader.read(HealthKind.STEPS, spring))
            assertEquals(2, gateway.stepCalls.size)
        }

    @Test
    fun eligibilityUsesTheRequestedDayAndClampsOnlyEarlierLookback() =
        runBlocking {
            val gateway = SyntheticGateway().apply { access = all }
            val reader = HealthDayReader(gateway, { HealthGrant(true, all, false, 0) }, { present })
            val today = present.atZone(zone).toLocalDate()
            val floor = present.minus(Duration.ofDays(30))
            for (offset in listOf(29L, 1L)) {
                val day = HealthDayWindow(today.minusDays(offset), zone)
                val safe = HealthInterval(day.start.minusSeconds(3_600), day.start.plusSeconds(3_600))
                val beforeFloor = HealthInterval(floor.minusSeconds(1), day.start.plusSeconds(1))
                gateway.nights = listOf(SleepRecord("earlier", beforeFloor, emptyList()), SleepRecord("sleep", safe, emptyList()))
                val workout = WorkoutRecord("workout", safe, 40)
                gateway.activity = listOf(WorkoutRecord("earlier", beforeFloor, 40), workout)
                val expectedSleep = SleepSummary("sleep", safe, listOf(SleepStage(safe, SleepKind.UNKNOWN)))
                assertEquals(HealthResult.Ready(HealthValue.Sleep(listOf(expectedSleep))), reader.read(HealthKind.SLEEP, day))
                assertEquals(HealthResult.Ready(HealthValue.Workouts(listOf(workout))), reader.read(HealthKind.WORKOUTS, day))
                val requiredStart =
                    maxOf(
                        floor,
                        day.date
                            .minusDays(1)
                            .atStartOfDay(zone)
                            .toInstant(),
                    )
                assertEquals(List(2) { HealthInterval(requiredStart, day.endExclusive) }, gateway.intervalCalls.takeLast(2))
            }
            val older = HealthDayWindow(today.minusDays(30), zone)
            assertEquals(HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE), reader.read(HealthKind.SLEEP, older))
            assertEquals(4, gateway.intervalCalls.size)
        }

    @Test
    fun clockIsSampledOnceEvenWhenAccessIsRechecked() =
        runBlocking {
            val gateway =
                SyntheticGateway().apply {
                    access = all
                    total = 16L
                }
            var calls = 0
            val reader =
                HealthDayReader(gateway, { HealthGrant(true, all, false, 0) }) {
                    if (calls++ == 0) present else present.plus(Duration.ofDays(60))
                }
            assertEquals(HealthResult.Ready(HealthValue.Steps(16)), reader.read(HealthKind.STEPS, spring))
            assertEquals(1, calls)
        }

    @Test
    fun losingWorkoutsDoesNotInvalidateStepsButDeniesWorkoutsBeforePublication() =
        runBlocking {
            val gateway =
                SyntheticGateway().apply {
                    access = all
                    total = 16L
                }
            var grant = HealthGrant(true, all, false, 0)
            val reader = HealthDayReader(gateway, { grant }, { present })
            gateway.afterRead = {
                grant = grant.copy(enabled = all - HealthKind.WORKOUTS)
                gateway.access = all - HealthKind.WORKOUTS
            }
            assertEquals(HealthResult.Ready(HealthValue.Steps(16)), reader.read(HealthKind.STEPS, spring))
            assertEquals(HealthResult.Disabled, reader.read(HealthKind.WORKOUTS, spring))
            grant = grant.copy(enabled = all)
            gateway.access = all
            gateway.activity = listOf(WorkoutRecord("workout", HealthInterval(spring.start, spring.start.plusSeconds(1)), 40))
            gateway.afterRead = { gateway.access = all - HealthKind.WORKOUTS }
            assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), reader.read(HealthKind.WORKOUTS, spring))
        }

    @Test
    fun consentGateBridgeKeepsHealthKindsIndependentAndDropsDataOnLock() =
        runBlocking {
            val stored = mutableSetOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_WORKOUTS)
            val store =
                object : SourceConsentStore {
                    override suspend fun enabled() = stored.toSet()

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) {
                        if (enabled) stored.add(source) else stored.remove(source)
                    }
                }
            val granted = mutableSetOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_WORKOUTS)
            val gate =
                SourceConsentGate.open(store) { source ->
                    if (source in granted) SourceAccess.READY else SourceAccess.UNAVAILABLE
                }
            try {
                assertFalse(
                    gate.states.value
                        .toHealthGrant()
                        .foreground,
                )
                gate.setForeground(true)
                val initial = gate.states.value.toHealthGrant()
                assertTrue(initial.foreground)
                assertEquals(setOf(HealthKind.STEPS, HealthKind.WORKOUTS), initial.enabled)
                assertFalse(initial.historyEnabled)

                val stepsBefore = initial.forKind(HealthKind.STEPS)
                gate.setEnabled(JournalSource.HEALTH_WORKOUTS, false)
                val afterWorkoutOff = gate.states.value.toHealthGrant()
                assertEquals(stepsBefore, afterWorkoutOff.forKind(HealthKind.STEPS))
                assertEquals(setOf(HealthKind.STEPS), afterWorkoutOff.enabled)

                gate.setForeground(false)
                val backgrounded = gate.states.value.toHealthGrant()
                assertFalse(backgrounded.foreground)
                assertTrue(backgrounded.enabled.isEmpty())
            } finally {
                gate.close()
            }
        }

    private fun stage(
        from: String,
        to: String,
        kind: SleepKind,
    ) = SleepStage(HealthInterval(instant(from), instant(to)), kind)

    private fun instant(value: String) = Instant.parse(value)

    private class SyntheticGateway : HealthGateway {
        var supported = true
        var history = false
        var access = emptySet<HealthKind>()
        var total: Long? = null
        var nights = emptyList<SleepRecord>()
        var activity = emptyList<WorkoutRecord>()
        var afterRead: () -> Unit = {}
        val stepCalls = mutableListOf<HealthInterval>()
        val intervalCalls = mutableListOf<HealthInterval>()

        override fun available() = supported

        override fun historyGranted() = history

        override fun granted(kind: HealthKind) = kind in access

        override suspend fun steps(interval: HealthInterval): Long? {
            stepCalls += interval
            return total.also { afterRead() }
        }

        override suspend fun sleep(
            interval: HealthInterval,
            ensureGranted: () -> Unit,
        ): List<SleepRecord> {
            ensureGranted()
            intervalCalls += interval
            return nights.also { afterRead() }
        }

        override suspend fun workouts(
            interval: HealthInterval,
            ensureGranted: () -> Unit,
        ): List<WorkoutRecord> {
            ensureGranted()
            intervalCalls += interval
            return activity.also { afterRead() }
        }
    }
}
