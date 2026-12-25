package com.kladde.app.database

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

internal data class MoodPost(
    val day: String,
    val entryId: String,
    val occurredMs: Long,
    val offsetSec: Int,
    val minute: Int,
    val rating: Int?,
)

@Dao
internal interface MoodDao {
    @Query(
        """
        SELECT local_day AS day, id AS entryId, occurred_ms AS occurredMs,
               offset_sec AS offsetSec, minute, mood AS rating
        FROM entry
        WHERE local_day BETWEEN :startDay AND :endDay
        ORDER BY local_day ASC, occurred_ms ASC, id ASC
        """,
    )
    fun observeMoodPosts(
        startDay: String,
        endDay: String,
    ): Flow<List<MoodPost>>
}
