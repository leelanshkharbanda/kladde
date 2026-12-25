package com.kladde.app.database

import androidx.room.Dao
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

internal data class ProfileTotals(
    val postCount: Int,
    val activeDays: Int,
    val bookmarkCount: Int,
)

internal data class ProfilePersonCount(
    val personId: String,
    val handle: String,
    val displayName: String?,
    val postCount: Int,
)

internal data class ProfileTagCount(
    val tagId: String,
    val name: String,
    val emoji: String?,
    val postCount: Int,
)

internal data class ProfileMoodCount(
    val rating: Int,
    val postCount: Int,
)

internal data class ProfileOverviewRow(
    val ownerName: String?,
    val postCount: Int,
    val activeDays: Int,
    val bookmarkCount: Int,
    val currentStreak: Int,
)

internal data class ProfileMonthRow(
    val kind: Int,
    val rowKey: String,
    val name: String?,
    val extra: String?,
    val postCount: Int,
    val rating: Int?,
)

@Dao
internal interface ProfileDao {
    @Query(
        """
        SELECT (SELECT name FROM profile WHERE singleton = 1) AS ownerName,
            (SELECT COUNT(*) FROM entry) AS postCount,
            (SELECT COUNT(*) FROM (SELECT DISTINCT local_day FROM entry)) AS activeDays,
            (SELECT COUNT(*) FROM entry WHERE bookmarked_ms IS NOT NULL) AS bookmarkCount,
            (
                WITH RECURSIVE streak(day, days) AS (
                    SELECT CASE WHEN EXISTS (SELECT 1 FROM entry WHERE local_day = :today)
                        THEN :today ELSE date(:today, '-1 day') END, 0
                    UNION ALL
                    SELECT date(streak.day, '-1 day'), streak.days + 1 FROM streak
                    WHERE EXISTS (SELECT 1 FROM entry WHERE local_day = streak.day)
                )
                SELECT MAX(days) FROM streak
            ) AS currentStreak
    """,
    )
    fun observeOverview(today: String): Flow<ProfileOverviewRow>

    @Query(
        """
        SELECT kind, rowKey, name, extra, postCount, rating
        FROM (
            WITH monthEntries AS (
                SELECT id, local_day, mood FROM entry WHERE local_day BETWEEN :first AND :last
            )
            SELECT 0 AS kind, local_day AS rowKey, NULL AS name, NULL AS extra,
                COUNT(*) AS postCount, NULL AS rating, local_day AS sortKey
            FROM monthEntries GROUP BY local_day
            UNION ALL
            SELECT 1, person.id, person.handle, person.display_name,
                COUNT(DISTINCT monthEntries.id), NULL, person.handle_key
            FROM monthEntries JOIN mention ON mention.entry_id = monthEntries.id
                JOIN person ON person.id = mention.person_id
            GROUP BY person.id
            UNION ALL
            SELECT 2, tag.id, tag.name, tag.emoji, COUNT(*), NULL, tag.name_key
            FROM monthEntries JOIN entry_tag ON entry_tag.entry_id = monthEntries.id
                JOIN tag ON tag.id = entry_tag.tag_id
            GROUP BY tag.id
            UNION ALL
            SELECT 3, '', NULL, NULL, COUNT(*), mood, ''
            FROM monthEntries WHERE mood IS NOT NULL GROUP BY mood
        )
        ORDER BY kind, CASE WHEN kind IN (1, 2) THEN postCount END DESC, sortKey, rowKey, rating
    """,
    )
    fun observeMonth(
        first: String,
        last: String,
    ): Flow<List<ProfileMonthRow>>
}
