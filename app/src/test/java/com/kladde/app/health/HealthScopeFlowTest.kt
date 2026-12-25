package com.kladde.app.health

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class HealthScopeFlowTest {
    @Test
    fun revokingOnlyWorkoutsCancelsItsFlowAndDoesNotRestartSteps() =
        runBlocking {
            val day = HealthDayWindow(LocalDate.parse("2026-10-21"), ZoneOffset.UTC)
            val grants = MutableStateFlow(HealthGrant(true, setOf(HealthKind.STEPS, HealthKind.WORKOUTS), false, 0))
            val stepsStarted = CompletableDeferred<Unit>()
            val workoutsStarted = CompletableDeferred<Unit>()
            val finishSteps = CompletableDeferred<Unit>()
            val finishWorkouts = CompletableDeferred<Unit>()
            var stepCalls = 0
            val gateway =
                object : HealthGateway {
                    override fun available() = true

                    override fun granted(kind: HealthKind) = true

                    override fun historyGranted() = false

                    override suspend fun steps(interval: HealthInterval): Long {
                        stepCalls++
                        stepsStarted.complete(Unit)
                        finishSteps.await()
                        return 19
                    }

                    override suspend fun sleep(
                        interval: HealthInterval,
                        ensureGranted: () -> Unit,
                    ): List<SleepRecord> = error("Sleep must not be requested")

                    override suspend fun workouts(
                        interval: HealthInterval,
                        ensureGranted: () -> Unit,
                    ): List<WorkoutRecord> =
                        withContext(NonCancellable) {
                            workoutsStarted.complete(Unit)
                            finishWorkouts.await()
                            listOf(WorkoutRecord("late", HealthInterval(day.start, day.start.plusSeconds(1)), 40))
                        }
                }
            val reader = HealthDayReader(gateway, { grants.value }, { Instant.parse("2026-10-22T12:00:00Z") })
            val steps = Channel<HealthResult>(Channel.UNLIMITED)
            val workouts = Channel<HealthResult>(Channel.UNLIMITED)
            val stepJob = launch { reader.observe(HealthKind.STEPS, day, grants).collect { steps.send(it) } }
            val workoutJob = launch { reader.observe(HealthKind.WORKOUTS, day, grants).collect { workouts.send(it) } }
            try {
                withTimeout(5_000) {
                    stepsStarted.await()
                    workoutsStarted.await()
                    assertEquals(HealthResult.Loading, steps.receive())
                    assertEquals(HealthResult.Loading, workouts.receive())
                    grants.value =
                        grants.value.copy(
                            enabled = setOf(HealthKind.STEPS),
                            kindEpochs = mapOf(HealthKind.WORKOUTS to 1),
                        )
                    finishWorkouts.complete(Unit)
                    assertEquals(HealthResult.Disabled, workouts.receive())
                    finishSteps.complete(Unit)
                    assertEquals(HealthResult.Ready(HealthValue.Steps(19)), steps.receive())
                    assertEquals(1, stepCalls)
                    assertFalse(workouts.tryReceive().getOrNull() is HealthResult.Ready)
                }
            } finally {
                finishSteps.complete(Unit)
                finishWorkouts.complete(Unit)
                stepJob.cancelAndJoin()
                workoutJob.cancelAndJoin()
            }
        }
}
