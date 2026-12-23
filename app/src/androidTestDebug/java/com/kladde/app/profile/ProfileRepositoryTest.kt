package com.kladde.app.profile

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.ProfileEntity
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProfileRepositoryTest {
    @Test
    fun storedDatesAndRelationCountsFollowEditDeletionAndBookmarksWithoutCountingDrafts() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            try {
                VaultSession(generation, key).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val profile = ProfileRepository(db)
                    val entries = EntriesRepository(db)
                    val march = YearMonth.of(2024, 3)
                    val today = LocalDate.of(2024, 3, 1)
                    assertEquals(ProfileOverview(null, ProfileTotals(0, 0, 0), 0), profile.observeOverview(today).first())
                    db.peopleDao().upsertProfile(ProfileEntity(name = "Journal owner", createdMs = 0, updatedMs = 0))

                    val instant = Instant.parse("2024-03-01T07:30:00Z")
                    val western = EntryMoment.fromInstant(instant, ZoneId.of("America/Los_Angeles"))
                    val eastern = EntryMoment.fromInstant(instant, ZoneId.of("Europe/Berlin"))
                    val feb = checkNotNull(entries.begin(DraftSlot.New, western))
                    val febReady = checkNotNull(entries.autosave(feb.stamp.id, 1, feb.payload.copy(body = "Leap night")))
                    val febId = (entries.publish(febReady.stamp) as PublishResult.Published).entryId
                    val marchDraft = checkNotNull(entries.begin(DraftSlot.New, eastern))
                    val marchReady =
                        checkNotNull(
                            entries.autosave(
                                marchDraft.stamp.id,
                                1,
                                marchDraft.payload.copy(
                                    body = "@ana @ana #tea #tea",
                                    mood = 4,
                                    mentions =
                                        listOf(
                                            DraftMention(DraftIdentity.Pending("ana"), TextSpan(0, 4)),
                                            DraftMention(DraftIdentity.Pending("ana"), TextSpan(5, 9)),
                                        ),
                                    tags = listOf(DraftTag(DraftIdentity.Pending("tea"), true, listOf(TextSpan(10, 14), TextSpan(15, 19)))),
                                ),
                            ),
                        )
                    val marchId = (entries.publish(marchReady.stamp) as PublishResult.Published).entryId
                    val reply = checkNotNull(entries.begin(DraftSlot.Reply(marchId), eastern))
                    val postedReply = checkNotNull(entries.autosave(reply.stamp.id, 1, reply.payload.copy(body = "One reply")))
                    val replyId = (entries.publish(postedReply.stamp) as PublishResult.Published).entryId
                    db.entryDao().setBookmark(replyId, 10, 10)
                    val unused = checkNotNull(entries.begin(DraftSlot.New, eastern))
                    checkNotNull(entries.autosave(unused.stamp.id, 1, unused.payload.copy(body = "Unpublished", mood = 5)))

                    assertEquals(ProfileOverview("Journal owner", ProfileTotals(3, 2, 1), 2), profile.observeOverview(today).first())
                    assertEquals(listOf(replyId), profile.observeBookmarks().first().map { it.id })
                    val stats = profile.observeMonth(march).first()
                    assertEquals(listOf(ProfileDayCount(today, 2)), stats.active)
                    assertEquals(listOf(4 to 1), stats.moods.map { it.rating to it.postCount })
                    assertEquals(listOf("ana" to 1), stats.people.map { it.handle to it.postCount })
                    assertEquals(listOf("tea" to 1), stats.tags.map { it.name to it.postCount })

                    val edit = checkNotNull(entries.begin(DraftSlot.Edit(marchId)))
                    val moved = EntryMoment.fromInstant(Instant.parse("2024-03-10T07:30:00Z"), ZoneOffset.UTC)
                    val edited = checkNotNull(entries.autosave(edit.stamp.id, 1, edit.payload.copy(moment = moved, mood = null)))
                    assertEquals(marchId, (entries.publish(edited.stamp) as PublishResult.Published).entryId)
                    assertEquals(
                        listOf(1, 1),
                        profile
                            .observeMonth(march)
                            .first()
                            .active
                            .map(ProfileDayCount::postCount),
                    )
                    assertEquals(0, profile.observeMonth(march).first().ratedPosts)

                    entries.deleteConfirmed(checkNotNull(entries.deletionImpact(replyId)))
                    assertEquals(ProfileOverview("Journal owner", ProfileTotals(2, 2, 0), 1), profile.observeOverview(today).first())
                    assertEquals(emptyList<String>(), profile.observeBookmarks().first().map { it.id })
                    entries.deleteConfirmed(checkNotNull(entries.deletionImpact(febId)))
                    assertEquals(ProfileOverview("Journal owner", ProfileTotals(1, 1, 0), 0), profile.observeOverview(today).first())

                    SettingsRepository(db).ensureOwnerProfile("Edited owner")
                    assertEquals(ProfileOverview("Edited owner", ProfileTotals(1, 1, 0), 0), profile.observeOverview(today).first())
                    assertEquals(
                        listOf("ana"),
                        profile
                            .observeMonth(march)
                            .first()
                            .people
                            .map { it.handle },
                    )
                }
            } finally {
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                context.noBackupFilesDir
                    .resolve("media")
                    .resolve(generation)
                    .deleteRecursively()
                key.fill(0)
            }
        }

    @Test
    fun profileReadsOneCommittedSnapshotWhileAnOrdinaryWriteIsPending(): Unit =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            try {
                VaultSession(generation, key).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val profile = ProfileRepository(db)
                    val today = LocalDate.of(2024, 4, 7)
                    val month = YearMonth.from(today)
                    db.withTransaction {
                        db.peopleDao().upsertProfile(ProfileEntity(name = "Before", createdMs = 0, updatedMs = 0))
                        for (daysAgo in 1L..186L) {
                            if (daysAgo != 131L) db.entryDao().insert(statEntry(today.minusDays(daysAgo)))
                        }
                        db.entryDao().insert(statEntry(today.plusDays(1)))
                    }
                    val before = ProfileOverview("Before", ProfileTotals(186, 186, 0), 130)
                    val after = ProfileOverview("After", ProfileTotals(187, 187, 1), 131)
                    val overviews = Channel<ProfileOverview>(Channel.CONFLATED)
                    val months = Channel<ProfileMonth>(Channel.CONFLATED)
                    val observedOverview = launch { profile.observeOverview(today).collect { overviews.send(it) } }
                    val observedMonth = launch { profile.observeMonth(month).collect { months.send(it) } }
                    val pending = CompletableDeferred<Unit>()
                    val release = CompletableDeferred<Unit>()
                    try {
                        assertEquals(before, withTimeout(5_000) { overviews.receive() })
                        val originalMonth = withTimeout(5_000) { months.receive() }
                        assertEquals(listOf(1, 2, 3, 4, 5, 6, 8), originalMonth.active.map { it.day.dayOfMonth })
                        assertEquals(emptyList<ProfileMoodCount>(), originalMonth.moods)
                        val writer =
                            async(Dispatchers.IO) {
                                db.withTransaction {
                                    db.peopleDao().upsertProfile(ProfileEntity(name = "After", createdMs = 0, updatedMs = 1))
                                    db.entryDao().insert(statEntry(today, mood = 4))
                                    pending.complete(Unit)
                                    release.await()
                                }
                            }

                        try {
                            withTimeout(5_000) { pending.await() }
                            assertEquals(before, withTimeout(5_000) { profile.observeOverview(today).first() })
                            assertEquals(originalMonth, withTimeout(5_000) { profile.observeMonth(month).first() })
                        } finally {
                            release.complete(Unit)
                            withTimeout(5_000) { writer.join() }
                        }
                        writer.await()
                        assertEquals(after, withTimeout(5_000) { overviews.receive() })
                        val changedMonth = withTimeout(5_000) { months.receive() }
                        assertEquals((1..8).toList(), changedMonth.active.map { it.day.dayOfMonth })
                        assertEquals(listOf(ProfileMoodCount(4, 1)), changedMonth.moods)
                        db.peopleDao().upsertProfile(ProfileEntity(name = "Name only", createdMs = 0, updatedMs = 2))
                        assertEquals(after.copy(ownerName = "Name only"), withTimeout(5_000) { overviews.receive() })
                    } finally {
                        release.complete(Unit)
                        observedOverview.cancelAndJoin()
                        observedMonth.cancelAndJoin()
                    }
                }
            } finally {
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                context.noBackupFilesDir
                    .resolve("media")
                    .resolve(generation)
                    .deleteRecursively()
                key.fill(0)
            }
        }

    private fun statEntry(
        day: LocalDate,
        mood: Int? = null,
    ): EntryEntity {
        val time = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return EntryEntity(
            id = "profile:$day",
            body = "Synthetic profile day",
            occurredMs = time,
            zoneId = ZoneOffset.UTC.id,
            offsetSec = 0,
            localDay = day.toString(),
            minute = 0,
            mood = mood,
            bookmarkedMs = time.takeIf { mood != null },
            createdMs = time,
            updatedMs = time,
        )
    }
}
