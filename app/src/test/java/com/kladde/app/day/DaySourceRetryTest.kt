package com.kladde.app.day

import com.kladde.app.database.EntryEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class DaySourceRetryTest {
    @Test
    fun olderCompletionForSameDayAndSourceCannotReplaceAPendingOrReadyRetry() {
        val date = LocalDate.parse("2026-10-21")
        val time = Instant.parse("2026-10-21T13:00:00Z")
        val day = DayTimeline.open(date, ZoneOffset.UTC)
        val entry =
            EntryEntity(
                "shared",
                "Synthetic post",
                time.toEpochMilli(),
                "UTC",
                0,
                date.toString(),
                780,
                createdMs = 1,
                updatedMs = 1,
            )
        val journal = DayJournal.fromSaved(day.request, DaySavedEntries(listOf(entry), emptyMap(), 0))
        val oldEvent =
            DaySourceRow(
                DaySourceId(DaySource.CALENDAR, "synthetic", "stale"),
                DayEventTime.Span(time, time.plusSeconds(60)),
            )
        val newEvent = oldEvent.copy(id = oldEvent.id.copy(item = "shared"))
        val photo =
            DaySourceRow(
                DaySourceId(DaySource.LIBRARY_PHOTOS, "synthetic", "shared"),
                DayEventTime.At(time),
            )

        val (initialCalendar, oldTicket) = day.updateJournal(journal).load(DaySource.CALENDAR)
        val (bothLoading, photoTicket) = initialCalendar.load(DaySource.LIBRARY_PHOTOS)
        val (restartedCalendar, freshTicket) = bothLoading.load(DaySource.CALENDAR)
        val photoReady = restartedCalendar.finish(photoTicket, rows(photo))
        val stillWaiting = photoReady.finish(oldTicket, rows(oldEvent))

        assertEquals(photoReady, stillWaiting)
        assertEquals(DaySourceState.Loading, stillWaiting.sourceState(DaySource.CALENDAR))
        assertEquals(rows(photo), stillWaiting.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(listOf(DayRowId.Journal("shared"), DayRowId.External(photo.id)), stillWaiting.timed().map(DayRow::id))

        val complete = stillWaiting.finish(freshTicket, rows(newEvent))
        assertEquals(rows(newEvent), complete.sourceState(DaySource.CALENDAR))
        assertEquals(
            listOf(DayRowId.Journal("shared"), DayRowId.External(photo.id), DayRowId.External(newEvent.id)),
            complete.timed().map(DayRow::id),
        )
        assertEquals(complete, complete.finish(oldTicket, rows(oldEvent)))
        assertEquals(journal, complete.journal)
    }

    private fun rows(row: DaySourceRow): DaySourceState.Ready = DaySourceState.Ready(DaySourceValue.Rows(listOf(row)))
}
