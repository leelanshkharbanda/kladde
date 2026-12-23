package com.kladde.app.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

class HealthSavedWakeTest {
    @Test
    fun awakeTimeAcrossTheRepeatedHourIsExcludedByInstantAndTheWakeDateOwnsTheNight() {
        val zone = ZoneId.of("America/New_York")
        val day = HealthDayWindow(LocalDate.parse("2026-11-01"), zone)
        val previous = HealthDayWindow(day.date.minusDays(1), zone)
        val next = HealthDayWindow(day.date.plusDays(1), zone)
        val sleepTime = interval("2026-11-01T03:30:00Z", "2026-11-01T07:30:00Z")
        val awakeTime = interval("2026-11-01T05:45:00Z", "2026-11-01T06:15:00Z")
        val samples =
            listOf(
                SleepRecord(
                    "synthetic",
                    sleepTime,
                    listOf(
                        SleepStage(sleepTime, SleepKind.ASLEEP),
                        SleepStage(awakeTime, SleepKind.AWAKE),
                    ),
                ),
            )

        assertEquals(previous.date, sleepTime.start.atZone(zone).toLocalDate())
        assertEquals(day.date, sleepTime.end.atZone(zone).toLocalDate())
        assertEquals(LocalTime.of(1, 45), awakeTime.start.atZone(zone).toLocalTime())
        assertEquals(LocalTime.of(1, 15), awakeTime.end.atZone(zone).toLocalTime())
        val summary = samples.sleepFor(day).single()
        assertEquals(Duration.ofHours(4), summary.time.duration)
        assertEquals(
            Duration.ofMinutes(30),
            summary.stages
                .single { it.kind == SleepKind.AWAKE }
                .time.duration,
        )
        assertEquals(Duration.ofMinutes(210), summary.recordedAsleep)
        assertEquals(Duration.ofMinutes(210), summary.totalAsleep)
        assertEquals(Duration.ZERO, summary.unknownDuration)
        assertEquals(sleepTime.end, summary.wakeTime)
        assertTrue(samples.sleepFor(previous).isEmpty())
        assertTrue(samples.sleepFor(next).isEmpty())
    }

    private fun interval(
        start: String,
        end: String,
    ): HealthInterval = HealthInterval(Instant.parse(start), Instant.parse(end))
}
