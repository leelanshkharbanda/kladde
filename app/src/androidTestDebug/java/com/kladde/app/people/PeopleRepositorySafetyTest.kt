package com.kladde.app.people

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.DraftEntity
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.TextSpan
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.PublishStep
import com.kladde.app.search.SearchIndex
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class PeopleRepositorySafetyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val pngBytes =
        ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.BLUE)
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
            } finally {
                bitmap.recycle()
            }
            output.toByteArray()
        }

    @Test
    fun renamePreservesSelectedAvatarAndNewMentionUpdatesActivityImmediately() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open()
                val people = PeopleRepository(db)
                val id = (people.create("anna", "Anna") as PersonWriteResult.Saved).personId
                val portrait = checkNotNull(people.replacePortrait(id, pngBytes, 2, 2))
                assertEquals(PersonWriteResult.Saved(id), people.update(id, "anna-k", "Anna K"))

                val afterRename = checkNotNull(people.observeProfile(id).first())
                assertEquals("anna-k", afterRename.person.handle)
                assertEquals(portrait.id, afterRename.person.avatarId)
                assertTrue(db.media.openMedia(portrait.id) is MediaReadResult.Ready)

                val at = Instant.parse("2026-10-21T08:00:00Z").toEpochMilli()
                db.entryDao().insert(
                    EntryEntity("e1", "Coffee with @anna-k", at, "UTC", 0, "2026-10-21", 480, createdMs = at, updatedMs = at),
                )
                db.peopleDao().insertMentions(listOf(MentionEntity("e1", 12, 19, id)))
                val updated = checkNotNull(people.observeProfile(id).first())
                assertEquals(listOf(PersonActivity("2026-10-21", 1)), updated.activity)
                assertEquals(listOf("e1"), people.observeHistory(id, day = null).first().map { it.id })
            }
        }

    @Test
    fun replacePortraitForMissingPersonReturnsNullWithoutOrphanFile() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open()
                val people = PeopleRepository(db)
                val missing = people.replacePortrait("deleted-person-id", pngBytes, 2, 2)
                assertNull(missing)
                assertTrue(
                    fixture.mediaDir
                        .listFiles()
                        .orEmpty()
                        .isEmpty(),
                )

                val id = (people.create("solo", "Solo") as PersonWriteResult.Saved).personId
                assertEquals(PersonDeleteResult.Deleted, people.deleteConfirmed(checkNotNull(people.deletionPreview(id))))
                assertNull(people.replacePortrait(id, pngBytes, 2, 2))
                assertTrue(
                    fixture.mediaDir
                        .listFiles()
                        .orEmpty()
                        .isEmpty(),
                )
            }
        }

    @Test
    fun deletingPersonAfterPortraitFilePublishRollsBackTheRowAndRemovesTheFile() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open()
                val people = PeopleRepository(db)
                val id = (people.create("anna-staging", "Anna") as PersonWriteResult.Saved).personId
                val filePublished = CountDownLatch(1)
                val releaseImport = CountDownLatch(1)
                db.media.onPublishStep = { step ->
                    if (step == PublishStep.FILE_PUBLISHED) {
                        filePublished.countDown()
                        check(releaseImport.await(10, TimeUnit.SECONDS))
                    }
                }
                val importing = async { people.replacePortrait(id, pngBytes, 2, 2) }
                try {
                    assertTrue(withContext(Dispatchers.IO) { filePublished.await(10, TimeUnit.SECONDS) })
                    assertEquals(
                        1,
                        fixture.mediaDir
                            .listFiles()
                            .orEmpty()
                            .count { it.isFile },
                    )
                    val deleting = async { people.deleteConfirmed(checkNotNull(people.deletionPreview(id))) }
                    withTimeout(5_000) {
                        db.invalidationTracker
                            .createFlow("person")
                            .map { db.peopleDao().getPersonById(id) }
                            .first { it == null }
                    }
                    releaseImport.countDown()
                    assertEquals(PersonDeleteResult.Deleted, deleting.await())
                    assertNull(importing.await())
                    assertEquals(emptyList<MediaEntity>(), db.mediaDao().getAll())
                    assertTrue(
                        fixture.mediaDir
                            .listFiles()
                            .orEmpty()
                            .isEmpty(),
                    )
                } finally {
                    releaseImport.countDown()
                    db.media.onPublishStep = {}
                }
            }
        }

    @Test
    fun deletePersonUnlinksPostsRemovesNotesInvalidatesDraftsAndKeepsJournalText() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open()
                val people = PeopleRepository(db)
                val first = (people.create("ana", "Ana") as PersonWriteResult.Saved).personId
                val second = (people.create("ben", "Ben") as PersonWriteResult.Saved).personId

                val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                db.entryDao().insert(
                    EntryEntity("e1", "Walk with @ana and @ben", at, "UTC", 0, "2026-10-21", 540, createdMs = at, updatedMs = at),
                )
                db.peopleDao().insertMentions(
                    listOf(
                        MentionEntity("e1", 10, 14, first),
                        MentionEntity("e1", 19, 23, second),
                    ),
                )
                db.peopleDao().insertNote(PersonNoteEntity("n1", first, body = "Likes tea", createdMs = at, updatedMs = at))

                val draftPayload =
                    DraftPayload(
                        moment = EntryMoment.fromInstant(Instant.ofEpochMilli(at), ZoneId.of("UTC")),
                        body = "Draft @ana @ben",
                        mentions =
                            listOf(
                                DraftMention(DraftIdentity.Existing(first), TextSpan(6, 10)),
                                DraftMention(DraftIdentity.Existing(second), TextSpan(11, 15)),
                            ),
                    )
                db.draftDao().upsert(
                    DraftEntity(
                        id = "d1",
                        slot = "new",
                        payloadVersion = 1,
                        payload = Json.encodeToString(DraftPayload.serializer(), draftPayload),
                        revision = 1,
                        updatedMs = at,
                    ),
                )

                val preview = checkNotNull(people.deletionPreview(first))
                assertEquals(1, preview.entryCount)
                assertEquals(1, preview.noteCount)

                assertEquals(PersonDeleteResult.Deleted, people.deleteConfirmed(preview))
                assertNull(people.getPerson(first))
                assertNotNull(people.getPerson(second))
                assertEquals("Walk with @ana and @ben", db.entryDao().getById("e1")?.body)
                assertEquals(listOf(second), db.peopleDao().getMentionsForEntry("e1").map { it.personId })
                assertEquals(0, db.peopleDao().countNotesForPerson(first))

                val savedDraft = checkNotNull(db.draftDao().getById("d1"))
                val decoded = Json.decodeFromString(DraftPayload.serializer(), savedDraft.payload)
                assertEquals("Draft @ana @ben", decoded.body)
                assertEquals(listOf(DraftIdentity.Existing(second)), decoded.mentions.map { it.identity })
            }
        }

    @Test
    fun renameAndDeleteReindexOnlyTheLinkedPersonTerms() =
        runBlocking {
            Fixture().use { fixture ->
                val db = fixture.open()
                val people = PeopleRepository(db)
                val old = (people.create("ana", "previousneedle") as PersonWriteResult.Saved).personId
                val stable = (people.create("ben", "otherpersonneedle") as PersonWriteResult.Saved).personId
                val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                val linked = EntryEntity("linked", "@ana @ben riverbody", at, "UTC", 0, "2026-10-21", 540, createdMs = at, updatedMs = at)
                val unrelated = linked.copy(id = "unrelated", body = "separatebody")
                db.entryDao().insert(linked)
                db.entryDao().insert(unrelated)
                val firstMention = MentionEntity(linked.id, 0, 4, old)
                val secondMention = MentionEntity(linked.id, 5, 9, stable)
                db.peopleDao().insertMentions(listOf(firstMention, secondMention))
                val tag = TagEntity("tag", "tagneedle", "tagneedle", createdMs = at, updatedMs = at)
                db.tagDao().insertTag(tag)
                db.tagDao().insertEntryTags(listOf(EntryTagEntity(linked.id, tag.id, 0, picked = 1)))

                val wavBytes =
                    "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000"
                        .chunked(2)
                        .map { it.toInt(16).toByte() }
                        .toByteArray()
                val recording = db.media.importAudio(MediaOwner.Entry(linked.id), wavBytes.inputStream(), 1, "audio/wav")
                val transcript = TranscriptEntity(recording.id, TranscriptState.COMPLETE.code, text = "transcriptneedle", updatedMs = at)
                db.mediaDao().upsertTranscript(transcript)
                val photo = db.media.importImage(MediaOwner.Entry(unrelated.id), pngBytes.inputStream(), 2, 2, "image/png")
                db.withTransaction {
                    val index = SearchIndex(db)
                    index.refresh(linked.id)
                    index.refresh(unrelated.id)
                }

                val search = db.searchDao()
                assertEquals(listOf(linked.id), search.matchEntryIds("previousneedle"))
                assertEquals(PersonWriteResult.Saved(old), people.update(old, "newhandleneedle", "newdisplayneedle"))
                assertEquals(listOf(firstMention, secondMention), db.peopleDao().getMentionsForEntry(linked.id))
                assertEquals(emptyList<String>(), search.matchEntryIds("previousneedle"))
                assertEquals(listOf(linked.id), search.matchEntryIds("newhandleneedle"))
                assertEquals(listOf(linked.id), search.matchEntryIds("newdisplayneedle"))

                assertEquals(PersonDeleteResult.Deleted, people.deleteConfirmed(checkNotNull(people.deletionPreview(old))))
                assertEquals(listOf(secondMention), db.peopleDao().getMentionsForEntry(linked.id))
                assertEquals(emptyList<String>(), search.matchEntryIds("newhandleneedle"))
                assertEquals(emptyList<String>(), search.matchEntryIds("newdisplayneedle"))
                for (term in listOf("ana", "riverbody", "otherpersonneedle", "tagneedle", "transcriptneedle")) {
                    assertEquals(term, listOf(linked.id), search.matchEntryIds(term))
                }
                assertEquals(listOf(unrelated.id), search.matchEntryIds("separatebody"))
                assertEquals(linked, db.entryDao().getById(linked.id))
                assertEquals(unrelated, db.entryDao().getById(unrelated.id))
                assertEquals(listOf(EntryMediaEntity(linked.id, 0, recording.id)), db.mediaDao().getEntryMedia(linked.id))
                assertEquals(listOf(EntryMediaEntity(unrelated.id, 0, photo.id)), db.mediaDao().getEntryMedia(unrelated.id))
                assertEquals(transcript, db.mediaDao().getTranscript(recording.id))
                val linkedMedia = db.media.openMedia(recording.id) as MediaReadResult.Ready
                val unrelatedMedia = db.media.openMedia(photo.id) as MediaReadResult.Ready
                assertTrue(linkedMedia.stream.use { it.readBytes().contentEquals(wavBytes) })
                assertTrue(unrelatedMedia.stream.use { it.readBytes().contentEquals(pngBytes) })
            }
        }

    private inner class Fixture : Closeable {
        val generation = UUID.randomUUID().toString()
        val mediaDir = File(context.noBackupFilesDir, "media/$generation")
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        var session: VaultSession? = null

        suspend fun open(): KladdeDatabase {
            val start = VaultSession(generation, key).also { session = it }
            return KladdeDatabaseFactory.openForSession(context, start, VaultOpenMode.CREATE)
        }

        override fun close() {
            session?.close()
            session = null
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            mediaDir.deleteRecursively()
            key.fill(0)
        }
    }
}
