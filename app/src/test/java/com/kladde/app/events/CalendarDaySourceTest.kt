package com.kladde.app.events

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DayRow
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class CalendarDaySourceTest {
    private val calendar = CalendarId(7)
    private val selected = CalendarSelection(setOf(calendar))
    private val date = LocalDate.of(2026, 10, 21)

    @Test
    fun occurrenceRoundTripsToDaySourceRowIncludingAllDayAndPreEpochIds() {
        val allDay =
            CalendarOccurrence(
                id = CalendarOccurrenceId(calendar, 15, -86_400_000L),
                time = CalendarOccurrenceTime.Dates(date, date.plusDays(1)),
                title = "  ",
            )
        val allDayRow = allDay.toDaySourceRow()
        assertEquals(DaySource.CALENDAR, allDayRow.id.source)
        assertEquals(DayEventTime.Dates(date, date.plusDays(1)), allDayRow.time)
        assertNull(allDayRow.label)
        assertEquals(allDay.id, allDayRow.toCalendarOccurrenceId())

        val timed =
            CalendarOccurrence(
                id = CalendarOccurrenceId(calendar, 23, Instant.parse("2026-10-21T22:00:00Z").toEpochMilli()),
                time =
                    CalendarOccurrenceTime.Span(
                        Instant.parse("2026-10-21T22:00:00Z"),
                        Instant.parse("2026-10-22T02:00:00Z"),
                    ),
                title = "Overnight sync",
            )
        val timedRow = timed.toDaySourceRow()
        assertEquals("Overnight sync", timedRow.label)
        assertEquals(timed.id, timedRow.toCalendarOccurrenceId())

        val nonCalendar =
            DaySourceRow(
                id = DaySourceId(DaySource.WORKOUTS, "7", "23:100"),
                time = DayEventTime.Span(Instant.EPOCH, Instant.ofEpochMilli(1000)),
            )
        assertNull(nonCalendar.toCalendarOccurrenceId())
    }

    @Test
    fun loadCalendarDayPopulatesTimelineRespectsConsentAndClearsOnRevoke() =
        runBlocking {
            val overnight = instance(11, "2026-10-21T22:00:00Z", "2026-10-22T02:00:00Z", title = "Overnight")
            val allDay = instance(12, "2026-10-21T00:00:00Z", "2026-10-22T00:00:00Z", allDay = true, title = "Holiday")
            val canceled = instance(13, "2026-10-21T09:00:00Z", "2026-10-21T10:00:00Z", canceled = true, title = "Canceled")
            val endsAtMidnight = instance(14, "2026-10-21T23:00:00Z", "2026-10-22T00:00:00Z", title = "Ends")
            val provider =
                FakeCalendarProvider(
                    calendars = listOf(VisibleCalendar(calendar, "Primary")),
                    instances = listOf(overnight, allDay, canceled, endsAtMidnight),
                )
            val initial = DayTimeline.open(date, ZoneOffset.UTC)
            val timeline = MutableStateFlow(initial)

            openGate(emptySet()) { SourceAccess.READY }.use { consent ->
                val gate = DaySourceGate(consent)
                val (loadingDisabled, disabledTicket) = initial.load(DaySource.CALENDAR)
                timeline.value = loadingDisabled
                assertFalse(
                    loadCalendarDay(gate, provider, disabledTicket, selected) { req, state ->
                        timeline.update { it.finish(req, state) }
                    },
                )
                assertEquals(0, provider.calendarReads)
                assertEquals(0, provider.instanceReads)

                assertTrue(consent.setEnabled(JournalSource.CALENDAR, true))
                val (loadingReady, readyTicket) = initial.load(DaySource.CALENDAR)
                timeline.value = loadingReady
                assertTrue(
                    loadCalendarDay(gate, provider, readyTicket, selected) { req, state ->
                        timeline.update { it.finish(req, state) }
                    },
                )
                assertEquals(1, timeline.value.allDay().size)
                assertEquals(listOf("Overnight", "Ends"), timeline.value.timed().map { (it as DayRow.External).source.label })

                // Verify next day omits midnight-ending event and keeps overnight event.
                val nextDay = DayTimeline.open(date.plusDays(1), ZoneOffset.UTC)
                val (nextLoading, nextTicket) = nextDay.load(DaySource.CALENDAR)
                val nextTimeline = MutableStateFlow(nextLoading)
                assertTrue(
                    loadCalendarDay(gate, provider, nextTicket, selected) { req, state ->
                        nextTimeline.update { it.finish(req, state) }
                    },
                )
                assertTrue(nextTimeline.value.allDay().isEmpty())
                assertEquals(listOf("Overnight"), nextTimeline.value.timed().map { (it as DayRow.External).source.label })

                // Verify revocation cancels late reads and clears timeline via invalidation handle.
                gate
                    .onInvalidate(DaySource.CALENDAR) {
                        timeline.update { it.disable(DaySource.CALENDAR) }
                    }.use {
                        val started = CompletableDeferred<Unit>()
                        val release = CompletableDeferred<Unit>()
                        provider.waitFor = {
                            withContext(NonCancellable) {
                                started.complete(Unit)
                                release.await()
                            }
                        }
                        val (lateLoading, lateTicket) = timeline.value.load(DaySource.CALENDAR)
                        timeline.value = lateLoading
                        val job =
                            async {
                                loadCalendarDay(gate, provider, lateTicket, selected) { req, state ->
                                    timeline.update { it.finish(req, state) }
                                }
                            }
                        started.await()
                        assertTrue(consent.setEnabled(JournalSource.CALENDAR, false))
                        release.complete(Unit)
                        assertFalse(job.await())
                        assertEquals(DaySourceState.Disabled, timeline.value.sourceState(DaySource.CALENDAR))
                        assertTrue(timeline.value.allDay().isEmpty())
                        assertTrue(timeline.value.timed().isEmpty())
                    }
            }
        }

    @Test
    fun loadCalendarDayHandlesEmptyCalendarsProviderFailureAndWrongSource() =
        runBlocking {
            val initial = DayTimeline.open(date, ZoneOffset.UTC)
            val provider = FakeCalendarProvider(calendars = emptyList(), instances = emptyList())
            assertEquals(DaySourceState.Empty, CalendarDaySourceProvider(provider, selected).read(initial.load(DaySource.CALENDAR).second))
            assertEquals(0, provider.instanceReads)

            provider.calendars = null
            assertEquals(
                DaySourceState.Unavailable(DaySourceState.Reason.FAILED),
                CalendarDaySourceProvider(provider, selected).read(initial.load(DaySource.CALENDAR).second),
            )

            provider.calendars = listOf(VisibleCalendar(calendar, "Primary"))
            provider.instances = null
            assertEquals(
                DaySourceState.Unavailable(DaySourceState.Reason.FAILED),
                CalendarDaySourceProvider(provider, selected).read(initial.load(DaySource.CALENDAR).second),
            )

            assertEquals(
                DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE),
                CalendarDaySourceProvider(provider, selected).read(initial.load(DaySource.STEPS).second),
            )
        }

    @Test
    fun openCalendarOccurrenceRequeriesAndGuardsDisappearingHiddenOrRevokedEvents() =
        runBlocking {
            val root = instance(11, "2026-10-21T10:00:00Z", "2026-10-21T11:00:00Z", title = "Standup")
            val moved =
                root.copy(
                    eventId = 22,
                    beginMs = Instant.parse("2026-10-21T15:00:00Z").toEpochMilli(),
                    endMs = Instant.parse("2026-10-21T16:00:00Z").toEpochMilli(),
                    originalEventId = 11,
                    originalStartMs = root.beginMs,
                )
            val provider =
                FakeCalendarProvider(
                    calendars = listOf(VisibleCalendar(calendar, "Primary")),
                    instances = listOf(root, moved),
                )
            val day = DayTimeline.open(date, ZoneOffset.UTC).request
            val row =
                CalendarOccurrence(
                    root.id,
                    CalendarOccurrenceTime.Span(
                        Instant.ofEpochMilli(root.beginMs),
                        Instant.ofEpochMilli(root.endMs),
                    ),
                    root.title,
                ).toDaySourceRow()

            var access = SourceAccess.READY
            openGate(setOf(JournalSource.CALENDAR)) { access }.use { consent ->
                val controller = CalendarController(consent, provider)
                var result: CalendarResult<CalendarViewRequest?>? = null
                openCalendarOccurrence(controller, day, row, selected) { result = it }
                assertEquals(CalendarResult.Available(CalendarViewRequest(22, moved.beginMs, moved.endMs)), result)

                // Disappearing occurrence returns null.
                provider.instances = emptyList()
                openCalendarOccurrence(controller, day, row, selected) { result = it }
                assertEquals(CalendarResult.Available<CalendarViewRequest?>(null), result)

                // Hidden calendar skips instance query and returns null.
                val beforeHidden = provider.instanceReads
                provider.calendars = emptyList()
                openCalendarOccurrence(controller, day, row, selected) { result = it }
                assertEquals(CalendarResult.Available<CalendarViewRequest?>(null), result)
                assertEquals(beforeHidden, provider.instanceReads)

                // Revoked consent reports Revoked.
                access = SourceAccess.UNAVAILABLE
                consent.refresh()
                openCalendarOccurrence(controller, day, row, selected) { result = it }
                assertEquals(CalendarResult.Revoked, result)
            }
        }

    @Test
    fun loadCalendarDaySecurityExceptionDeniesWithoutPublishingRows() =
        runBlocking {
            val provider =
                FakeCalendarProvider(
                    calendars = listOf(VisibleCalendar(calendar, "Primary")),
                    instances = emptyList(),
                )
            provider.throwSecurityOnInstances = true
            val initial = DayTimeline.open(date, ZoneOffset.UTC)
            val (loading, ticket) = initial.load(DaySource.CALENDAR)
            val timeline = MutableStateFlow(loading)

            openGate(setOf(JournalSource.CALENDAR)) { SourceAccess.READY }.use { consent ->
                val gate = DaySourceGate(consent)
                assertFalse(
                    loadCalendarDay(gate, provider, ticket, selected) { req, state ->
                        timeline.update { it.finish(req, state) }
                    },
                )
                assertEquals(SourceAccess.REVOKED, consent.status(JournalSource.CALENDAR).access)
                assertTrue((timeline.value.sourceState(DaySource.CALENDAR) as? DaySourceState.Ready) == null)
            }
        }

    @Test
    fun loadCalendarDayHandlesDstSpringForwardFallBackAndUtcAllDayOffsets() =
        runBlocking {
            val la = java.time.ZoneId.of("America/Los_Angeles")
            val kolkata = java.time.ZoneId.of("Asia/Kolkata")

            // 2026-03-08 is a 23-hour spring-forward DST day in America/Los_Angeles.
            val springDay = LocalDate.of(2026, 3, 8)
            val springAllDay = instance(31, "2026-03-08T00:00:00Z", "2026-03-09T00:00:00Z", allDay = true, title = "Spring All Day")
            val springTimed = instance(32, "2026-03-08T10:30:00Z", "2026-03-08T11:30:00Z", title = "Post-Spring-Forward")
            val springProvider =
                FakeCalendarProvider(
                    calendars = listOf(VisibleCalendar(calendar, "Primary")),
                    instances = listOf(springAllDay, springTimed),
                )
            // 2026-11-01 is a 25-hour fall-back DST day in America/Los_Angeles.
            val fallDay = LocalDate.of(2026, 11, 1)
            // 23:00-00:00 PST (midnight end)
            val fallLate = instance(33, "2026-11-02T07:00:00Z", "2026-11-02T08:00:00Z", title = "Late PST")
            val fallSecondAm = instance(34, "2026-11-01T09:15:00Z", "2026-11-01T09:45:00Z", title = "Repeated Hour")
            val fallProvider =
                FakeCalendarProvider(
                    calendars = listOf(VisibleCalendar(calendar, "Primary")),
                    instances = listOf(fallLate, fallSecondAm),
                )

            openGate(setOf(JournalSource.CALENDAR)) { SourceAccess.READY }.use { consent ->
                val gate = DaySourceGate(consent)

                // Positive offset (+05:30) and negative offset (-08:00/-07:00) both keep UTC all-day on 2026-03-08.
                for (zone in listOf(la, kolkata)) {
                    val tl = MutableStateFlow(DayTimeline.open(springDay, zone))
                    val (loading, ticket) = tl.value.load(DaySource.CALENDAR)
                    tl.value = loading
                    assertTrue(
                        loadCalendarDay(gate, springProvider, ticket, selected) { req, state ->
                            tl.update { it.finish(req, state) }
                        },
                    )
                    assertEquals(listOf("Spring All Day"), tl.value.allDay().map { it.label })
                }

                // Fall-back day includes repeated-hour and midnight-ending event; next day omits midnight-ending event.
                val fallTl = MutableStateFlow(DayTimeline.open(fallDay, la))
                val (fallLoading, fallTicket) = fallTl.value.load(DaySource.CALENDAR)
                fallTl.value = fallLoading
                assertTrue(
                    loadCalendarDay(gate, fallProvider, fallTicket, selected) { req, state ->
                        fallTl.update { it.finish(req, state) }
                    },
                )
                assertEquals(listOf("Repeated Hour", "Late PST"), fallTl.value.timed().map { (it as DayRow.External).source.label })

                val afterFallTl = MutableStateFlow(DayTimeline.open(fallDay.plusDays(1), la))
                val (afterLoading, afterTicket) = afterFallTl.value.load(DaySource.CALENDAR)
                afterFallTl.value = afterLoading
                assertTrue(
                    loadCalendarDay(gate, fallProvider, afterTicket, selected) { req, state ->
                        afterFallTl.update { it.finish(req, state) }
                    },
                )
                assertTrue(afterFallTl.value.timed().isEmpty())
            }
        }

    @Test
    fun noSelectionDoesNoWorkAndOnlyChosenVisibleCalendarsEnterDayOrOpen() =
        runBlocking {
            val unselected = CalendarId(8)
            val hidden = CalendarId(9)
            val allowedEvent = instance(21, "2026-10-21T10:00:00Z", "2026-10-21T11:00:00Z", title = "Chosen")
            val other = allowedEvent.copy(calendarId = unselected, eventId = 22, title = "Unselected")
            val invisible = allowedEvent.copy(calendarId = hidden, eventId = 23, title = "Hidden")
            val provider =
                FakeCalendarProvider(
                    listOf(VisibleCalendar(calendar, "Chosen"), VisibleCalendar(unselected, "Unselected")),
                    listOf(allowedEvent, other, invisible),
                )
            val initial = DayTimeline.open(date, ZoneOffset.UTC)
            val ticket = initial.load(DaySource.CALENDAR).second
            val none = parseCalendarSelections(null)
            assertEquals(DaySourceState.Empty, CalendarDaySourceProvider(provider, none).read(ticket))
            assertEquals(0, provider.calendarReads)
            assertEquals(0, provider.instanceReads)

            val subset = parseCalendarSelections("7,9")
            val state = CalendarDaySourceProvider(provider, subset).read(ticket)
            val visible = ((state as DaySourceState.Ready).value as DaySourceValue.Rows).rows
            assertEquals(listOf(allowedEvent.id), visible.map { it.toCalendarOccurrenceId() })
            assertEquals(setOf(calendar), provider.lastSelection)

            val unselectedRow =
                CalendarOccurrence(
                    other.id,
                    CalendarOccurrenceTime.Span(
                        Instant.ofEpochMilli(other.beginMs),
                        Instant.ofEpochMilli(other.endMs),
                    ),
                    other.title,
                ).toDaySourceRow()
            openGate(setOf(JournalSource.CALENDAR)) { SourceAccess.READY }.use { consent ->
                val reads = provider.calendarReads to provider.instanceReads
                var opened: CalendarResult<CalendarViewRequest?>? = null
                openCalendarOccurrence(CalendarController(consent, provider), initial.request, unselectedRow, subset) { opened = it }
                assertEquals(CalendarResult.Available<CalendarViewRequest?>(null), opened)
                assertEquals(reads, provider.calendarReads to provider.instanceReads)
            }
        }

    @Test
    fun changingSelectionRetiresAReadAlreadyWaitingInTheOldCalendar() =
        runBlocking {
            val second = CalendarId(8)
            val event = instance(71, "2026-10-21T11:00:00Z", "2026-10-21T12:00:00Z")
            val nextEvent = event.copy(calendarId = second, eventId = 72)
            val provider =
                FakeCalendarProvider(
                    listOf(VisibleCalendar(calendar, "First"), VisibleCalendar(second, "Second")),
                    listOf(event, nextEvent),
                )
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            openGate(setOf(JournalSource.CALENDAR)) { SourceAccess.READY }.use { consent ->
                val saved = mutableListOf<CalendarSelection>()
                val choices = CalendarSelections(selected, { saved += it }) { consent.invalidate(JournalSource.CALENDAR) }
                val gate = DaySourceGate(consent)
                val timeline = DayTimelineLanes(DayTimeline.open(date, ZoneOffset.UTC))
                gate.onInvalidate(DaySource.CALENDAR) { timeline.disable(DaySource.CALENDAR) }.use {
                    provider.waitFor = {
                        if (provider.instanceReads == 1) {
                            withContext(NonCancellable) {
                                started.complete(Unit)
                                release.await()
                            }
                        }
                    }
                    val old = timeline.load(DaySource.CALENDAR)
                    val read =
                        async {
                            loadCalendarDay(gate, provider, old, selected) { req, result ->
                                timeline.publish(req, result)
                            }
                        }
                    started.await()
                    val replacement = CalendarSelection(setOf(second))
                    try {
                        assertTrue(choices.replace(replacement) { true })
                        assertEquals(listOf(replacement), saved)
                        assertEquals(DaySourceState.Disabled, timeline.timeline.value.sourceState(DaySource.CALENDAR))
                    } finally {
                        release.complete(Unit)
                    }
                    assertFalse(read.await())
                    assertTrue(
                        timeline.timeline.value
                            .timed()
                            .isEmpty(),
                    )
                    provider.waitFor = {}
                    val next = timeline.load(DaySource.CALENDAR)
                    assertTrue(
                        loadCalendarDay(gate, provider, next, choices.selected.value) { req, result ->
                            timeline.publish(req, result)
                        },
                    )
                    val row =
                        timeline.timeline.value
                            .timed()
                            .single() as DayRow.External
                    assertEquals(nextEvent.id, row.source.toCalendarOccurrenceId())
                }
            }
        }

    @Test
    fun missingOrMalformedPortableSelectionDefaultsToNone() {
        assertEquals(CalendarSelection(emptySet()), parseCalendarSelections(null))
        assertEquals(CalendarSelection(emptySet()), parseCalendarSelections("7,-8"))
        assertEquals(CalendarSelection(emptySet()), parseCalendarSelections("7,not-an-id"))
        assertEquals(CalendarSelection(setOf(CalendarId(7), CalendarId(8))), parseCalendarSelections("8,7,7"))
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

    private fun instance(
        eventId: Long,
        start: String,
        end: String,
        allDay: Boolean = false,
        canceled: Boolean = false,
        title: String? = null,
    ) = CalendarInstance(
        calendarId = calendar,
        eventId = eventId,
        beginMs = Instant.parse(start).toEpochMilli(),
        endMs = Instant.parse(end).toEpochMilli(),
        allDay = allDay,
        title = title,
        canceled = canceled,
    )

    private class FakeCalendarProvider(
        var calendars: List<VisibleCalendar>?,
        var instances: List<CalendarInstance>?,
    ) : CalendarProvider {
        var calendarReads = 0
        var instanceReads = 0
        var lastSelection = emptySet<CalendarId>()
        var throwSecurityOnInstances = false
        var waitFor: suspend () -> Unit = {}

        override suspend fun visibleCalendars(): List<VisibleCalendar>? {
            calendarReads++
            waitFor()
            return calendars
        }

        override suspend fun instances(
            range: CalendarRange,
            selected: Set<CalendarId>,
            occurrence: CalendarOccurrenceId?,
        ): List<CalendarInstance>? {
            instanceReads++
            lastSelection = selected
            waitFor()
            if (throwSecurityOnInstances) throw SecurityException("READ_CALENDAR revoked")
            return instances
        }
    }
}
