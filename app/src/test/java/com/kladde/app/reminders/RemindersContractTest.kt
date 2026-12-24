package com.kladde.app.reminders

import com.kladde.app.database.DaySourceDao
import com.kladde.app.database.ReminderEntity
import com.kladde.app.database.VisitEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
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
            var syncedCurrent = emptyList<ReminderSchedule>()
            var counter = 0
            val repo =
                ReminderRepository(
                    dao = dao,
                    onSynced = { syncedCurrent = it },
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
            assertEquals(listOf(editedMorning, evening), syncedCurrent.sortedBy { it.minute })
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
        val keys = Json.parseToJsonElement(encoded).jsonArray.map { it.jsonObject.keys }
        assertEquals(List(2) { setOf("id", "minute", "weekdays", "enabled", "revision") }, keys)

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

    @Test(timeout = 5_000)
    fun leavingAfterRoomCommitsAnEditStillSchedulesTheNewTime() =
        runBlocking {
            val reminders = InterruptedReminders()
            val edited = launch { reminders.repository.save("target", 540, 0x7F, enabled = true) }
            reminders.committed.await()
            edited.cancel()
            reminders.release.complete(Unit)
            edited.join()

            assertEquals(
                540,
                reminders.rows
                    .getAllReminders()
                    .first { it.id == "target" }
                    .minute,
            )
            assertEquals(listOf(1260), reminders.deliver("target" to 1, "unrelated" to 1))
            assertEquals(listOf(540, 1260), reminders.deliver("target" to 2, "unrelated" to 1))
        }

    @Test(timeout = 5_000)
    fun leavingAfterRoomCommitsADisableDoesNotDeliverTheOldReminder() =
        runBlocking {
            val reminders = InterruptedReminders()
            val disabled = launch { reminders.repository.setEnabled("target", enabled = false) }
            reminders.committed.await()
            disabled.cancel()
            reminders.release.complete(Unit)
            disabled.join()

            assertEquals(
                0,
                reminders.rows
                    .getAllReminders()
                    .first { it.id == "target" }
                    .enabled,
            )
            assertEquals(listOf(1260), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1))
        }

    @Test(timeout = 5_000)
    fun leavingAfterRoomCommitsADeleteDoesNotDeliverTheOldReminder() =
        runBlocking {
            val reminders = InterruptedReminders()
            val deleted = launch { reminders.repository.delete("target") }
            reminders.committed.await()
            deleted.cancel()
            reminders.release.complete(Unit)
            deleted.join()

            assertEquals(listOf("unrelated"), reminders.rows.getAllReminders().map { it.id })
            assertEquals(listOf(1260), reminders.deliver("target" to 1, "unrelated" to 1))
        }

    @Test(timeout = 5_000)
    fun leavingBeforeReadingTheSchedulePreservesAnExistingReminder() =
        runBlocking {
            val reminders = InterruptedReminders(pauseRead = true)
            val pending = launch { reminders.repository.save("target", 540, 0x7F, enabled = true) }
            reminders.readStarted.await()
            pending.cancelAndJoin()

            assertEquals(
                480,
                reminders.rows
                    .getAllReminders()
                    .first { it.id == "target" }
                    .minute,
            )
            assertEquals(listOf(480, 1260), reminders.deliver("target" to 1, "unrelated" to 1))
        }

    @Test
    fun aFailedWriteLeavesTheOldReminderAndItsUnrelatedNeighborActive() =
        runBlocking {
            val reminders = InterruptedReminders(failWrite = true)
            assertTrue(runCatching { reminders.repository.save("target", 540, 0x7F, enabled = true) }.isFailure)
            assertEquals(listOf(480, 1260), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1))
        }

    @Test(timeout = 5_000)
    fun editsAfterReturningToSettingsRetainBothCommittedSchedules() =
        runBlocking {
            val reminders = InterruptedReminders()
            val first = launch { reminders.repository.save("target", 540, 0x7F, enabled = true) }
            reminders.committed.await()
            first.cancel()
            val second = launch { reminders.repository.save("unrelated", 1320, 0x7F, enabled = true) }
            yield()
            reminders.release.complete(Unit)
            first.join()
            second.join()

            assertEquals(listOf(540, 1320), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1, "unrelated" to 2))
        }

    @Test
    fun openingTheVaultRepairsOnlyAnOutdatedReminder() =
        runBlocking {
            val reminders = InterruptedReminders()
            reminders.rows.upsertReminder(ReminderEntity("target", 540, 0x7F, 1, 2, 1L, 2L))
            assertEquals(listOf(480, 1260), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1))

            reminders.repository.syncCurrent()
            assertEquals(listOf(540, 1260), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1))
            assertEquals(1, reminders.mirrorWrites)
            assertEquals(listOf("target" to 1), reminders.cancelled)
            assertEquals(listOf("target" to 2), reminders.rescheduled)

            reminders.repository.syncCurrent()
            assertEquals(listOf(540, 1260), reminders.deliver("target" to 2, "unrelated" to 1))
            assertEquals(1, reminders.mirrorWrites)
            assertEquals(listOf("target" to 1), reminders.cancelled)
            assertEquals(listOf("target" to 2), reminders.rescheduled)
        }

    @Test
    fun reopeningWithMatchingSchedulesDoesNotRewriteOrRescheduleThem() =
        runBlocking {
            val reminders =
                InterruptedReminders(
                    initial =
                        listOf(
                            ReminderEntity("unrelated", 1260, 0x7F, 1, 1, 1L, 1L),
                            ReminderEntity("disabled", 720, 0x7F, 0, 2, 1L, 2L),
                            ReminderEntity("target", 480, 0x7F, 1, 1, 1L, 1L),
                        ),
                )
            reminders.rows.upsertReminder(ReminderEntity("target", 480, 0x7F, 1, 1, 3L, 4L))
            reminders.repository.syncCurrent()

            assertEquals(listOf(480, 1260), reminders.deliver("target" to 1, "disabled" to 2, "unrelated" to 1))
            assertEquals(0, reminders.mirrorWrites)
            assertEquals(emptyList<Pair<String, Int>>(), reminders.cancelled)
            assertEquals(emptyList<String>(), reminders.dismissed)
            assertEquals(emptyList<Pair<String, Int>>(), reminders.rescheduled)
        }

    @Test
    fun reopeningWithoutRemindersDoesNotWriteOrRescheduleAnything() =
        runBlocking {
            val reminders = InterruptedReminders(initial = emptyList())
            reminders.repository.syncCurrent()

            assertEquals(0, reminders.mirrorWrites)
            assertEquals(emptyList<Pair<String, Int>>(), reminders.cancelled)
            assertEquals(emptyList<Pair<String, Int>>(), reminders.rescheduled)
        }

    @Test(timeout = 5_000)
    fun cancellingReconciliationBeforeReadingKeepsPreviouslyScheduledReminders() =
        runBlocking {
            val reminders = InterruptedReminders(pauseRead = true)
            val repair = launch { reminders.repository.syncCurrent() }
            reminders.readStarted.await()
            repair.cancelAndJoin()

            assertTrue(repair.isCancelled)
            assertEquals(listOf(480, 1260), reminders.deliver("target" to 1, "unrelated" to 1))
            assertEquals(0, reminders.mirrorWrites)
            assertEquals(emptyList<Pair<String, Int>>(), reminders.rescheduled)
        }

    @Test
    fun openingTheVaultCancelsOnlyADeletedOrDisabledReminder() =
        runBlocking {
            for (remove in listOf(false, true)) {
                val reminders = InterruptedReminders()
                if (remove) {
                    reminders.rows.deleteReminderById("target")
                } else {
                    reminders.rows.upsertReminder(ReminderEntity("target", 480, 0x7F, 0, 2, 1L, 2L))
                }

                reminders.repository.syncCurrent()
                assertEquals(listOf(1260), reminders.deliver("target" to 1, "target" to 2, "unrelated" to 1))
                assertEquals(1, reminders.mirrorWrites)
                val cancelled = if (remove) listOf("target" to 1) else listOf("target" to 1, "target" to 2)
                assertEquals(cancelled, reminders.cancelled)
                assertEquals(listOf("target"), reminders.dismissed)
                assertEquals(emptyList<Pair<String, Int>>(), reminders.rescheduled)
            }
        }

    private class InterruptedReminders(
        pauseRead: Boolean = false,
        failWrite: Boolean = false,
        initial: List<ReminderEntity> =
            listOf(
                ReminderEntity("unrelated", 1260, 0x7F, 1, 1, 1L, 1L),
                ReminderEntity("target", 480, 0x7F, 1, 1, 1L, 1L),
            ),
    ) {
        val rows = FakeDaySourceDao(initial)
        var mirrorWrites = 0
            private set
        val cancelled = mutableListOf<Pair<String, Int>>()
        val dismissed = mutableListOf<String>()
        val rescheduled = mutableListOf<Pair<String, Int>>()
        val readStarted = CompletableDeferred<Unit>()
        val committed = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        private var mirror = ReminderMirrorCodec.encode(rows.observeReminders().value.map(ReminderRepository::toSchedule))
        val repository =
            ReminderRepository(
                dao =
                    object : DaySourceDao by rows {
                        override suspend fun getAllReminders(): List<ReminderEntity> {
                            if (pauseRead) {
                                readStarted.complete(Unit)
                                release.await()
                            }
                            return rows.getAllReminders()
                        }

                        override suspend fun upsertReminder(reminder: ReminderEntity) {
                            check(!failWrite) { "synthetic write failure" }
                            rows.upsertReminder(reminder)
                            committed.complete(Unit)
                            release.await()
                        }

                        override suspend fun deleteReminderById(id: String) {
                            rows.deleteReminderById(id)
                            committed.complete(Unit)
                            release.await()
                        }
                    },
                onSynced = { current ->
                    syncReminderProjection(
                        previous = ReminderMirrorCodec.decode(mirror),
                        current = current,
                        persist = {
                            mirror = ReminderMirrorCodec.encode(it)
                            mirrorWrites++
                        },
                        cancel = { cancelled += it.id to it.revision },
                        dismiss = { dismissed += it },
                        reschedule = {
                            if (it.enabled) {
                                rescheduled += it.id to it.revision
                            } else {
                                cancelled += it.id to it.revision
                            }
                        },
                    )
                },
            )

        fun deliver(vararg alarms: Pair<String, Int>): List<Int> =
            buildList {
                val reloaded = ReminderMirrorCodec.decode(mirror)
                for ((id, revision) in alarms) {
                    deliverCurrentReminder(id, revision, { reloaded.firstOrNull { it.id == id } }, { true }) {
                        add(it.minute)
                    }
                }
            }
    }

    @Test
    fun inlineCaptureIsBackedByCanonicalInbox() {
        assertTrue(ReminderRules.INLINE_CAPTURE_AVAILABLE)
    }

    private class FakeDaySourceDao(
        initial: List<ReminderEntity> = emptyList(),
    ) : DaySourceDao {
        private val reminders = MutableStateFlow(initial)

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

        override fun observeReminders() = reminders.asStateFlow()

        override suspend fun getAllReminders(): List<ReminderEntity> = reminders.value

        override suspend fun deleteReminderById(id: String) {
            reminders.value = reminders.value.filterNot { it.id == id }
        }
    }
}
