package com.kladde.app.notes

import androidx.room.withTransaction
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.vault.VaultAccess
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

internal class NotesRepository(
    private val database: KladdeDatabase,
    private val notes: NotesDao,
    vault: VaultSession,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val people = database.peopleDao()
    private val access = VaultAccess(vault)

    fun observe(personId: String): Flow<PersonNotes?> =
        access.observe {
            notes.observeBoard(personId).map { rows ->
                if (rows.isEmpty()) return@map null
                val categories = mutableListOf<NoteCategoryEntity>()
                val saved = mutableListOf<PersonNoteEntity>()
                rows.forEach { row ->
                    when (row.section) {
                        1 -> {
                            categories +=
                                NoteCategoryEntity(
                                    checkNotNull(row.id),
                                    checkNotNull(row.text),
                                    checkNotNull(row.nameKey),
                                    checkNotNull(row.position),
                                )
                        }

                        2 -> {
                            saved +=
                                PersonNoteEntity(
                                    checkNotNull(row.id),
                                    personId,
                                    row.categoryId,
                                    checkNotNull(row.text),
                                    checkNotNull(row.createdMs),
                                    checkNotNull(row.updatedMs),
                                )
                        }
                    }
                }
                PersonNotes(categories, saved)
            }
        }

    suspend fun begin(
        personId: String,
        noteId: String? = null,
        startingCategoryId: String? = null,
    ): OpenNoteEditor =
        write {
            if (people.getPersonById(personId) == null) return@write OpenNoteEditor.Missing
            val target = if (noteId == null) null else noteFor(personId, noteId) ?: return@write OpenNoteEditor.Missing
            notes.draftForPerson(personId)?.let {
                return@write if (it.targetId == noteId) OpenNoteEditor.Ready(it) else OpenNoteEditor.AlreadyOpen(it.stamp)
            }
            val categoryId = if (target == null) startingCategoryId else target.categoryId
            if (!hasCategory(categoryId)) return@write OpenNoteEditor.CategoryMissing
            val body = target?.body.orEmpty()
            val draft =
                NoteDraft(
                    JournalRules.newId(),
                    personId,
                    target?.id,
                    categoryId,
                    target?.updatedMs,
                    body,
                    body.length,
                    body.length,
                    0,
                )
            notes.insertDraft(draft)
            OpenNoteEditor.Ready(draft)
        }

    suspend fun recover(personId: String): NoteDraft? = access.run { notes.draftForPerson(personId) }

    suspend fun draftStamp(personId: String): NoteDraftStamp? = access.run { notes.draftStampForPerson(personId) }

    suspend fun autosave(
        id: String,
        revision: Long,
        text: NoteEditorText,
    ): NoteAutosave =
        write {
            val previous = notes.draft(id) ?: return@write NoteAutosave.Missing
            val updated = previous.apply(revision, text) ?: return@write NoteAutosave.Stale
            if (!hasCategory(updated.categoryId)) return@write NoteAutosave.CategoryMissing
            notes.updateDraft(updated)
            NoteAutosave.Saved(updated)
        }

    suspend fun cancel(stamp: NoteDraftStamp): NotesDelete =
        write {
            val draft = notes.draft(stamp.id) ?: return@write NotesDelete.MISSING
            if (draft.stamp != stamp) return@write NotesDelete.CONFIRM_AGAIN
            notes.deleteDraft(stamp.id)
            NotesDelete.DELETED
        }

    suspend fun save(stamp: NoteDraftStamp): NoteWrite =
        write {
            val draft = notes.draft(stamp.id) ?: return@write NoteWrite.Missing
            if (draft.stamp != stamp) return@write NoteWrite.Conflict
            if (draft.body.isBlank()) return@write NoteWrite.Blank
            val now = clock()
            val note =
                if (draft.targetId == null) {
                    PersonNoteEntity(draft.id, draft.personId, draft.categoryId, draft.body, now, now).also { people.insertNote(it) }
                } else {
                    val target = noteFor(draft.personId, draft.targetId) ?: return@write NoteWrite.Missing
                    if (target.updatedMs != draft.baseUpdatedMs) return@write NoteWrite.Conflict
                    if (target.body == draft.body && target.categoryId == draft.categoryId) {
                        target
                    } else {
                        target
                            .copy(
                                categoryId = draft.categoryId,
                                body = draft.body,
                                updatedMs = target.nextVersion(now),
                            ).also { people.updateNote(it) }
                    }
                }
            notes.deleteDraft(draft.id)
            NoteWrite.Saved(note.stamp)
        }

    suspend fun move(
        personId: String,
        stamp: NoteStamp,
        categoryId: String?,
    ): NoteWrite =
        write {
            val note = noteFor(personId, stamp.id) ?: return@write NoteWrite.Missing
            if (note.stamp != stamp) return@write NoteWrite.Conflict
            if (!hasCategory(categoryId)) return@write NoteWrite.CategoryMissing
            if (note.categoryId == categoryId) return@write NoteWrite.Saved(note.stamp)
            val moved = note.copy(categoryId = categoryId, updatedMs = note.nextVersion(clock()))
            people.updateNote(moved)
            NoteWrite.Saved(moved.stamp)
        }

    suspend fun deletionPreview(
        personId: String,
        noteId: String,
    ): NoteDeletePreview? = write { readNotePreview(personId, noteId) }

    suspend fun deleteConfirmed(preview: NoteDeletePreview): NotesDelete =
        write {
            val current = readNotePreview(preview.personId, preview.note.id) ?: return@write NotesDelete.MISSING
            if (preview != current) return@write NotesDelete.CONFIRM_AGAIN
            people.deleteNoteById(current.note.id)
            NotesDelete.DELETED
        }

    suspend fun saveCategory(
        name: String,
        categoryId: String? = null,
    ): CategoryWrite =
        write {
            val spelling = name.trim()
            if (spelling.isEmpty()) return@write CategoryWrite.Blank
            val key = JournalRules.normalizeKey(spelling)
            val existing = if (categoryId == null) null else notes.category(categoryId) ?: return@write CategoryWrite.Missing
            people.getCategoryByKey(key)?.takeIf { it.id != categoryId }?.let {
                return@write CategoryWrite.NameTaken(it.id)
            }
            if (existing == null) {
                val category = NoteCategoryEntity(JournalRules.newId(), spelling, key, notes.nextCategoryPosition())
                people.insertCategory(category)
                CategoryWrite.Saved(category.id)
            } else {
                if (existing.name != spelling) people.updateCategory(existing.copy(name = spelling, nameKey = key))
                CategoryWrite.Saved(existing.id)
            }
        }

    suspend fun categoryDeletionPreview(categoryId: String): CategoryDeletePreview? = write { readCategoryPreview(categoryId) }

    suspend fun deleteCategoryConfirmed(preview: CategoryDeletePreview): NotesDelete =
        write {
            val current = readCategoryPreview(preview.categoryId) ?: return@write NotesDelete.MISSING
            if (current != preview) return@write NotesDelete.CONFIRM_AGAIN
            val now = clock()
            notes.uncategorizeDrafts(current.categoryId, now)
            notes.uncategorizeNotes(current.categoryId, now)
            people.deleteCategoryById(current.categoryId)
            NotesDelete.DELETED
        }

    private suspend fun readNotePreview(
        personId: String,
        noteId: String,
    ): NoteDeletePreview? {
        val note = noteFor(personId, noteId) ?: return null
        return NoteDeletePreview(personId, note.stamp, notes.draftStampForTarget(personId, noteId))
    }

    private suspend fun readCategoryPreview(categoryId: String): CategoryDeletePreview? {
        val category = notes.category(categoryId) ?: return null
        return CategoryDeletePreview(
            categoryId,
            category.name,
            notes.noteStampsInCategory(categoryId),
            notes.draftStampsAffectedByCategory(categoryId),
        )
    }

    private suspend fun noteFor(
        personId: String,
        noteId: String,
    ) = people.getNoteById(noteId)?.takeIf { it.personId == personId }

    private suspend fun hasCategory(categoryId: String?) = categoryId == null || notes.category(categoryId) != null

    private suspend fun <T> write(block: suspend () -> T): T = access.run { database.withTransaction { block() } }

    private fun PersonNoteEntity.nextVersion(now: Long) = maxOf(Math.addExact(updatedMs, 1), now)
}
