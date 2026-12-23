package com.kladde.app.day

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DayDatabaseTest {
    @Test
    fun dayObservationsFollowPublishedMoveAndDeleteAndNeverShowPrivateDraftsOrNotes() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session = VaultSession(generation, key)
            try {
                val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val day = LocalDate.parse("2026-10-21")
                val local = ZoneId.of("Asia/Kolkata")
                val moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T19:30:00Z"), local)
                val tomorrow = EntryMoment.fromInstant(Instant.parse("2026-10-21T19:30:00Z"), local)
                val request = DayTimeline.open(day, ZoneOffset.UTC).request
                val days = DayRepository(db, session)
                val p = UUID.randomUUID().toString()
                val q = UUID.randomUUID().toString()
                db.peopleDao().insertPerson(PersonEntity(p, "nilo", "nilo", "Nila", createdMs = 1, updatedMs = 1))
                db.peopleDao().insertPerson(PersonEntity(q, "other", "other", "Nila", createdMs = 1, updatedMs = 1))
                db.peopleDao().insertNote(PersonNoteEntity("fixture-note", p, null, "private note sentinel", 1, 1))
                val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                val populated =
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            1,
                            draft.payload.copy(
                                body = "@nilo @other",
                                mood = 4,
                                mentions =
                                    listOf(
                                        DraftMention(DraftIdentity.Existing(p), TextSpan(0, 5)),
                                        DraftMention(DraftIdentity.Existing(q), TextSpan(6, 12)),
                                    ),
                            ),
                        ),
                    )
                val events = Channel<DayJournal>(Channel.UNLIMITED)
                val job = launch { days.observe(request).collect { events.send(it) } }

                suspend fun next() = withTimeout(5_000) { events.receive() }
                try {
                    val blank = next()
                    assertEquals(emptyList<String>(), blank.rows.map { it.id })
                    assertEquals(emptyList<Int>(), blank.moodRows.mapNotNull { it.mood })
                    val posted = entries.publish(populated.stamp) as PublishResult.Published
                    val first = next()
                    assertEquals(listOf(posted.entryId), first.rows.map { it.id })
                    assertEquals(listOf(p, q), first.people.map { it.id })
                    assertEquals(day.toString(), first.rows.single().localDay)
                    assertEquals("Asia/Kolkata", first.rows.single().zoneId)
                    assertEquals(19_800, first.rows.single().offsetSec)
                    assertEquals(60, first.rows.single().minute)
                    assertEquals(listOf(4), first.moodRows.mapNotNull { it.mood })
                    assertEquals(
                        emptyList<String>(),
                        days
                            .observe(DayTimeline.open(day.minusDays(1), ZoneOffset.UTC).request)
                            .first()
                            .rows
                            .map { it.id },
                    )

                    val edit = checkNotNull(entries.begin(DraftSlot.Edit(posted.entryId)))
                    val moved = checkNotNull(entries.autosave(edit.stamp.id, 1, edit.payload.copy(moment = tomorrow)))
                    assertEquals(PublishResult.Published(posted.entryId, day.plusDays(1).toString()), entries.publish(moved.stamp))
                    assertEquals(emptyList<String>(), next().rows.map { it.id })
                    val otherDay = DayTimeline.open(day.plusDays(1), ZoneOffset.UTC).request
                    assertEquals(
                        listOf(posted.entryId),
                        days
                            .observe(otherDay)
                            .first()
                            .rows
                            .map { it.id },
                    )
                    val impact = checkNotNull(entries.deletionImpact(posted.entryId))
                    assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(impact))
                    assertEquals(
                        emptyList<String>(),
                        days
                            .observe(otherDay)
                            .first()
                            .rows
                            .map { it.id },
                    )
                } finally {
                    job.cancelAndJoin()
                }
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
                key.fill(0)
            }
        }
}
