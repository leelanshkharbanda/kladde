package com.kladde.app.events

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class CalendarDayBoundaryTest {
    private val calendar = CalendarId(7)
    private val zone = ZoneId.of("America/Los_Angeles")
    private val date = LocalDate.of(2026, 11, 1)

    @Test
    fun repeatedLocalHourKeepsBothOccurrencesAndAllDayUsesTheProviderDates() {
        val early = instance(11, "2026-11-01T08:30:00Z", "2026-11-01T08:50:00Z")
        val late = instance(11, "2026-11-01T09:30:00Z", "2026-11-01T09:50:00Z")
        val midnight = instance(12, "2026-11-02T07:20:00Z", "2026-11-02T08:00:00Z")
        val nextDay = instance(13, "2026-11-02T08:00:00Z", "2026-11-02T08:20:00Z")
        val allDay = instance(20, "2026-11-01T00:00:00Z", "2026-11-03T00:00:00Z", allDay = true)
        val hidden = early.copy(calendarId = CalendarId(8))
        val instances = listOf(late, midnight, allDay, early, late, nextDay, hidden)
        val selection = CalendarSelection(setOf(calendar))
        val today = CalendarDayWindow(date, zone)
        val events = calendarOccurrences(today, selection, instances)

        assertEquals(
            CalendarRange(Instant.parse("2026-11-01T00:00:00Z"), Instant.parse("2026-11-02T08:00:00Z")),
            CalendarRange.forDay(today),
        )
        assertEquals(listOf(allDay.id, early.id, late.id, midnight.id), events.map(CalendarOccurrence::id))
        assertEquals(CalendarOccurrenceTime.Dates(date, date.plusDays(2)), events.first().time)
        assertEquals(
            CalendarViewRequest(11, late.beginMs, late.endMs),
            calendarView(today, selection, instances, late.id),
        )
        val tomorrow = calendarOccurrences(CalendarDayWindow(date.plusDays(1), zone), selection, instances)
        assertEquals(
            listOf(allDay.id),
            tomorrow.filter { it.time is CalendarOccurrenceTime.Dates }.map(CalendarOccurrence::id),
        )
        assertEquals(
            listOf(nextDay.id),
            tomorrow.filter { it.time is CalendarOccurrenceTime.Span }.map(CalendarOccurrence::id),
        )
        for (outside in listOf(date.minusDays(1), date.plusDays(2))) {
            assertEquals(
                emptyList<CalendarOccurrence>(),
                calendarOccurrences(CalendarDayWindow(outside, zone), selection, instances),
            )
        }
    }

    private fun instance(
        id: Long,
        start: String,
        end: String,
        allDay: Boolean = false,
    ) = CalendarInstance(
        calendar,
        id,
        Instant.parse(start).toEpochMilli(),
        Instant.parse(end).toEpochMilli(),
        allDay,
        null,
        false,
    )
}
