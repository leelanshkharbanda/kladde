package com.kladde.app.day

import com.kladde.app.database.EntryEntity
import com.kladde.app.database.FeedAttachmentCounts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

class DayContractTest {
    private val date = LocalDate.parse("2026-10-21")
    private val zone = ZoneId.of("America/New_York")
    private val sameInstant = Instant.parse("2026-10-21T13:00:00Z")

    @Test
    fun attachmentProjectionOnlyKeepsExactSavedDayAndMatchingEntryIds() {
        val day = DayTimeline.open(date, zone)
        val photo = FeedAttachmentCounts("photo", 1, 0, 0)
        val voice = FeedAttachmentCounts("voice", 0, 2, 0)
        val journal =
            DayJournal.fromSaved(
                day.request,
                DaySavedEntries(
                    rows =
                        listOf(
                            entry("photo", date),
                            entry("voice", date),
                            entry("plain", date),
                            entry("wrong-day", date.minusDays(1)),
                        ),
                    mentions = emptyMap(),
                    ownedPhotoCount = 1,
                    attachments =
                        mapOf(
                            "photo" to photo,
                            "voice" to voice,
                            "plain" to FeedAttachmentCounts("wrong-id", 2, 0, 0),
                            "wrong-day" to FeedAttachmentCounts("wrong-day", 1, 0, 0),
                            "draft" to FeedAttachmentCounts("draft", 1, 1, 0),
                        ),
                ),
            )
        assertEquals(mapOf("photo" to photo, "voice" to voice), journal.attachments)
        assertEquals(1, journal.ownedPhotoCount)
    }

    @Test
    fun equalInstantsUseStableNamespacedKeysAndSavedMoodMinutes() {
        val day = DayTimeline.open(date, zone)
        val journal =
            DayJournal.fromSaved(
                day.request,
                DaySavedEntries(
                    rows = listOf(entry("b", date, mood = null), entry("a", date, mood = 4), entry("wrong", date.minusDays(1))),
                    mentions =
                        mapOf(
                            "a" to
                                listOf(
                                    DayMention("a", "p", 0, 5, "east", "Nila", "picked-portrait"),
                                    DayMention("a", "p", 6, 11, "east", "Nila", "picked-portrait"),
                                ),
                            "b" to listOf(DayMention("b", "q", 0, 5, "west", "Nila")),
                            "wrong" to listOf(DayMention("wrong", "outside", 0, 5, "not-present", null)),
                        ),
                    ownedPhotoCount = 1,
                ),
            )
        val photo1 = DaySourceRow(DaySourceId(DaySource.LIBRARY_PHOTOS, "volume-a", "a"), DayEventTime.At(sameInstant))
        val photo2 = photo1.copy(id = photo1.id.copy(namespace = "volume-b"))
        val event =
            DaySourceRow(
                DaySourceId(DaySource.CALENDAR, "calendar-a", "event-13:00Z"),
                DayEventTime.Span(sameInstant, sameInstant.plusSeconds(60)),
            )
        val state =
            day
                .updateJournal(journal)
                .reply(DaySource.LIBRARY_PHOTOS, DaySourceState.Ready(DaySourceValue.Rows(listOf(photo2, photo1, photo1))))
                .reply(DaySource.CALENDAR, DaySourceState.Ready(DaySourceValue.Rows(listOf(event))))

        assertEquals(listOf("p", "q"), journal.people.map { it.id })
        assertEquals(listOf("picked-portrait", null), journal.people.map { it.avatarId })
        assertEquals(2, journal.rows.size)
        assertEquals(1, journal.ownedPhotoCount)
        assertEquals(listOf(Triple("a", 1_110, 4)), journal.moodRows.map { Triple(it.id, it.minute, it.mood) })
        assertEquals("Asia/Kolkata", journal.moodRows.single().zoneId)
        assertEquals(19_800, journal.moodRows.single().offsetSec)
        assertEquals(
            listOf(
                DayRowId.Journal("a"),
                DayRowId.Journal("b"),
                DayRowId.External(photo1.id),
                DayRowId.External(photo2.id),
                DayRowId.External(event.id),
            ),
            state.timed().map(DayRow::id),
        )
    }

    @Test
    fun dstUsesTwoLocalMidnightsAndAllDayCalendarUsesItsSourceDate() {
        val springDate = LocalDate.parse("2026-03-08")
        val spring = DayWindow(springDate, zone)
        val fall = DayWindow(LocalDate.parse("2026-11-01"), zone)
        assertEquals(23, Duration.between(spring.start, spring.endExclusive).toHours().toInt())
        assertEquals(25, Duration.between(fall.start, fall.endExclusive).toHours().toInt())
        assertTrue(spring.contains(spring.start))
        assertFalse(spring.contains(spring.endExclusive))
        assertFalse(spring.overlaps(spring.start.minusSeconds(30), spring.start))
        assertFalse(spring.overlaps(spring.endExclusive, spring.endExclusive.plusSeconds(30)))
        assertFalse(spring.overlaps(spring.start.plusSeconds(30), spring.start.plusSeconds(30)))

        val spanning =
            DaySourceRow(
                DaySourceId(DaySource.VISITS, "device", "visit"),
                DayEventTime.Span(
                    spring.start.minusSeconds(30),
                    spring.start.plusSeconds(30),
                ),
            )
        val holiday =
            DaySourceRow(
                DaySourceId(DaySource.CALENDAR, "import", "holiday-instance"),
                DayEventTime.Dates(springDate, springDate.plusDays(1)),
            )
        val past =
            holiday.copy(
                id = holiday.id.copy(item = "past"),
                time = DayEventTime.Dates(springDate.minusDays(1), springDate),
            )
        val state =
            DayTimeline
                .open(springDate, zone)
                .reply(DaySource.CALENDAR, DaySourceState.Ready(DaySourceValue.Rows(listOf(past, holiday))))
                .reply(DaySource.VISITS, DaySourceState.Ready(DaySourceValue.Rows(listOf(spanning))))

        assertEquals(listOf(holiday), state.allDay())
        assertEquals(listOf(DayRow.External(spanning, spring.start)), state.timed())
    }

    @Test
    fun reversedDateNavigationAndRevocationRejectOldRepliesWithoutHidingJournal() {
        val day = DayTimeline.open(date, zone)
        val (loading, stale) = day.load(DaySource.CALENDAR)
        assertEquals(DaySourceState.Loading, loading.sourceState(DaySource.CALENDAR))
        val back = loading.select(date.minusDays(1), zone).select(date, zone)
        val journal = DayJournal.fromSaved(back.request, DaySavedEntries(listOf(entry("kept", date)), emptyMap(), 0))
        val withLocal = back.updateJournal(journal)
        val staleData = DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
        assertEquals(withLocal, withLocal.finish(stale, staleData))
        val (anotherOwner, _) = DayTimeline.open(date, zone).load(DaySource.CALENDAR)
        assertEquals(anotherOwner, anotherOwner.finish(stale, DaySourceState.Empty))

        val (newLoading, current) = withLocal.load(DaySource.CALENDAR)
        val denied = newLoading.deny(DaySource.CALENDAR)
        assertEquals(DaySourceState.Denied, denied.finish(current, DaySourceState.Empty).sourceState(DaySource.CALENDAR))
        val state =
            denied
                .reply(DaySource.LIBRARY_PHOTOS, DaySourceState.Ready(DaySourceValue.Rows(emptyList())))
                .reply(DaySource.WEATHER, DaySourceState.Unavailable(DaySourceState.Reason.FAILED))
                .reply(DaySource.STEPS, DaySourceState.Ready(DaySourceValue.Steps(0)))
                .reply(DaySource.SLEEP, DaySourceState.Ready(DaySourceValue.Steps(5)))
        assertEquals(DaySourceState.Empty, state.sourceState(DaySource.LIBRARY_PHOTOS))
        assertEquals(DaySourceState.Unavailable(DaySourceState.Reason.FAILED), state.sourceState(DaySource.WEATHER))
        assertEquals(DaySourceState.Ready(DaySourceValue.Steps(0)), state.sourceState(DaySource.STEPS))
        assertEquals(DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE), state.sourceState(DaySource.SLEEP))
        assertEquals(DaySourceState.Disabled, state.sourceState(DaySource.WORKOUTS))
        assertEquals(listOf(DayRowId.Journal("kept")), state.timed().map(DayRow::id))
    }

    @Test
    fun localSnapshotRefreshRemovesMovedAndDeletedRowsAndKeepsEmptyDateKnown() {
        val date = LocalDate.parse("2025-04-11")
        val day = DayTimeline.open(date, ZoneOffset.UTC)
        val posted =
            DayJournal.fromSaved(
                day.request,
                DaySavedEntries(listOf(entry("move", date), entry("delete", date)), emptyMap(), 0),
            )
        val populated = day.updateJournal(posted)
        assertEquals(listOf(DayRowId.Journal("delete"), DayRowId.Journal("move")), populated.timed().map(DayRow::id))
        val refreshed = DayJournal.fromSaved(day.request, DaySavedEntries(listOf(entry("move", date.plusDays(1))), emptyMap(), 0))
        val empty = populated.updateJournal(refreshed)
        assertEquals(emptyList<DayRow>(), empty.timed())
        assertEquals(0, empty.journal?.rows?.size)
        assertEquals(emptyList<EntryEntity>(), empty.journal?.moodRows)
        val selected = empty.select(date.plusDays(1), ZoneOffset.UTC)
        assertNull(selected.updateJournal(refreshed).journal)
    }

    private fun DayTimeline.reply(
        source: DaySource,
        result: DaySourceState.Complete,
    ): DayTimeline {
        val (loading, ticket) = load(source)
        return loading.finish(ticket, result)
    }

    private fun entry(
        id: String,
        savedDay: LocalDate,
        mood: Int? = 4,
    ) = EntryEntity(
        id,
        "synthetic",
        sameInstant.toEpochMilli(),
        "Asia/Kolkata",
        19_800,
        savedDay.toString(),
        1_110,
        mood = mood,
        createdMs = 1,
        updatedMs = 1,
    )
}
