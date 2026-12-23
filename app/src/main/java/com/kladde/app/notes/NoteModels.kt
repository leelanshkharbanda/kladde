package com.kladde.app.notes

import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.entries.TextSelection

internal data class PersonNotes(
    val categories: List<NoteCategoryEntity>,
    val notes: List<PersonNoteEntity>,
)

internal data class NoteEditorText(
    val body: String,
    val selection: TextSelection,
    val categoryId: String?,
) {
    init {
        selection.validate(body)
    }
}

internal data class NoteDraftStamp(
    val id: String,
    val revision: Long,
)

internal data class NoteStamp(
    val id: String,
    val updatedMs: Long,
)

internal val NoteDraft.stamp get() = NoteDraftStamp(id, revision)

internal val NoteDraft.text get() = NoteEditorText(body, TextSelection(anchor, focus), categoryId)

internal val PersonNoteEntity.stamp get() = NoteStamp(id, updatedMs)

internal data class NoteDeletePreview(
    val personId: String,
    val note: NoteStamp,
    val draft: NoteDraftStamp?,
)

internal data class CategoryDeletePreview(
    val categoryId: String,
    val name: String,
    val notes: List<NoteStamp>,
    val drafts: List<NoteDraftStamp>,
)

internal sealed interface OpenNoteEditor {
    data class Ready(
        val draft: NoteDraft,
    ) : OpenNoteEditor

    data class AlreadyOpen(
        val stamp: NoteDraftStamp,
    ) : OpenNoteEditor

    data object Missing : OpenNoteEditor

    data object CategoryMissing : OpenNoteEditor
}

internal sealed interface NoteAutosave {
    data class Saved(
        val draft: NoteDraft,
    ) : NoteAutosave

    data object Stale : NoteAutosave

    data object Missing : NoteAutosave

    data object CategoryMissing : NoteAutosave
}

internal sealed interface NoteWrite {
    data class Saved(
        val note: NoteStamp,
    ) : NoteWrite

    data object Blank : NoteWrite

    data object Conflict : NoteWrite

    data object Missing : NoteWrite

    data object CategoryMissing : NoteWrite
}

internal sealed interface CategoryWrite {
    data class Saved(
        val categoryId: String,
    ) : CategoryWrite

    data class NameTaken(
        val existingCategoryId: String,
    ) : CategoryWrite

    data object Blank : CategoryWrite

    data object Missing : CategoryWrite
}

internal enum class NotesDelete { DELETED, CONFIRM_AGAIN, MISSING }
