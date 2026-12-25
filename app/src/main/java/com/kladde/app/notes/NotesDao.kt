package com.kladde.app.notes

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Update
import com.kladde.app.database.NoteCategoryEntity
import kotlinx.coroutines.flow.Flow

@Dao
internal interface NotesDao {
    @Query(OBSERVE_NOTES_BOARD)
    fun observeBoard(personId: String): Flow<List<NotesBoardRow>>

    @Query("SELECT * FROM note_category WHERE id = :id")
    suspend fun category(id: String): NoteCategoryEntity?

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM note_category")
    suspend fun nextCategoryPosition(): Int

    @Query("SELECT id, updated_ms AS updatedMs FROM person_note WHERE category_id = :categoryId ORDER BY id")
    suspend fun noteStampsInCategory(categoryId: String): List<NoteStamp>

    @Query(
        """
        SELECT id, revision FROM person_note_draft
        WHERE category_id = :categoryId OR EXISTS (
            SELECT 1 FROM person_note n
            WHERE n.id = target_id AND n.category_id = :categoryId AND n.updated_ms = base_updated_ms
        )
        ORDER BY id
        """,
    )
    suspend fun draftStampsAffectedByCategory(categoryId: String): List<NoteDraftStamp>

    @Query(
        """
        UPDATE person_note SET category_id = NULL, updated_ms = MAX(updated_ms + 1, :now)
        WHERE category_id = :categoryId
        """,
    )
    suspend fun uncategorizeNotes(
        categoryId: String,
        now: Long,
    )

    @Query(
        """
        UPDATE person_note_draft SET
            base_updated_ms = CASE WHEN EXISTS (
                SELECT 1 FROM person_note n
                WHERE n.id = target_id AND n.category_id = :categoryId AND n.updated_ms = base_updated_ms
            ) THEN MAX(base_updated_ms + 1, :now) ELSE base_updated_ms END,
            category_id = CASE WHEN category_id = :categoryId THEN NULL ELSE category_id END,
            revision = revision + 1
        WHERE category_id = :categoryId OR EXISTS (
            SELECT 1 FROM person_note n
            WHERE n.id = target_id AND n.category_id = :categoryId AND n.updated_ms = base_updated_ms
        )
        """,
    )
    suspend fun uncategorizeDrafts(
        categoryId: String,
        now: Long,
    )

    @Query("SELECT id, revision FROM person_note_draft WHERE person_id = :personId")
    suspend fun draftStampForPerson(personId: String): NoteDraftStamp?

    @Query("SELECT id, revision FROM person_note_draft WHERE person_id = :personId AND target_id = :noteId")
    suspend fun draftStampForTarget(
        personId: String,
        noteId: String,
    ): NoteDraftStamp?

    @Query("SELECT * FROM person_note_draft WHERE person_id = :personId")
    suspend fun draftForPerson(personId: String): NoteDraft?

    @Query("SELECT * FROM person_note_draft WHERE id = :id")
    suspend fun draft(id: String): NoteDraft?

    @Insert
    suspend fun insertDraft(draft: NoteDraft)

    @Update
    suspend fun updateDraft(draft: NoteDraft)

    @Query("DELETE FROM person_note_draft WHERE id = :id")
    suspend fun deleteDraft(id: String)
}

// Android chooses a connection from the statement type before SQLite prepares the query.
// A leading WITH is classified as OTHER, even when the complete statement is read-only.
internal const val OBSERVE_NOTES_BOARD = """
    SELECT 0 AS section, NULL AS id, NULL AS categoryId, NULL AS text, NULL AS nameKey,
           NULL AS position, NULL AS createdMs, NULL AS updatedMs
      FROM person WHERE id = :personId
    UNION ALL
    SELECT 1, category.id, NULL, category.name, category.name_key, category.position, NULL, NULL
      FROM note_category category
     WHERE EXISTS (SELECT 1 FROM person WHERE id = :personId)
    UNION ALL
    SELECT 2, note.id, note.category_id, note.body, NULL, NULL, note.created_ms, note.updated_ms
      FROM person_note note JOIN person ON person.id = note.person_id
     WHERE person.id = :personId
     ORDER BY section, position, nameKey, updatedMs DESC, id
"""

internal data class NotesBoardRow(
    val section: Int,
    val id: String?,
    val categoryId: String?,
    val text: String?,
    val nameKey: String?,
    val position: Int?,
    val createdMs: Long?,
    val updatedMs: Long?,
)
