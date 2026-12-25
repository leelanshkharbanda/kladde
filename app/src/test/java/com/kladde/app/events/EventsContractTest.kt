package com.kladde.app.events

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

class EventsContractTest {
    private val calendar = CalendarId(7)
    private val selection = CalendarSelection(setOf(calendar))
    private val date = LocalDate.parse("2026-10-21")

    @Test
    fun allDayUsesUtcCivilDateInBothOffsetsAndHalfOpenQuerySpansBothWindows() {
        val holiday = row(11, "2026-10-21T00:00:00Z", "2026-10-22T00:00:00Z", allDay = true)
        for (zone in listOf(ZoneId.of("Pacific/Kiritimati"), ZoneId.of("America/Los_Angeles"))) {
            val window = CalendarDayWindow(date, zone)
            val included = calendarOccurrences(window, selection, listOf(holiday)).single()
            assertEquals(CalendarOccurrenceTime.Dates(date, date.plusDays(1)), included.time)
            assertEquals(
                emptyList<CalendarOccurrence>(),
                calendarOccurrences(CalendarDayWindow(date.minusDays(1), zone), selection, listOf(holiday)),
            )
            assertEquals(
                emptyList<CalendarOccurrence>(),
                calendarOccurrences(CalendarDayWindow(date.plusDays(1), zone), selection, listOf(holiday)),
            )
            val range = CalendarRange.forDay(window)
            assertTrue(range.start <= window.start && range.endExclusive >= window.endExclusive)
            assertTrue(
                range.start <= Instant.ofEpochMilli(holiday.beginMs) &&
                    range.endExclusive >= Instant.ofEpochMilli(holiday.endMs),
            )
        }
    }

    @Test
    fun repeatingOvernightIsOncePerIntersectingDateAndMidnightEndOrCancellationDoesNotLeak() {
        val overnight = row(11, "2026-10-21T22:00:00Z", "2026-10-22T02:00:00Z")
        val repeats = row(11, "2026-10-22T22:00:00Z", "2026-10-23T02:00:00Z")
        val ends = row(12, "2026-10-21T22:00:00Z", "2026-10-22T00:00:00Z")
        val otherCalendar = overnight.copy(calendarId = CalendarId(8), title = "out of scope")
        val canceled = row(13, "2026-10-21T22:00:00Z", "2026-10-22T02:00:00Z")
        val items = listOf(overnight, overnight, repeats, ends, otherCalendar, canceled, canceled.copy(canceled = true))
        val first = calendarOccurrences(CalendarDayWindow(date, ZoneOffset.UTC), selection, items)
        val next = calendarOccurrences(CalendarDayWindow(date.plusDays(1), ZoneOffset.UTC), selection, items)
        assertEquals(listOf(11L, 12L), first.map { it.id.eventId })
        assertEquals(listOf(overnight.beginMs, repeats.beginMs), next.map { it.id.occurrenceStartMs })
        assertEquals(first.first().stableKey, next.first().stableKey)
        assertEquals(2, next.map { it.stableKey }.toSet().size)
    }

    @Test
    fun editExceptionKeepsRecurringIdentityAndOpenRequeriesOnlyTheChosenOccurrence() =
        runBlocking {
            val root = row(11, "2026-10-21T10:00:00Z", "2026-10-21T11:00:00Z")
            val moved =
                row(22, "2026-10-21T17:00:00Z", "2026-10-21T18:00:00Z")
                    .copy(originalEventId = 11, originalStartMs = root.beginMs)
            val provider = SyntheticProvider(listOf(root, moved))
            openGate(setOf(JournalSource.CALENDAR)) { SourceAccess.READY }.use { gate ->
                val controller = CalendarController(gate, provider)
                val window = CalendarDayWindow(date, ZoneOffset.UTC)
                var results: CalendarResult<List<CalendarOccurrence>>? = null
                controller.load(window, selection) { key, value ->
                    assertEquals(window, key)
                    results = value
                }
                val occurrence = (results as CalendarResult.Available<List<CalendarOccurrence>>).value.single()
                assertEquals(CalendarOccurrenceId(calendar, 11, root.beginMs), occurrence.id)
                var opened: CalendarResult<CalendarViewRequest?>? = null
                controller.open(window, selection, occurrence.id) { _, value -> opened = value }
                assertEquals(CalendarResult.Available(CalendarViewRequest(22, moved.beginMs, moved.endMs)), opened)
                assertEquals(occurrence.id, provider.lastOccurrence)
                assertEquals(setOf(calendar), provider.lastSelected)

                provider.rows = emptyList()
                controller.open(window, selection, occurrence.id) { _, value -> opened = value }
                assertEquals(CalendarResult.Available<CalendarViewRequest?>(null), opened)
                controller.load(window, selection) { _, value -> results = value }
                assertEquals(CalendarResult.Available(emptyList<CalendarOccurrence>()), results)

                provider.rows = null
                controller.load(window, selection) { _, value -> results = value }
                assertEquals(CalendarResult.Unavailable, results)
            }
        }

    @Test
    fun readsRequireConsentAndExplicitSelectionAndRevocationNeverPublishesLateRows() =
        runBlocking {
            val window = CalendarDayWindow(date, ZoneOffset.UTC)
            val provider = SyntheticProvider(listOf(row(11, "2026-10-21T10:00:00Z", "2026-10-21T11:00:00Z")))
            var access = SourceAccess.READY
            openGate(emptySet()) { access }.use { gate ->
                val controller = CalendarController(gate, provider)
                val results = mutableListOf<CalendarResult<List<CalendarOccurrence>>>()
                controller.load(window, selection) { _, value -> results += value }
                assertEquals(listOf(CalendarResult.Disabled), results)
                assertEquals(0, provider.reads)
                gate.setEnabled(JournalSource.CALENDAR, true)
                controller.load(window, CalendarSelection(emptySet())) { _, value -> results += value }
                assertEquals(CalendarResult.Available(emptyList<CalendarOccurrence>()), results.last())
                assertEquals(0, provider.reads)
                var cleared = 0
                controller.onInvalidated { cleared++ }.use {
                    val started = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    provider.waitFor = {
                        withContext(NonCancellable) {
                            started.complete(Unit)
                            release.await()
                        }
                    }
                    val late = async { controller.load(window, selection) { _, value -> results += value } }
                    started.await()
                    access = SourceAccess.UNAVAILABLE
                    gate.refresh()
                    release.complete(Unit)
                    late.await()
                    assertEquals(1, cleared)
                    assertEquals(CalendarResult.Revoked, results.last())
                    assertTrue(results.all { it !is CalendarResult.Available || it.value.isEmpty() })
                }
            }
        }

    @Test
    fun oldReadCannotReplaceANewerReadyResultWithUnavailabilityAfterRefresh() =
        runBlocking {
            val window = CalendarDayWindow(date, ZoneOffset.UTC)
            val old = row(11, "2026-10-21T10:00:00Z", "2026-10-21T11:00:00Z")
            val fresh = row(12, "2026-10-21T12:00:00Z", "2026-10-21T13:00:00Z")
            val provider = SyntheticProvider(listOf(old))
            val source = JournalSource.CALENDAR
            openGate(setOf(source)) { SourceAccess.READY }.use { gate ->
                val controller = CalendarController(gate, provider)
                val results = mutableListOf<CalendarResult<List<CalendarOccurrence>>>()
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                provider.waitFor = {
                    withContext(NonCancellable) {
                        started.complete(Unit)
                        release.await()
                    }
                }
                val overtaken = async { controller.load(window, selection) { _, value -> results += value } }
                started.await()
                try {
                    val change = checkNotNull(gate.beginAccessChange(source))
                    assertTrue(gate.finishAccessChange(change))
                    assertEquals(SourceAccess.READY, gate.status(source).access)
                    provider.rows = listOf(fresh)
                    provider.waitFor = {}
                    controller.load(window, selection) { _, value -> results += value }
                } finally {
                    release.complete(Unit)
                }
                overtaken.await()
                assertEquals("superseded read must not emit", 1, results.size)
                val retained = results.single() as CalendarResult.Available
                assertEquals(listOf(12L), retained.value.map { it.id.eventId })
            }
        }

    @Test
    fun formatOccurrenceTimeHandlesAllDayAndLocalTimes() {
        val window = CalendarDayWindow(date, ZoneId.of("America/Los_Angeles"))
        val allDay = CalendarOccurrenceTime.Dates(date, date.plusDays(1))
        assertEquals("All day", formatOccurrenceTime(allDay, window, is24Hour = true, allDayLabel = "All day"))

        val span =
            CalendarOccurrenceTime.Span(
                Instant.parse("2026-10-21T16:30:00Z"),
                Instant.parse("2026-10-21T17:45:00Z"),
            )
        assertEquals(
            "09:30 – 10:45",
            formatOccurrenceTime(span, window, is24Hour = true, allDayLabel = "All day", locale = Locale.US),
        )
        assertEquals(
            "9:30 AM – 10:45 AM",
            formatOccurrenceTime(span, window, is24Hour = false, allDayLabel = "All day", locale = Locale.US),
        )
    }

    private suspend fun openGate(
        initial: Set<JournalSource>,
        checkAccess: (JournalSource) -> SourceAccess,
    ): SourceConsentGate {
        val store =
            object : SourceConsentStore {
                private val enabled = initial.toMutableSet()

                override suspend fun enabled(): Set<JournalSource> = enabled.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) this.enabled.add(source) else this.enabled.remove(source)
                }
            }
        return SourceConsentGate.open(store, checkAccess).also { it.setForeground(true) }
    }

    private fun row(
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
        "fixture",
        false,
    )

    private class SyntheticProvider(
        var rows: List<CalendarInstance>?,
    ) : CalendarProvider {
        var reads = 0
        var lastOccurrence: CalendarOccurrenceId? = null
        var lastSelected = emptySet<CalendarId>()
        var waitFor: suspend () -> Unit = {}

        override suspend fun visibleCalendars() = listOf(VisibleCalendar(CalendarId(7), "Fixture"))

        override suspend fun instances(
            range: CalendarRange,
            selected: Set<CalendarId>,
            occurrence: CalendarOccurrenceId?,
        ): List<CalendarInstance>? {
            reads++
            lastSelected = selected
            lastOccurrence = occurrence
            waitFor()
            return rows
        }
    }
}
