package com.kladde.app.health

import android.health.connect.TimeInstantRangeFilter
import android.health.connect.datatypes.ExerciseSessionRecord
import android.health.connect.datatypes.SleepSessionRecord
import android.health.connect.datatypes.SleepSessionRecord.StageType
import android.health.connect.datatypes.StepsRecord
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HealthConnectRequestTest {
    @Test
    fun nativeRequestsUseOneAllOriginsAggregateAndExplicitInstantBoundsWithoutAnyProviderCall() {
        val window = HealthDayWindow(LocalDate.of(2024, 11, 3), ZoneId.of("America/New_York"))
        val interval = HealthInterval(window.start, window.endExclusive)
        val steps = stepsRequest(interval)
        assertEquals(setOf(StepsRecord.STEPS_COUNT_TOTAL), steps.aggregationTypes)
        assertEquals(0, steps.dataOriginsFilters.size)
        val time = steps.timeRangeFilter as TimeInstantRangeFilter
        assertEquals(interval.start, time.startTime)
        assertEquals(interval.end, time.endTime)
        assertEquals(25L, Duration.between(time.startTime, time.endTime).toHours())
        assertEquals(-1L, intervalRequest(SleepSessionRecord::class.java, interval, -1).pageToken)
        assertEquals(982L, intervalRequest(ExerciseSessionRecord::class.java, interval, 982).pageToken)
    }

    @Test
    fun nativeStageTypesPreserveUnknownAndRecognizeAllExplicitAwakeStates() {
        assertEquals(SleepKind.UNKNOWN, sleepKind(StageType.STAGE_TYPE_UNKNOWN))
        assertEquals(SleepKind.AWAKE, sleepKind(StageType.STAGE_TYPE_AWAKE))
        assertEquals(SleepKind.AWAKE, sleepKind(StageType.STAGE_TYPE_AWAKE_IN_BED))
        assertEquals(SleepKind.AWAKE, sleepKind(StageType.STAGE_TYPE_AWAKE_OUT_OF_BED))
        assertEquals(SleepKind.LIGHT, sleepKind(StageType.STAGE_TYPE_SLEEPING_LIGHT))
        assertEquals(SleepKind.DEEP, sleepKind(StageType.STAGE_TYPE_SLEEPING_DEEP))
        assertEquals(SleepKind.REM, sleepKind(StageType.STAGE_TYPE_SLEEPING_REM))
    }
}
