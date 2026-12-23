package com.kladde.app.health

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue
import com.kladde.app.day.DayTimeline
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class HealthDaySourceTest {
    private class MemoryConsentStore(
        initial: Set<JournalSource>,
    ) : SourceConsentStore {
        private val current = initial.toMutableSet()

        override suspend fun enabled(): Set<JournalSource> = current.toSet()

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) {
            if (enabled) current.add(source) else current.remove(source)
        }
    }

    @Test
    fun mapsKindsAndResultsIndependently() {
        assertEquals(DaySource.STEPS, HealthKind.STEPS.toDaySource())
        assertEquals(DaySource.SLEEP, HealthKind.SLEEP.toDaySource())
        assertEquals(DaySource.WORKOUTS, HealthKind.WORKOUTS.toDaySource())
        assertEquals(HealthKind.STEPS, DaySource.STEPS.toHealthKind())
        assertEquals(HealthKind.SLEEP, DaySource.SLEEP.toHealthKind())
        assertEquals(HealthKind.WORKOUTS, DaySource.WORKOUTS.toHealthKind())
        assertNull(DaySource.CALENDAR.toHealthKind())

        assertNull(HealthResult.Disabled.toDaySourceState(DaySource.STEPS))
        assertNull(HealthResult.Loading.toDaySourceState(DaySource.STEPS))
        assertEquals(DaySourceState.Empty, HealthResult.Missing.toDaySourceState(DaySource.STEPS))
        assertEquals(
            DaySourceState.Denied,
            HealthResult.Unavailable(HealthProblem.DENIED).toDaySourceState(DaySource.SLEEP),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.UNSUPPORTED),
            HealthResult.Unavailable(HealthProblem.UNSUPPORTED).toDaySourceState(DaySource.WORKOUTS),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.HISTORY_UNAVAILABLE),
            HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE).toDaySourceState(DaySource.SLEEP),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE),
            HealthResult.Unavailable(HealthProblem.INVALID_RESPONSE).toDaySourceState(DaySource.STEPS),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.FAILED),
            HealthResult.Unavailable(HealthProblem.SERVICE_UNAVAILABLE).toDaySourceState(DaySource.WORKOUTS),
        )

        assertEquals(
            DaySourceState.Ready(DaySourceValue.Steps(4_200L)),
            HealthResult.Ready(HealthValue.Steps(4_200L)).toDaySourceState(DaySource.STEPS),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE),
            HealthResult.Ready(HealthValue.Steps(-1L)).toDaySourceState(DaySource.STEPS),
        )
        assertEquals(
            DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE),
            HealthResult.Ready(HealthValue.Steps(10L)).toDaySourceState(DaySource.SLEEP),
        )

        val snapshot =
            HealthDaySnapshot()
                .withResult(HealthKind.STEPS, HealthResult.Ready(HealthValue.Steps(123L)))
                .withResult(HealthKind.WORKOUTS, HealthResult.Unavailable(HealthProblem.DENIED))
        assertEquals(HealthResult.Ready(HealthValue.Steps(123L)), snapshot.steps)
        assertEquals(HealthResult.Disabled, snapshot.sleep)
        assertEquals(HealthResult.Unavailable(HealthProblem.DENIED), snapshot.workouts)
    }

    @Test
    fun publishesScopedDayBoundariesAndKeepsConsentIndependent() =
        runBlocking {
            val zone = ZoneId.of("Europe/Berlin")
            val date = LocalDate.parse("2026-10-25") // DST fallback day in Europe/Berlin
            val consent =
                SourceConsentGate.open(
                    MemoryConsentStore(setOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_SLEEP, JournalSource.HEALTH_WORKOUTS)),
                ) { source ->
                    if (source == JournalSource.HEALTH_WORKOUTS) SourceAccess.REVOKED else SourceAccess.READY
                }
            consent.setForeground(true)
            try {
                val gate = DaySourceGate(consent)
                var timeline = DayTimeline.open(date, zone)
                val (afterSteps, stepsTicket) = timeline.load(DaySource.STEPS)
                timeline = afterSteps
                val (afterSleep, sleepTicket) = timeline.load(DaySource.SLEEP)
                timeline = afterSleep
                val (afterWorkouts, workoutsTicket) = timeline.load(DaySource.WORKOUTS)
                timeline = afterWorkouts

                val inDayWake = date.atStartOfDay(zone).plusHours(7).toInstant()
                val outOfDayWake =
                    date
                        .plusDays(1)
                        .atStartOfDay(zone)
                        .plusMinutes(5)
                        .toInstant()
                val sleepIn =
                    SleepSummary(
                        id = "sleep-in",
                        time = HealthInterval(inDayWake.minusSeconds(28_800), inDayWake),
                        stages = listOf(SleepStage(HealthInterval(inDayWake.minusSeconds(28_800), inDayWake), SleepKind.ASLEEP)),
                    )
                val sleepOut =
                    SleepSummary(
                        id = "sleep-out",
                        time = HealthInterval(outOfDayWake.minusSeconds(3_600), outOfDayWake),
                        stages = emptyList(),
                    )

                var snapshot = HealthDaySnapshot()
                val stepsPublished =
                    loadHealthDay(
                        gate = gate,
                        readHealth = { kind, window ->
                            assertEquals(HealthKind.STEPS, kind)
                            assertEquals(date, window.date)
                            assertEquals(zone, window.zone)
                            HealthResult.Ready(HealthValue.Steps(8_500L))
                        },
                        ticket = stepsTicket,
                    ) { done, result, state ->
                        timeline = timeline.finish(done, state)
                        snapshot = snapshot.withResult(HealthKind.STEPS, result)
                    }
                val sleepPublished =
                    loadHealthDay(
                        gate = gate,
                        readHealth = { _, _ -> HealthResult.Ready(HealthValue.Sleep(listOf(sleepIn, sleepOut))) },
                        ticket = sleepTicket,
                    ) { done, result, state ->
                        timeline = timeline.finish(done, state)
                        snapshot = snapshot.withResult(HealthKind.SLEEP, result)
                    }
                var workoutCalls = 0
                val workoutPublished =
                    loadHealthDay(
                        gate = gate,
                        readHealth = { _, _ ->
                            workoutCalls++
                            HealthResult.Ready(HealthValue.Workouts(emptyList()))
                        },
                        ticket = workoutsTicket,
                    ) { _, _, _ -> error("Revoked workouts must not publish") }

                assertTrue(stepsPublished)
                assertTrue(sleepPublished)
                assertFalse(workoutPublished)
                assertEquals(0, workoutCalls)
                assertEquals(
                    DaySourceState.Ready(DaySourceValue.Steps(8_500L)),
                    timeline.sourceState(DaySource.STEPS),
                )
                val sleepRows = ((timeline.sourceState(DaySource.SLEEP) as DaySourceState.Ready).value as DaySourceValue.Rows).rows
                assertEquals(listOf("sleep-in"), sleepRows.map { it.id.item })
                assertEquals(HealthResult.Ready(HealthValue.Steps(8_500L)), snapshot.steps)
                assertEquals(HealthResult.Disabled, snapshot.workouts)
            } finally {
                consent.close()
            }
        }

    @Test
    fun midFlightRevocationDropsResultAndLeavesOtherSourcesIntact() =
        runBlocking {
            val date = LocalDate.parse("2026-10-21")
            val zone = ZoneId.of("UTC")
            val consent =
                SourceConsentGate.open(
                    MemoryConsentStore(setOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_SLEEP)),
                ) { SourceAccess.READY }
            consent.setForeground(true)
            try {
                val gate = DaySourceGate(consent)
                var timeline = DayTimeline.open(date, zone)
                val (afterLoad, sleepTicket) = timeline.load(DaySource.SLEEP)
                timeline = afterLoad

                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                var publishCalls = 0
                val job =
                    async {
                        loadHealthDay(
                            gate = gate,
                            readHealth = { _, _ ->
                                withContext(NonCancellable) {
                                    started.complete(Unit)
                                    release.await()
                                    HealthResult.Ready(
                                        HealthValue.Sleep(
                                            listOf(
                                                SleepSummary(
                                                    id = "late-sleep",
                                                    time =
                                                        HealthInterval(
                                                            Instant.parse("2026-10-21T01:00:00Z"),
                                                            Instant.parse("2026-10-21T07:00:00Z"),
                                                        ),
                                                    stages = emptyList(),
                                                ),
                                            ),
                                        ),
                                    )
                                }
                            },
                            ticket = sleepTicket,
                        ) { _, _, _ -> publishCalls++ }
                    }

                withTimeout(5_000) { started.await() }
                assertTrue(consent.setEnabled(JournalSource.HEALTH_SLEEP, false))
                release.complete(Unit)

                assertFalse(withTimeout(5_000) { job.await() })
                assertEquals(0, publishCalls)
                assertTrue(consent.status(JournalSource.HEALTH_STEPS).enabled)
                assertFalse(consent.status(JournalSource.HEALTH_SLEEP).enabled)
            } finally {
                consent.close()
            }
        }

    @Test
    fun cancellationPropagatesSecurityExceptionRevokesAndNonHealthSourceIgnored() =
        runBlocking {
            val date = LocalDate.parse("2026-10-21")
            val zone = ZoneId.of("UTC")
            val consent =
                SourceConsentGate.open(
                    MemoryConsentStore(setOf(JournalSource.HEALTH_STEPS, JournalSource.HEALTH_WORKOUTS, JournalSource.CALENDAR)),
                ) { SourceAccess.READY }
            consent.setForeground(true)
            try {
                val gate = DaySourceGate(consent)
                var timeline = DayTimeline.open(date, zone)

                val (afterCalendar, calendarTicket) = timeline.load(DaySource.CALENDAR)
                timeline = afterCalendar
                var calendarCalls = 0
                assertFalse(
                    loadHealthDay(
                        gate = gate,
                        readHealth = { _, _ ->
                            calendarCalls++
                            HealthResult.Missing
                        },
                        ticket = calendarTicket,
                    ) { _, _, _ -> error("Calendar must not publish through health loader") },
                )
                assertEquals(0, calendarCalls)

                val (afterSteps, stepsTicket) = timeline.load(DaySource.STEPS)
                timeline = afterSteps
                var cancelledCaught = false
                var cancelledPublish = 0
                try {
                    loadHealthDay(
                        gate = gate,
                        readHealth = { _, _ -> throw CancellationException("cancelled read") },
                        ticket = stepsTicket,
                    ) { _, _, _ -> cancelledPublish++ }
                } catch (_: CancellationException) {
                    cancelledCaught = true
                }
                assertTrue(cancelledCaught)
                assertEquals(0, cancelledPublish)

                val (afterWorkouts, workoutsTicket) = timeline.load(DaySource.WORKOUTS)
                timeline = afterWorkouts
                var securityPublish = 0
                val securityResult =
                    loadHealthDay(
                        gate = gate,
                        readHealth = { _, _ -> throw SecurityException("revoked in platform") },
                        ticket = workoutsTicket,
                    ) { _, _, _ -> securityPublish++ }
                assertFalse(securityResult)
                assertEquals(0, securityPublish)
                assertEquals(SourceAccess.REVOKED, consent.status(JournalSource.HEALTH_WORKOUTS).access)
                assertEquals(SourceAccess.READY, consent.status(JournalSource.HEALTH_STEPS).access)
            } finally {
                consent.close()
            }
        }

    @Test
    fun staleTicketCannotOverwriteNewerDayGeneration() =
        runBlocking {
            val date = LocalDate.parse("2026-10-21")
            val zone = ZoneId.of("UTC")
            var timeline = DayTimeline.open(date, zone)
            val (afterFirst, firstTicket) = timeline.load(DaySource.STEPS)
            timeline = afterFirst
            val (afterSecond, secondTicket) = timeline.load(DaySource.STEPS)
            timeline = afterSecond

            timeline = timeline.finish(firstTicket, DaySourceState.Ready(DaySourceValue.Steps(111L)))
            assertEquals(DaySourceState.Loading, timeline.sourceState(DaySource.STEPS))

            timeline = timeline.finish(secondTicket, DaySourceState.Ready(DaySourceValue.Steps(999L)))
            assertEquals(DaySourceState.Ready(DaySourceValue.Steps(999L)), timeline.sourceState(DaySource.STEPS))
        }
}
