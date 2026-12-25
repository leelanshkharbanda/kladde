package com.kladde.app.notes

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity

@Entity(
    tableName = "person_note_draft",
    foreignKeys = [
        ForeignKey(entity = PersonEntity::class, parentColumns = ["id"], childColumns = ["person_id"], onDelete = ForeignKey.CASCADE),
        ForeignKey(
            entity = PersonNoteEntity::class,
            parentColumns = ["person_id", "id"],
            childColumns = ["person_id", "target_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = NoteCategoryEntity::class,
            parentColumns = ["id"],
            childColumns = ["category_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["person_id"], unique = true),
        Index(value = ["person_id", "target_id"]),
        Index(value = ["category_id"]),
    ],
)
internal data class NoteDraft(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "person_id") val personId: String,
    @ColumnInfo(name = "target_id") val targetId: String?,
    @ColumnInfo(name = "category_id") val categoryId: String?,
    @ColumnInfo(name = "base_updated_ms") val baseUpdatedMs: Long?,
    val body: String,
    val anchor: Int,
    val focus: Int,
    val revision: Long,
) {
    fun apply(
        nextRevision: Long,
        text: NoteEditorText,
    ): NoteDraft? =
        if (nextRevision <= revision) {
            null
        } else {
            copy(
                categoryId = text.categoryId,
                body = text.body,
                anchor = text.selection.anchor,
                focus = text.selection.focus,
                revision = nextRevision,
            )
        }
}
