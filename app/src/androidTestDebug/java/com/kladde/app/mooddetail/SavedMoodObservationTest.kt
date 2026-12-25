package com.kladde.app.mooddetail

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.MoodPeriod
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.moods.MoodJournalDatabase
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class SavedMoodObservationTest {
    @Test
    fun observingDaysCountsOnlyPublishedMoodsAndRefreshesAfterEditingAndDeleting() =
        runBlocking {
            MoodJournalDatabase(ApplicationProvider.getApplicationContext()).use { fixture ->
                val database = fixture.reopen()
                val entries = EntriesRepository(database)
                val moods = MoodRepository(database.moodDao())
                val morning = publish(entries, at(day, "08:00"), 2)
                val lastMorning = publish(entries, at(day, "11:59"), 3)
                val noon = publish(entries, at(day, "12:00"), 5)
                val note = publish(entries, at(day, "18:00"), null, "No recorded mood")
                val draft = checkNotNull(entries.begin(DraftSlot.New, at(day, "18:01")))
                checkNotNull(entries.autosave(draft.stamp.id, draft.stamp.revision + 1, draft.payload.copy(mood = 1)))

                val updates = Channel<Map<LocalDate, DailyMood>>(Channel.UNLIMITED)
                val observer = launch { moods.observeRange(day, followingDay).collect { updates.send(it) } }
                try {
                    val before = withTimeout(8_000) { updates.receive() }.getValue(day)
                    assertEquals(4, before.postCount)
                    assertEquals(listOf(morning, lastMorning, noon), before.samples.map { it.entryId })
                    assertEquals(listOf(3, 5, null), scores(before))
                    assertEquals(3, before.daily.score)

                    val edit = checkNotNull(entries.begin(DraftSlot.Edit(noon), at(day, "12:00")))
                    val savedEdit =
                        checkNotNull(
                            entries.autosave(
                                edit.stamp.id,
                                edit.stamp.revision + 1,
                                edit.payload.copy(moment = at(followingDay, "18:00")),
                            ),
                        )
                    assertEquals(noon, (entries.publish(savedEdit.stamp) as PublishResult.Published).entryId)
                    val afterMove = withTimeout(8_000) { updates.receive() }
                    assertEquals(3, afterMove.getValue(day).postCount)
                    assertEquals(listOf(3, null, null), scores(afterMove.getValue(day)))
                    val moved = afterMove.getValue(followingDay)
                    assertEquals(listOf(null, null, 5), scores(moved))
                    assertEquals(noon, moved.samples.single().entryId)
                    assertEquals(1080, moved.samples.single().minute)

                    val impact = checkNotNull(entries.deletionImpact(noon))
                    assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(impact))
                    val afterDelete = withTimeout(8_000) { updates.receive() }
                    assertEquals(setOf(day), afterDelete.keys)
                    assertEquals(listOf(morning, lastMorning), afterDelete.getValue(day).samples.map { it.entryId })
                    assertEquals(3, afterDelete.getValue(day).daily.score)
                    assertEquals("No recorded mood", entries.getEntry(note)?.body)
                    assertNull(entries.getEntry(noon))
                    assertEquals(1, entries.recover(DraftSlot.New)?.payload?.mood)
                } finally {
                    observer.cancelAndJoin()
                    updates.close()
                }
            }
        }

    private fun scores(mood: DailyMood) = MoodPeriod.entries.map { mood.periods.getValue(it).score }

    private suspend fun publish(
        entries: EntriesRepository,
        moment: EntryMoment,
        mood: Int?,
        body: String = "",
    ): String {
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val saved =
            checkNotNull(
                entries.autosave(draft.stamp.id, draft.stamp.revision + 1, draft.payload.copy(body = body, mood = mood)),
            )
        return (entries.publish(saved.stamp) as PublishResult.Published).entryId
    }

    private fun at(
        date: LocalDate,
        time: String,
    ) = checkNotNull(EntryMoment.fromLocal(date, LocalTime.parse(time), ZoneId.of("Asia/Kolkata")))

    private val day = LocalDate.parse("2026-10-21")
    private val followingDay = day.plusDays(1)
}
