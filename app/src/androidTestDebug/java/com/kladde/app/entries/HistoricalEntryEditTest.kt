package com.kladde.app.entries

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TagSpanEntity
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class HistoricalEntryEditTest {
    private val body = "😀 #trail-run and @ada #tea"
    private val legacy = TextSpan(body.indexOf("#trail-run"), body.indexOf(" and"))
    private val current = TextSpan(body.indexOf("#tea"), body.length)
    private val mention = TextSpan(body.indexOf("@ada"), body.indexOf(" #tea"))
    private val moment = EntryMoment.fromInstant(Instant.parse("2024-02-29T12:00:00Z"), ZoneOffset.UTC)
    private val entry =
        EntryEntity(
            "saved-entry",
            body,
            moment.occurredMs,
            moment.zoneId,
            moment.offsetSec,
            moment.localDay,
            moment.minute,
            createdMs = 100L,
            updatedMs = 100L,
        )
    private val historicalLink = EntryTagEntity(entry.id, "trail-id", 0, 0)
    private val modernLink = EntryTagEntity(entry.id, "tea-id", 1, 0)
    private val staleSpan = TagSpanEntity(entry.id, legacy.start, legacy.end, "trail-id")
    private val modernSpan = TagSpanEntity(entry.id, current.start, current.end, "tea-id")
    private val personLink = MentionEntity(entry.id, mention.start, mention.end, "ada-id")
    private val slot = DraftSlot.Edit(entry.id)

    @Test
    fun historicalInlineTagKeepsItsSavedSpanUntilTextIsEdited() =
        runBlocking {
            withFixture { db, repo ->
                val opened = checkNotNull(repo.begin(slot, moment))
                assertEquals(body, opened.payload.body)
                assertEquals(listOf(DraftMention(DraftIdentity.Existing("ada-id"), mention)), opened.payload.mentions)
                assertEquals(
                    listOf(
                        DraftTag(DraftIdentity.Existing("trail-id"), true, emptyList()),
                        DraftTag(DraftIdentity.Existing("tea-id"), false, listOf(current)),
                    ),
                    opened.payload.tags,
                )
                assertEquals(listOf(staleSpan, modernSpan), db.tagDao().getTagSpans(entry.id))
                assertTrue(repo.discard(opened.stamp.id))
                assertEquals(entry, repo.getEntry(entry.id))
                assertEquals(listOf(staleSpan, modernSpan), db.tagDao().getTagSpans(entry.id))

                val unchanged = checkNotNull(repo.begin(slot, moment))
                val changedMood = checkNotNull(repo.autosave(unchanged.stamp.id, 1, unchanged.payload.copy(mood = 3)))
                assertEquals(entry.id, (repo.publish(changedMood.stamp) as PublishResult.Published).entryId)
                assertEquals(3, repo.getEntry(entry.id)?.mood)
                assertEquals(listOf(historicalLink, modernLink), db.tagDao().getEntryTags(entry.id))
                assertEquals(listOf(staleSpan, modernSpan), db.tagDao().getTagSpans(entry.id))

                val edit = checkNotNull(repo.begin(slot, moment))
                val changedBody = "$body edited"
                val updated = checkNotNull(repo.autosave(edit.stamp.id, 1, edit.payload.copy(body = changedBody)))
                assertEquals(entry.id, (repo.publish(updated.stamp) as PublishResult.Published).entryId)
                assertEquals(changedBody, repo.getEntry(entry.id)?.body)
                assertEquals(listOf(historicalLink.copy(picked = 1), modernLink), db.tagDao().getEntryTags(entry.id))
                assertEquals(listOf(modernSpan), db.tagDao().getTagSpans(entry.id))
                assertEquals(listOf(personLink), db.peopleDao().getMentionsForEntry(entry.id))

                val fresh = checkNotNull(repo.begin(DraftSlot.New, moment))
                val invalid =
                    fresh.payload.copy(
                        body = body,
                        tags = listOf(DraftTag(DraftIdentity.Existing("trail-id"), false, listOf(legacy))),
                    )
                val failure = runCatching { repo.autosave(fresh.stamp.id, 1, invalid) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertEquals("Invalid hashtag token", failure?.message)
                assertEquals(fresh, repo.recover(DraftSlot.New))
            }
        }

    @Test
    fun reconstructionStillRejectsBrokenUtf16PrefixAndOverlappingSpans() =
        runBlocking {
            withFixture { db, repo ->
                for (invalid in listOf(
                    staleSpan.copy(startU16 = 1),
                    staleSpan.copy(endU16 = body.length + 1),
                    staleSpan.copy(startU16 = legacy.start + 1),
                    staleSpan.copy(endU16 = mention.end),
                )) {
                    db.tagDao().clearEntryTags(entry.id)
                    db.tagDao().insertEntryTags(listOf(historicalLink, modernLink))
                    db.tagDao().insertTagSpans(listOf(invalid, modernSpan))
                    val failure = runCatching { repo.begin(slot, moment) }.exceptionOrNull()
                    assertTrue("Stored invalid span must not be normalized into a draft: $invalid", failure is IllegalArgumentException)
                    assertNull(repo.recover(slot))
                    assertEquals(entry, repo.getEntry(entry.id))
                }
            }
        }

    private suspend fun withFixture(check: suspend (KladdeDatabase, EntriesRepository) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            VaultSession(generation, key).use { session ->
                val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                database.entryDao().insert(entry)
                database.peopleDao().insertPerson(PersonEntity("ada-id", "ada", "ada", createdMs = 100L, updatedMs = 100L))
                database.peopleDao().insertMentions(listOf(personLink))
                database.tagDao().insertTag(TagEntity("trail-id", "trail-run", "trail-run", createdMs = 100L, updatedMs = 100L))
                database.tagDao().insertTag(TagEntity("tea-id", "tea", "tea", createdMs = 100L, updatedMs = 100L))
                database.tagDao().insertEntryTags(listOf(historicalLink, modernLink))
                database.tagDao().insertTagSpans(listOf(staleSpan, modernSpan))
                check(database, EntriesRepository(database) { 200L })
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
}
