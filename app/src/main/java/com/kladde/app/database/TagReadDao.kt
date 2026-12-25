package com.kladde.app.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

internal data class TagOptionRow(
    val id: String,
    val name: String,
    val nameKey: String,
    val emoji: String?,
)

internal data class TagDirectoryRow(
    @Embedded(prefix = "tag_") val tag: TagOptionRow,
    val postCount: Int,
)

internal data class TagDetailRow(
    @Embedded(prefix = "tag_") val tag: TagOptionRow,
    val activityDay: String?,
    val postCount: Int?,
    @Embedded val entry: EntryEntity?,
)

@Dao
internal interface TagReadDao {
    @Query(
        """
        SELECT tag.id AS tag_id, tag.name AS tag_name,
               tag.name_key AS tag_nameKey, tag.emoji AS tag_emoji,
               COUNT(link.entry_id) AS postCount
        FROM tag LEFT JOIN entry_tag AS link ON link.tag_id = tag.id
        GROUP BY tag.id
        ORDER BY tag.name COLLATE NOCASE, tag.id
    """,
    )
    fun observeDirectory(): Flow<List<TagDirectoryRow>>

    // Count rows carry no entry ID. Only the bounded page can pull entry bodies.
    // Android's connection routing uses the leading SQL verb before SQLite prepares the query.
    @Query(
        """
        SELECT tag.id AS tag_id, tag.name AS tag_name,
               tag.name_key AS tag_nameKey, tag.emoji AS tag_emoji,
               stream.activityDay, stream.postCount, post.*
        FROM tag CROSS JOIN (
            WITH activity AS (
                SELECT post.local_day AS day, COUNT(*) AS count
                FROM entry_tag AS link JOIN entry AS post ON post.id = link.entry_id
                WHERE link.tag_id = :tagId AND post.local_day >= :start AND post.local_day < :endExclusive
                GROUP BY post.local_day
            ),
            page AS (
                SELECT post.id
                FROM entry_tag AS link JOIN entry AS post ON post.id = link.entry_id
                WHERE link.tag_id = :tagId
                    AND (:beforeDay IS NULL OR (post.local_day, post.occurred_ms, post.id) < (:beforeDay, :beforeMs, :beforeId))
                ORDER BY post.local_day DESC, post.occurred_ms DESC, post.id DESC
                LIMIT :limit
            )
            SELECT 0 AS rowKind, NULL AS activityDay, NULL AS postCount, NULL AS postId
            UNION ALL SELECT 1, day, count, NULL FROM activity
            UNION ALL SELECT 2, NULL, NULL, id FROM page
        ) AS stream LEFT JOIN entry AS post ON post.id = stream.postId
        WHERE tag.id = :tagId
        ORDER BY stream.rowKind, stream.activityDay, post.local_day DESC, post.occurred_ms DESC, post.id DESC
    """,
    )
    fun observeDetailAll(
        tagId: String,
        start: String,
        endExclusive: String,
        beforeDay: String?,
        beforeMs: Long?,
        beforeId: String?,
        limit: Int,
    ): Flow<List<TagDetailRow>>

    @Query(
        """
        SELECT tag.id AS tag_id, tag.name AS tag_name,
               tag.name_key AS tag_nameKey, tag.emoji AS tag_emoji,
               stream.activityDay, stream.postCount, post.*
        FROM tag CROSS JOIN (
            WITH activity AS (
                SELECT post.local_day AS day, COUNT(*) AS count
                FROM entry_tag AS link JOIN entry AS post ON post.id = link.entry_id
                WHERE link.tag_id = :tagId AND post.local_day >= :start AND post.local_day < :endExclusive
                GROUP BY post.local_day
            ),
            page AS (
                SELECT post.id
                FROM entry AS post
                WHERE post.local_day = :selectedDay
                    AND EXISTS (SELECT 1 FROM entry_tag AS link WHERE link.entry_id = post.id AND link.tag_id = :tagId)
                    AND (:beforeDay IS NULL OR (post.local_day, post.occurred_ms, post.id) < (:beforeDay, :beforeMs, :beforeId))
                ORDER BY post.occurred_ms DESC, post.id DESC
                LIMIT :limit
            )
            SELECT 0 AS rowKind, NULL AS activityDay, NULL AS postCount, NULL AS postId
            UNION ALL SELECT 1, day, count, NULL FROM activity
            UNION ALL SELECT 2, NULL, NULL, id FROM page
        ) AS stream LEFT JOIN entry AS post ON post.id = stream.postId
        WHERE tag.id = :tagId
        ORDER BY stream.rowKind, stream.activityDay, post.local_day DESC, post.occurred_ms DESC, post.id DESC
    """,
    )
    fun observeDetailForDay(
        tagId: String,
        start: String,
        endExclusive: String,
        selectedDay: String,
        beforeDay: String?,
        beforeMs: Long?,
        beforeId: String?,
        limit: Int,
    ): Flow<List<TagDetailRow>>

    fun observeDetail(
        tagId: String,
        start: String,
        endExclusive: String,
        selectedDay: String?,
        beforeDay: String?,
        beforeMs: Long?,
        beforeId: String?,
        limit: Int,
    ): Flow<List<TagDetailRow>> =
        if (selectedDay == null) {
            observeDetailAll(tagId, start, endExclusive, beforeDay, beforeMs, beforeId, limit)
        } else {
            observeDetailForDay(tagId, start, endExclusive, selectedDay, beforeDay, beforeMs, beforeId, limit)
        }
}
