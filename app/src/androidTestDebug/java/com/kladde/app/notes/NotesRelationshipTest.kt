package com.kladde.app.notes

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonDeleteResult
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NotesRelationshipTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun noteMoveAndCategoryRemovalKeepBothProfilesAndTheJournalUnchanged() =
        runBlocking {
            Fixture().use { fixture ->
                var (db, notes) = fixture.open(VaultOpenMode.CREATE)
                val people = PeopleRepository(db, notes)
                val east = (people.create("east", "Nila") as PersonWriteResult.Saved).personId
                val west = (people.create("west", "Nila") as PersonWriteResult.Saved).personId
                val trips = (notes.saveCategory("Trips") as CategoryWrite.Saved).categoryId
                val study = (notes.saveCategory("Study") as CategoryWrite.Saved).categoryId

                val journal = EntriesRepository(db)
                val start = checkNotNull(journal.begin(DraftSlot.New))
                val staged = checkNotNull(journal.autosave(start.stamp.id, 1, start.payload.copy(body = "JournalSentinel")))
                val entry = journal.publish(staged.stamp) as PublishResult.Published
                val originalJournal = db.entryDao().getAll()

                val first = keepNote(notes, east, trips, "SequesteredAlpha")
                val second = keepNote(notes, east, trips, "SequesteredBeta")
                val otherPerson = keepNote(notes, west, study, "SequesteredGamma")
                assertEquals(OpenNoteEditor.Missing, notes.begin(west, first.id))

                val moved = (notes.move(west, otherPerson, trips) as NoteWrite.Saved).note
                assertEquals(otherPerson.id, moved.id)
                assertEquals(NoteWrite.Saved(moved), notes.move(west, moved, trips))
                assertEquals(NoteWrite.Conflict, notes.move(west, otherPerson, study))
                assertEquals(
                    trips,
                    notes
                        .observe(west)
                        .first()
                        ?.notes
                        ?.single()
                        ?.categoryId,
                )
                val movedBack = (notes.move(west, moved, study) as NoteWrite.Saved).note
                assertEquals(moved.id, movedBack.id)

                val existing = (notes.begin(east, first.id) as OpenNoteEditor.Ready).draft
                val pending = NoteEditorText("😀\nPrivateDraft  ", TextSelection(3, 2), study)
                val edited = (notes.autosave(existing.id, 4, pending) as NoteAutosave.Saved).draft
                assertEquals(NoteAutosave.Stale, notes.autosave(existing.id, 2, pending))
                checkSearch(db, entry.entryId)

                val expired = notes
                fixture.open(VaultOpenMode.EXISTING).also { (opened, repository) ->
                    db = opened
                    notes = repository
                }
                assertTrue(runCatching { expired.recover(east) }.exceptionOrNull() is CancellationException)
                assertEquals(pending, notes.recover(east)?.text)

                assertEquals(CategoryWrite.Saved(trips), notes.saveCategory("Travel", trips))
                val preview = checkNotNull(notes.categoryDeletionPreview(trips))
                assertEquals("Travel", preview.name)
                assertEquals(setOf(first, second), preview.notes.toSet())
                assertEquals(listOf(edited.stamp), preview.drafts)
                val newer = (notes.autosave(edited.id, 5, pending) as NoteAutosave.Saved).draft
                assertEquals(NotesDelete.CONFIRM_AGAIN, notes.deleteCategoryConfirmed(preview))
                assertEquals(NotesDelete.DELETED, notes.deleteCategoryConfirmed(checkNotNull(notes.categoryDeletionPreview(trips))))

                val preserved = checkNotNull(notes.observe(east).first()).notes.associateBy { it.id }
                assertEquals(setOf(first.id, second.id), preserved.keys)
                assertEquals(null, preserved.getValue(first.id).categoryId)
                assertEquals(null, preserved.getValue(second.id).categoryId)
                assertEquals("SequesteredAlpha", preserved.getValue(first.id).body)
                assertEquals("SequesteredBeta", preserved.getValue(second.id).body)
                val outsider = checkNotNull(notes.observe(west).first()).notes.single()
                assertEquals(otherPerson.id, outsider.id)
                assertEquals(study, outsider.categoryId)
                assertEquals("SequesteredGamma", outsider.body)

                assertEquals(NoteWrite.Conflict, notes.save(newer.stamp))
                val recovered = checkNotNull(notes.recover(east))
                assertEquals(pending, recovered.text)
                val saved = (notes.save(recovered.stamp) as NoteWrite.Saved).note
                assertEquals(first.id, saved.id)
                assertEquals(study, db.peopleDao().getNoteById(saved.id)?.categoryId)
                assertEquals("😀\nPrivateDraft  ", db.peopleDao().getNoteById(saved.id)?.body)

                assertEquals(originalJournal, db.entryDao().getAll())
                checkSearch(db, entry.entryId)

                val freshPeople = PeopleRepository(db, notes)
                val beforePersonDeletion = checkNotNull(freshPeople.deletionPreview(east))
                val unposted = (notes.begin(east, first.id) as OpenNoteEditor.Ready).draft
                val changed = freshPeople.deleteConfirmed(beforePersonDeletion) as PersonDeleteResult.ReviewAgain
                assertEquals(unposted.stamp, changed.preview.privateDraft)
                assertEquals(2, changed.preview.noteCount)
                assertTrue(freshPeople.getPerson(east) != null)
                assertEquals(PersonDeleteResult.Deleted, freshPeople.deleteConfirmed(changed.preview))
                assertNull(notes.recover(east))
                assertEquals(
                    listOf(otherPerson.id),
                    notes
                        .observe(west)
                        .first()
                        ?.notes
                        ?.map { it.id },
                )
                assertEquals(originalJournal, db.entryDao().getAll())
                checkSearch(db, entry.entryId)
            }
        }

    private suspend fun checkSearch(
        db: KladdeDatabase,
        entryId: String,
    ) {
        assertEquals(listOf(entryId), db.searchDao().matchEntryIds("JournalSentinel"))
        for (literal in listOf("SequesteredAlpha", "SequesteredBeta", "SequesteredGamma", "PrivateDraft")) {
            assertEquals(emptyList<String>(), db.searchDao().matchEntryIds(literal))
        }
    }

    private suspend fun keepNote(
        notes: NotesRepository,
        personId: String,
        categoryId: String,
        text: String,
    ): NoteStamp {
        val draft = (notes.begin(personId, startingCategoryId = categoryId) as OpenNoteEditor.Ready).draft
        val edit = NoteEditorText(text, TextSelection(text.length, text.length), categoryId)
        val saved = notes.autosave(draft.id, 1, edit) as NoteAutosave.Saved
        return (notes.save(saved.draft.stamp) as NoteWrite.Saved).note
    }

    private inner class Fixture : Closeable {
        private val id = UUID.randomUUID().toString()
        private val key = ByteArray(32).also(SecureRandom()::nextBytes)
        private var session: VaultSession? = null

        suspend fun open(mode: VaultOpenMode): Pair<KladdeDatabase, NotesRepository> {
            session?.close()
            val vault = VaultSession(id, key).also { session = it }
            val db = KladdeDatabaseFactory.openForSession(context, vault, mode)
            return db to db.notes
        }

        override fun close() {
            session?.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(id))
            File(context.noBackupFilesDir, "media/$id").deleteRecursively()
            key.fill(0)
        }
    }
}
