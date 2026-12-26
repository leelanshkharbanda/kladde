package com.kladde.app.database

import androidx.room.Dao
import androidx.room.Query

internal data class FeedDaySummary(
    val day: String,
    val entries: Int,
    val photos: Int,
)

internal data class FeedAttachmentCounts(
    val entryId: String,
    val photos: Int,
    val voiceNotes: Int,
    val other: Int,
)

internal data class FeedPhotoPreview(
    val entryId: String,
    val sourceId: String,
    val objectId: String,
)

internal data class FeedTag(
    val entryId: String,
    val tagId: String,
    val name: String,
    val emoji: String?,
)

internal data class FeedParentQuote(
    val replyId: String,
    val rootId: String,
    val body: String,
)

@Dao
internal interface FeedDao {
    @Query(
        """
        SELECT * FROM entry
        WHERE (local_day, occurred_ms, id) > (:day, :occurredMs, :id)
        ORDER BY local_day ASC, occurred_ms ASC, id ASC
        LIMIT :limit
        """,
    )
    suspend fun before(
        day: String,
        occurredMs: Long,
        id: String,
        limit: Int,
    ): List<EntryEntity>

    @Query("SELECT * FROM entry WHERE local_day = :day ORDER BY occurred_ms DESC, id DESC LIMIT 1")
    suspend fun firstOn(day: String): EntryEntity?

    @Query(
        """
        SELECT day.local_day AS day, COUNT(*) AS entries,
               (SELECT COUNT(*) FROM entry AS photo_entry
                JOIN entry_media AS attachment ON photo_entry.id = attachment.entry_id
                JOIN media ON media.id = attachment.media_id
                WHERE photo_entry.local_day = day.local_day AND media.kind = 'image') AS photos
        FROM entry AS day
        WHERE day.local_day IN (:days)
        GROUP BY day.local_day
        """,
    )
    suspend fun summaries(days: List<String>): List<FeedDaySummary>

    @Query(
        """
        SELECT reply.id AS replyId, root.id AS rootId, substr(root.body, 1, 160) AS body
        FROM entry AS reply JOIN entry AS root ON root.id = reply.parent_id
        WHERE reply.id IN (:replyIds) AND root.parent_id IS NULL
        """,
    )
    suspend fun parentQuotes(replyIds: List<String>): List<FeedParentQuote>

    @Query(
        """
        SELECT link.entry_id AS entryId,
               SUM(CASE WHEN media.kind = 'image' THEN 1 ELSE 0 END) AS photos,
               SUM(CASE WHEN media.kind = 'audio' THEN 1 ELSE 0 END) AS voiceNotes,
               SUM(CASE WHEN media.kind IS NULL OR media.kind NOT IN ('image', 'audio')
                   THEN 1 ELSE 0 END) AS other
        FROM entry_media AS link
        LEFT JOIN media ON media.id = link.media_id AND media.purpose = 'attachment'
        WHERE link.entry_id IN (:entryIds)
        GROUP BY link.entry_id
        """,
    )
    suspend fun attachmentCounts(entryIds: List<String>): List<FeedAttachmentCounts>

    @Query(
        """
        SELECT link.entry_id AS entryId, link.media_id AS sourceId, thumb.object_id AS objectId
        FROM entry_media AS link
        JOIN media AS image ON image.id = link.media_id AND image.kind = 'image' AND image.purpose = 'attachment'
        JOIN media_thumbnail AS thumb ON thumb.source_id = link.media_id
        WHERE link.entry_id IN (:entryIds)
          AND link.position = (
              SELECT MIN(first_link.position)
              FROM entry_media AS first_link JOIN media AS candidate ON candidate.id = first_link.media_id
              WHERE first_link.entry_id = link.entry_id AND candidate.kind = 'image' AND candidate.purpose = 'attachment'
          )
        """,
    )
    suspend fun photoPreviews(entryIds: List<String>): List<FeedPhotoPreview>

    @Query(
        """
        SELECT link.entry_id AS entryId, tag.id AS tagId, tag.name AS name, tag.emoji AS emoji
        FROM entry_tag AS link JOIN tag ON tag.id = link.tag_id
        WHERE link.entry_id IN (:entryIds)
        ORDER BY link.entry_id, link.position
        """,
    )
    suspend fun tags(entryIds: List<String>): List<FeedTag>
}
