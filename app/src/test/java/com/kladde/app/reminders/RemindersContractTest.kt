package com.kladde.app.reminders

import com.kladde.app.database.DaySourceDao
import com.kladde.app.database.ReminderEntity
import com.kladde.app.database.VisitEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class RemindersContractTest {
    // Recovered from e5e6e15 (adapted to com.kladde.app.reminders package).
    @Test
    fun secondOccurrenceOfRepeatedHourDoesNotScheduleThatLocalDateAgain() {
        val zone = ZoneId.of("Europe/Berlin")
        val target = 2 * 60 + 30
        val sunday = 1 shl 6

        fun next(now: String) =
            ReminderSchedulerLogic
                .nextTriggerInstant(
                    Instant.parse(now).atZone(zone),
                    target,
                    sunday,
                )?.toInstant()

        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), next("2026-10-24T23:59:00Z"))
        val followingSunday = Instant.parse("2026-11-01T01:30:00Z")
        assertEquals(followingSunday, next("2026-10-25T00:31:00Z"))
        assertEquals(followingSunday, next("2026-10-25T01:29:00Z"))
    }

    @Test
    fun skippedHourAdvancesToNextValidInstant() {
        val zone = ZoneId.of("Europe/Berlin")
        // Europe/Berlin springs forward on 2026-03-29 from 02:00 CET (+01:00) to 03:00 CEST (+02:00).
        val target = 2 * 60 + 30
        val sunday = 1 shl 6
        val now = Instant.parse("2026-03-29T00:30:00Z").atZone(zone)

        val next = ReminderSchedulerLogic.nextTriggerInstant(now, target, sunday)
        assertNotNull(next)
        assertEquals(Instant.parse("2026-03-29T01:00:00Z"), next!!.toInstant())
        assertEquals(3, next.hour)
        assertEquals(0, next.minute)
    }

    @Test
    fun validationRejectsEmptyWeekdaysAndOutOfRangeMinutes() {
        assertFalse(ReminderRules.isValidWeekdays(0))
        assertFalse(ReminderRules.isValidWeekdays(0x80))
        assertTrue(ReminderRules.isValidWeekdays(0x7F))
        assertFalse(ReminderRules.isValidMinute(-1))
        assertFalse(ReminderRules.isValidMinute(1440))
        assertTrue(ReminderRules.isValidMinute(0))
        assertTrue(ReminderRules.isValidMinute(1439))
        assertNull(
            ReminderSchedulerLogic.nextTriggerInstant(
                Instant.parse("2026-10-24T12:00:00Z").atZone(ZoneId.of("UTC")),
                8 * 60,
                0,
            ),
        )
    }

    @Test
    fun twoSchedulesStayDistinctAndEditingReplacesOnlyOneRevision() =
        runBlocking {
            val dao = FakeDaySourceDao()
            var syncedPrevious = emptyList<ReminderSchedule>()
            var syncedCurrent = emptyList<ReminderSchedule>()
            var counter = 0
            val repo =
                ReminderRepository(
                    dao = dao,
                    onSynced = { prev, curr ->
                        syncedPrevious = prev
                        syncedCurrent = curr
                    },
                    nowMs = { 1000L },
                    newId = { "rem-${++counter}" },
                )

            val morning = repo.save(id = null, minute = 8 * 60, weekdays = 0b0011111, enabled = true)
            val evening = repo.save(id = null, minute = 21 * 60, weekdays = 0b1111111, enabled = true)

            assertNotEquals(morning.id, evening.id)
            assertEquals(1, morning.revision)
            assertEquals(1, evening.revision)

            val editedMorning =
                repo.save(
                    id = morning.id,
                    minute = 9 * 60,
                    weekdays = 0b0011111,
                    enabled = true,
                )

            assertEquals(morning.id, editedMorning.id)
            assertEquals(2, editedMorning.revision)
            assertEquals(9 * 60, editedMorning.minute)

            // Evening reminder stayed completely unchanged.
            val reloadedEvening = repo.getAllReminders().first { it.id == evening.id }
            assertEquals(evening, reloadedEvening)

            // Stale trigger for old revision is rejected; new revision and evening trigger are accepted.
            assertFalse(ReminderRules.shouldFire(editedMorning, morning.id, revision = 1))
            assertTrue(ReminderRules.shouldFire(editedMorning, morning.id, revision = 2))
            assertTrue(ReminderRules.shouldFire(reloadedEvening, evening.id, revision = 1))
            assertEquals(2, syncedPrevious.size)
            assertEquals(2, syncedCurrent.size)
        }

    @Test
    fun aTriggerWaitingForInlineAdmissionCannotDeliverOrCancelTheNewerRevision() =
        runBlocking {
            val old = ReminderSchedule("old", 480, 0x7F, true, 1, 1L, 1L)
            val edited = old.copy(minute = 540, revision = 2)
            for (
            (after, allowed) in listOf(
                old to true,
                edited to true,
                old.copy(enabled = false) to true,
                null to true,
                old to false,
            )
            ) {
                var current: ReminderSchedule? = old
                var canNotify = true
                val started = CompletableDeferred<Unit>()
                val admission = CompletableDeferred<Unit>()
                val posted = mutableListOf<ReminderSchedule>()
                val pending = mutableSetOf(edited.id to edited.revision)
                val delivery =
                    launch {
                        assertTrue(ReminderRules.shouldFire(current, old.id, old.revision))
                        started.complete(Unit)
                        admission.await()
                        deliverCurrentReminder(old.id, old.revision, { current }, { canNotify }) {
                            posted += it
                            pending.add(it.id to it.revision)
                        }
                    }
                started.await()
                current = after
                canNotify = allowed
                admission.complete(Unit)
                delivery.join()
                val expected = listOf(old).filter { after == old && allowed }
                assertEquals(expected, posted)
                assertEquals(setOf(edited.id to edited.revision) + expected.map { it.id to it.revision }, pending)
            }
        }

    @Test
    fun disablingReminderBlocksTriggerAndMirrorRoundTripsWithoutContent() {
        val active = ReminderSchedule("id-1", 7 * 60 + 15, 0b0000001, enabled = true, revision = 3, createdMs = 1L, updatedMs = 2L)
        val disabled = active.copy(enabled = false, revision = 4)

        assertFalse(ReminderRules.shouldFire(disabled, disabled.id, disabled.revision))

        val encoded = ReminderMirrorCodec.encode(listOf(active, disabled))
        assertFalse(encoded.contains("entry"))
        assertFalse(encoded.contains("body"))

        val decoded = ReminderMirrorCodec.decode(encoded)
        assertEquals(2, decoded.size)
        assertEquals(active.id, decoded[0].id)
        assertEquals(active.minute, decoded[0].minute)
        assertEquals(active.weekdays, decoded[0].weekdays)
        assertEquals(active.enabled, decoded[0].enabled)
        assertEquals(active.revision, decoded[0].revision)
        assertFalse(decoded[1].enabled)
    }

    @Test
    fun timezoneChangeRecomputesNextOccurrenceInNewZone() {
        val target = 8 * 60
        val everyday = ReminderRules.ALL_WEEKDAYS
        val instant = Instant.parse("2026-10-24T05:00:00Z")

        val tokyo =
            ReminderSchedulerLogic.nextTriggerInstant(
                instant.atZone(ZoneId.of("Asia/Tokyo")),
                target,
                everyday,
            )
        val newYork =
            ReminderSchedulerLogic.nextTriggerInstant(
                instant.atZone(ZoneId.of("America/New_York")),
                target,
                everyday,
            )
        assertNotNull(tokyo)
        assertNotNull(newYork)
        assertEquals(8, tokyo!!.hour)
        assertEquals(8, newYork!!.hour)
        assertNotEquals(tokyo.toInstant(), newYork.toInstant())
        // 05:00Z is 14:00 JST so next 08:00 JST is Oct 25; 05:00Z is 01:00 EDT so next 08:00 EDT is Oct 24.
        assertEquals("2026-10-25", tokyo.toLocalDate().toString())
        assertEquals("2026-10-24", newYork.toLocalDate().toString())
    }

    @Test
    fun deleteAndReenableIsolateAffectedScheduleAndBumpRevision() =
        runBlocking {
            val dao = FakeDaySourceDao()
            var counter = 0
            val repo =
                ReminderRepository(
                    dao = dao,
                    nowMs = { 1000L },
                    newId = { "rem-${++counter}" },
                )

            val first = repo.save(id = null, minute = 7 * 60, weekdays = ReminderRules.ALL_WEEKDAYS, enabled = true)
            val second = repo.save(id = null, minute = 22 * 60, weekdays = 0b0011111, enabled = true)

            val disabled = repo.setEnabled(first.id, enabled = false)
            assertNotNull(disabled)
            assertFalse(disabled!!.enabled)
            assertEquals(2, disabled.revision)
            assertFalse(ReminderRules.shouldFire(disabled, first.id, revision = 1))
            assertFalse(ReminderRules.shouldFire(disabled, first.id, revision = 2))

            val reenabled = repo.setEnabled(first.id, enabled = true)
            assertNotNull(reenabled)
            assertTrue(reenabled!!.enabled)
            assertEquals(3, reenabled.revision)
            assertTrue(ReminderRules.shouldFire(reenabled, first.id, revision = 3))

            // Deleting first leaves second intact.
            val deleted = repo.delete(first.id)
            assertEquals(first.id, deleted?.id)
            assertEquals(listOf(second), repo.getAllReminders())
            assertNull(repo.delete("missing-id"))
        }

    @Test
    fun inlineCaptureIsBackedByCanonicalInbox() {
        assertTrue(ReminderRules.INLINE_CAPTURE_AVAILABLE)
    }

    private class FakeDaySourceDao : DaySourceDao {
        private val reminders = MutableStateFlow<List<ReminderEntity>>(emptyList())

        override suspend fun upsertVisit(visit: VisitEntity) = Unit

        override suspend fun getVisitsOverlapping(
            startInclusiveMs: Long,
            endExclusiveMs: Long,
        ): List<VisitEntity> = emptyList()

        override fun observeAllVisits(): Flow<List<VisitEntity>> = MutableStateFlow(emptyList())

        override suspend fun getAllVisits(): List<VisitEntity> = emptyList()

        override suspend fun clearAllVisits() = Unit

        override suspend fun deleteVisitById(id: String) = Unit

        override suspend fun upsertReminder(reminder: ReminderEntity) {
            reminders.value =
                (reminders.value.filterNot { it.id == reminder.id } + reminder)
                    .sortedWith(compareBy({ it.minute }, { it.id }))
        }

        override fun observeReminders(): Flow<List<ReminderEntity>> = reminders.map { it }

        override suspend fun getAllReminders(): List<ReminderEntity> = reminders.value

        override suspend fun deleteReminderById(id: String) {
            reminders.value = reminders.value.filterNot { it.id == id }
        }
    }
}
