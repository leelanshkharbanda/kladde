package com.kladde.app.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

internal data class PersonDirectoryRow(
    @Embedded val person: PersonEntity,
    val entryCount: Int,
)

internal data class PersonActivity(
    val day: String,
    val entryCount: Int,
)

internal data class PersonHistoryEntry(
    val id: String,
    @ColumnInfo(name = "local_day") val localDay: String,
    val minute: Int,
    val mood: Int?,
)

internal data class PersonHistoryBody(
    val id: String,
    val body: String,
)

@Dao
internal interface PeopleDao {
    @Query(
        """
        SELECT p.*, (SELECT COUNT(DISTINCT entry_id) FROM mention WHERE person_id = p.id) AS entryCount
        FROM person p
        ORDER BY COALESCE(p.display_name, p.handle) COLLATE NOCASE, p.handle_key
        """,
    )
    fun observeDirectory(): Flow<List<PersonDirectoryRow>>

    @Query(
        """
        SELECT e.local_day AS day, COUNT(*) AS entryCount
        FROM entry e
        WHERE e.id IN (SELECT entry_id FROM mention WHERE person_id = :personId)
        GROUP BY e.local_day
        ORDER BY e.local_day DESC
        """,
    )
    suspend fun activity(personId: String): List<PersonActivity>

    @Query(
        """
        SELECT e.id, e.local_day, e.minute, e.mood FROM entry e
        WHERE e.id IN (SELECT entry_id FROM mention WHERE person_id = :personId)
        ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC
        """,
    )
    fun observeAllHistory(personId: String): Flow<List<PersonHistoryEntry>>

    @Query(
        """
        SELECT e.id, e.local_day, e.minute, e.mood FROM entry e
        WHERE e.local_day = :day
          AND EXISTS (SELECT 1 FROM mention m WHERE m.entry_id = e.id AND m.person_id = :personId)
        ORDER BY e.occurred_ms DESC, e.id DESC
        """,
    )
    fun observeHistoryForDay(
        personId: String,
        day: String,
    ): Flow<List<PersonHistoryEntry>>

    fun observeHistory(
        personId: String,
        day: String?,
    ): Flow<List<PersonHistoryEntry>> = if (day == null) observeAllHistory(personId) else observeHistoryForDay(personId, day)

    @Query(
        """
        SELECT e.id, e.body FROM entry e
        WHERE e.id IN (:entryIds)
          AND (:day IS NULL OR e.local_day = :day)
          AND EXISTS(SELECT 1 FROM mention m WHERE m.entry_id = e.id AND m.person_id = :personId)
        """,
    )
    fun observeHistoryBodies(
        personId: String,
        day: String?,
        entryIds: List<String>,
    ): Flow<List<PersonHistoryBody>>
}
