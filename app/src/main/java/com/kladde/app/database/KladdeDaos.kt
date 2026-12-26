package com.kladde.app.database

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

data class AnniversaryPostRow(
    val day: String,
    val id: String,
    val preview: String,
    val count: Int,
)

// Outer SELECT ensures Android's SQLite connection router dispatches reads to the WAL reader pool.
internal const val ANNIVERSARY_POSTS_SQL = """
SELECT day, id, preview, count FROM (
    WITH RECURSIVE years(y, max_y) AS (
        SELECT CAST(substr(min_day, 1, 4) AS INTEGER),
               CAST(substr(:currentYearStart, 1, 4) AS INTEGER) - 1
          FROM (
              SELECT local_day AS min_day
                FROM entry
               WHERE local_day >= '0001-01-01' AND local_day < :currentYearStart
               ORDER BY local_day ASC
               LIMIT 1
          )
         WHERE CAST(substr(min_day, 1, 4) AS INTEGER) <= CAST(substr(:currentYearStart, 1, 4) AS INTEGER) - 1
        UNION ALL
        SELECT y + 1, max_y FROM years WHERE y < max_y
    ),
    matched AS (
        SELECT e.id, e.local_day,
               COUNT(*) OVER (PARTITION BY e.local_day) AS post_count,
               ROW_NUMBER() OVER (PARTITION BY e.local_day ORDER BY e.occurred_ms ASC, e.id ASC) AS preview_order
          FROM years CROSS JOIN entry AS e
         WHERE e.local_day = printf('%04d-%s', years.y, :monthDay)
    )
    SELECT matched.local_day AS day, entry.id AS id, substr(entry.body, 1, 240) AS preview,
           matched.post_count AS count, matched.preview_order AS preview_order
      FROM matched CROSS JOIN entry ON entry.id = matched.id
     WHERE matched.preview_order <= 3
)
ORDER BY day DESC, preview_order ASC
"""

@Dao
interface EntryDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: EntryEntity)

    @Update
    suspend fun update(entry: EntryEntity)

    @Query("SELECT * FROM entry WHERE id = :id")
    suspend fun getById(id: String): EntryEntity?

    @Query(
        """
        SELECT e.*, p.label AS placeLabel, p.lat_e7 AS placeLatE7, p.lon_e7 AS placeLonE7,
               p.source AS placeSource, p.accuracy_m AS placeAccuracyM,
               link.media_id AS attachmentId, m.kind AS attachmentKind, m.duration_ms AS attachmentDurationMs
        FROM entry AS e
        LEFT JOIN entry_place AS p ON p.entry_id = e.id
        LEFT JOIN entry_media AS link ON link.entry_id = e.id
        LEFT JOIN media AS m ON m.id = link.media_id
        WHERE e.id = :id ORDER BY link.position
    """,
    )
    suspend fun readDetail(id: String): List<EntryDetailRow>

    @Query("SELECT * FROM entry WHERE id = :id")
    fun observeById(id: String): Flow<EntryEntity?>

    @Query("SELECT * FROM entry ORDER BY local_day DESC, occurred_ms DESC, id DESC")
    fun observeFeed(): Flow<List<EntryEntity>>

    @Query("SELECT * FROM entry ORDER BY local_day DESC, occurred_ms DESC, id DESC LIMIT :limit")
    suspend fun getFeedPage(limit: Int): List<EntryEntity>

    @Query(
        """
        SELECT * FROM entry
        WHERE (local_day, occurred_ms, id) < (:lastDay, :lastOccurredMs, :lastId)
        ORDER BY local_day DESC, occurred_ms DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun getFeedPageAfter(
        lastDay: String,
        lastOccurredMs: Long,
        lastId: String,
        limit: Int,
    ): List<EntryEntity>

    @Query("SELECT * FROM entry WHERE local_day = :localDay ORDER BY occurred_ms ASC, id ASC")
    fun observeDay(localDay: String): Flow<List<EntryEntity>>

    @Query("SELECT * FROM entry WHERE local_day = :localDay ORDER BY occurred_ms ASC, id ASC")
    suspend fun getDayEntries(localDay: String): List<EntryEntity>

    @Query("SELECT * FROM entry WHERE parent_id = :rootId ORDER BY occurred_ms ASC, id ASC")
    fun observeReplies(rootId: String): Flow<List<EntryEntity>>

    @Query("SELECT * FROM entry WHERE parent_id = :rootId ORDER BY occurred_ms ASC, id ASC")
    suspend fun getReplies(rootId: String): List<EntryEntity>

    @Query(
        """
        WITH thread_root AS (SELECT COALESCE(parent_id, id) AS id FROM entry WHERE id = :entryId)
        SELECT * FROM entry
        WHERE id = (SELECT id FROM thread_root) OR parent_id = (SELECT id FROM thread_root)
        ORDER BY occurred_ms ASC, id ASC
    """,
    )
    fun observeThread(entryId: String): Flow<List<EntryEntity>>

    @Query("SELECT * FROM entry WHERE bookmarked_ms IS NOT NULL ORDER BY bookmarked_ms DESC, id DESC")
    fun observeBookmarks(): Flow<List<EntryEntity>>

    @Query("UPDATE entry SET bookmarked_ms = :bookmarkedMs, updated_ms = :updatedMs WHERE id = :id")
    suspend fun setBookmark(
        id: String,
        bookmarkedMs: Long?,
        updatedMs: Long,
    )

    @Query("DELETE FROM entry WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("SELECT COUNT(*) FROM entry")
    suspend fun countAll(): Int

    @Query("SELECT DISTINCT local_day FROM entry ORDER BY local_day DESC")
    suspend fun getAllPopulatedDaysDesc(): List<String>

    @Query(ANNIVERSARY_POSTS_SQL)
    suspend fun getOnThisDayEntries(
        monthDay: String,
        currentYearStart: String,
    ): List<AnniversaryPostRow>

    @Query("SELECT * FROM entry WHERE local_day BETWEEN :startDay AND :endDay ORDER BY local_day ASC, occurred_ms ASC, id ASC")
    suspend fun getEntriesInRange(
        startDay: String,
        endDay: String,
    ): List<EntryEntity>

    @Query("SELECT * FROM entry")
    suspend fun getAll(): List<EntryEntity>
}

data class EntryDetailRow(
    @Embedded val entry: EntryEntity,
    val placeLabel: String?,
    val placeLatE7: Int?,
    val placeLonE7: Int?,
    val placeSource: String?,
    val placeAccuracyM: Float?,
    val attachmentId: String?,
    val attachmentKind: String?,
    val attachmentDurationMs: Long?,
)

data class PlacedEntryRow(
    val entryId: String,
    val body: String,
    val localDay: String,
    val latE7: Int?,
    val lonE7: Int?,
    val placeLabel: String?,
    val accuracyM: Float?,
    val photoMediaId: String?,
)

data class NamedPlaceRow(
    val entryId: String,
    val localDay: String,
    val occurredMs: Long,
    val label: String,
)

@Dao
interface EntryPlaceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(place: EntryPlaceEntity)

    @Query("SELECT * FROM entry_place WHERE entry_id = :entryId")
    suspend fun getByEntryId(entryId: String): EntryPlaceEntity?

    @Query("SELECT * FROM entry_place WHERE entry_id = :entryId")
    fun observeByEntryId(entryId: String): Flow<EntryPlaceEntity?>

    @Query("DELETE FROM entry_place WHERE entry_id = :entryId")
    suspend fun deleteByEntryId(entryId: String)

    @Query("SELECT * FROM entry_place")
    suspend fun getAll(): List<EntryPlaceEntity>

    @Query(
        """SELECT p.* FROM entry_place p JOIN entry e ON e.id = p.entry_id
        WHERE e.local_day = :localDay AND p.lat_e7 IS NOT NULL AND p.lon_e7 IS NOT NULL
        ORDER BY e.occurred_ms, e.id""",
    )
    suspend fun weatherPlaces(localDay: String): List<EntryPlaceEntity>

    @Query(
        """
        SELECT e.id AS entryId, e.body AS body, e.local_day AS localDay,
               p.lat_e7 AS latE7, p.lon_e7 AS lonE7, p.label AS placeLabel, p.accuracy_m AS accuracyM,
               m.id AS photoMediaId
        FROM entry AS e
        JOIN entry_place AS p ON p.entry_id = e.id
        LEFT JOIN entry_media AS link ON link.entry_id = e.id
        LEFT JOIN media AS m ON m.id = link.media_id AND m.kind = 'image'
        WHERE p.lat_e7 IS NOT NULL AND p.lon_e7 IS NOT NULL
        ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC, link.position ASC
    """,
    )
    suspend fun getJournalPlacedEntries(): List<PlacedEntryRow>

    @Query(
        """
        SELECT e.id AS entryId, e.body AS body, e.local_day AS localDay,
               p.lat_e7 AS latE7, p.lon_e7 AS lonE7, p.label AS placeLabel, p.accuracy_m AS accuracyM,
               m.id AS photoMediaId
        FROM entry AS e
        JOIN entry_place AS p ON p.entry_id = e.id
        LEFT JOIN entry_media AS link ON link.entry_id = e.id
        LEFT JOIN media AS m ON m.id = link.media_id AND m.kind = 'image'
        WHERE e.local_day BETWEEN :firstDay AND :lastDay AND p.lat_e7 IS NOT NULL AND p.lon_e7 IS NOT NULL
        ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC, link.position ASC
    """,
    )
    suspend fun getMonthPlacedEntries(
        firstDay: String,
        lastDay: String,
    ): List<PlacedEntryRow>

    @Query(
        """
        SELECT e.id AS entryId, e.body AS body, e.local_day AS localDay,
               p.lat_e7 AS latE7, p.lon_e7 AS lonE7, p.label AS placeLabel, p.accuracy_m AS accuracyM,
               m.id AS photoMediaId
        FROM entry AS e
        JOIN entry_place AS p ON p.entry_id = e.id
        LEFT JOIN entry_media AS link ON link.entry_id = e.id
        LEFT JOIN media AS m ON m.id = link.media_id AND m.kind = 'image'
        WHERE e.local_day = :localDay AND p.lat_e7 IS NOT NULL AND p.lon_e7 IS NOT NULL
        ORDER BY e.occurred_ms DESC, e.id DESC, link.position ASC
    """,
    )
    suspend fun getDayPlacedEntries(localDay: String): List<PlacedEntryRow>

    @Query(
        """
        SELECT e.id AS entryId, e.body AS body, e.local_day AS localDay,
               p.lat_e7 AS latE7, p.lon_e7 AS lonE7, p.label AS placeLabel, p.accuracy_m AS accuracyM,
               m.id AS photoMediaId
        FROM entry AS e
        JOIN entry_place AS p ON p.entry_id = e.id
        LEFT JOIN entry_media AS link ON link.entry_id = e.id
        LEFT JOIN media AS m ON m.id = link.media_id AND m.kind = 'image'
        WHERE e.id = :entryId AND p.lat_e7 IS NOT NULL AND p.lon_e7 IS NOT NULL
        ORDER BY link.position ASC
    """,
    )
    suspend fun getEntryPlacedRows(entryId: String): List<PlacedEntryRow>

    // Text-only saved names are list rows, never spatial points. Only the visible bounded page is read.
    @Query(
        """
        SELECT e.id AS entryId, e.local_day AS localDay, e.occurred_ms AS occurredMs, p.label AS label
        FROM entry AS e JOIN entry_place AS p ON p.entry_id = e.id
        WHERE p.lat_e7 IS NULL AND p.lon_e7 IS NULL AND p.label IS NOT NULL AND length(trim(p.label)) > 0
          AND e.local_day BETWEEN :firstDay AND :lastDay
          AND (e.local_day, e.occurred_ms, e.id) < (:beforeDay, :beforeMs, :beforeId)
        ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC
        LIMIT :limit
    """,
    )
    suspend fun getNamedPlacePage(
        firstDay: String,
        lastDay: String,
        beforeDay: String,
        beforeMs: Long,
        beforeId: String,
        limit: Int,
    ): List<NamedPlaceRow>

    @Query(
        """
        SELECT e.id AS entryId, e.local_day AS localDay, e.occurred_ms AS occurredMs, p.label AS label
        FROM entry AS e JOIN entry_place AS p ON p.entry_id = e.id
        WHERE e.id = :entryId AND p.lat_e7 IS NULL AND p.lon_e7 IS NULL
          AND p.label IS NOT NULL AND length(trim(p.label)) > 0
    """,
    )
    suspend fun getNamedPlaceEntry(entryId: String): List<NamedPlaceRow>
}

internal const val REPLY_DRAFT_SLOT_PREFIX = "reply:"

data class ReplyDraftRow(
    @Embedded val draft: DraftEntity,
    val hasMedia: Boolean,
)

@Dao
interface DraftDao {
    @Upsert
    suspend fun upsert(draft: DraftEntity)

    @Update
    suspend fun update(draft: DraftEntity)

    @Query("SELECT * FROM draft WHERE slot = :slot")
    suspend fun getBySlot(slot: String): DraftEntity?

    @Query(
        """
        SELECT d.*, EXISTS(SELECT 1 FROM draft_media WHERE draft_id = d.id) AS hasMedia
        FROM entry AS opened
        JOIN entry AS root ON root.id = COALESCE(opened.parent_id, opened.id) AND root.parent_id IS NULL
        JOIN draft AS d ON d.slot = '$REPLY_DRAFT_SLOT_PREFIX' || root.id AND d.parent_id = root.id
        WHERE opened.id = :entryId
    """,
    )
    fun observeReplyDraftForEntry(entryId: String): Flow<ReplyDraftRow?>

    @Query("SELECT * FROM draft WHERE id = :id")
    suspend fun getById(id: String): DraftEntity?

    @Query("SELECT * FROM draft WHERE target_id = :entryId")
    suspend fun getDraftsTargeting(entryId: String): List<DraftEntity>

    @Query("SELECT * FROM draft WHERE target_id = :entryId OR parent_id = :entryId ORDER BY id")
    suspend fun getDraftsAffectedByEntry(entryId: String): List<DraftEntity>

    @Query("SELECT * FROM draft ORDER BY updated_ms DESC")
    suspend fun getAll(): List<DraftEntity>

    @Query("DELETE FROM draft WHERE slot = :slot")
    suspend fun deleteBySlot(slot: String)

    @Query("DELETE FROM draft WHERE id = :id")
    suspend fun deleteById(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertDraftMedia(links: List<DraftMediaEntity>)

    @Query("SELECT * FROM draft_media WHERE draft_id = :draftId ORDER BY position ASC")
    suspend fun getDraftMedia(draftId: String): List<DraftMediaEntity>

    @Query("DELETE FROM draft_media WHERE draft_id = :draftId")
    suspend fun clearDraftMedia(draftId: String)

    @Query("SELECT * FROM draft_media")
    suspend fun getAllDraftMedia(): List<DraftMediaEntity>
}

@Dao
interface CaptureReceiptDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(receipt: CaptureReceiptEntity): Long

    @Query("SELECT EXISTS(SELECT 1 FROM capture_receipt WHERE operation_id = :operationId)")
    suspend fun exists(operationId: String): Boolean

    @Query("DELETE FROM capture_receipt WHERE committed_ms < :cutoffMs")
    suspend fun pruneOlderThan(cutoffMs: Long)
}

data class LinkedPhotoMetadata(
    val entryId: String,
    val mediaId: String,
    val mime: String,
    val byteCount: Long,
)

@Dao
interface MediaDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(media: MediaEntity)

    @Query("SELECT * FROM media WHERE id = :id")
    suspend fun getById(id: String): MediaEntity?

    @Query("SELECT * FROM media WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<MediaEntity>

    @Query("SELECT * FROM media")
    suspend fun getAll(): List<MediaEntity>

    @Query("SELECT id FROM media")
    suspend fun getAllIds(): List<String>

    @Query("DELETE FROM media WHERE id = :id")
    suspend fun deleteById(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntryMedia(links: List<EntryMediaEntity>)

    @Query("DELETE FROM entry_media WHERE entry_id = :entryId")
    suspend fun clearEntryMedia(entryId: String)

    @Query("SELECT * FROM entry_media WHERE entry_id = :entryId ORDER BY position ASC")
    suspend fun getEntryMedia(entryId: String): List<EntryMediaEntity>

    @Query(
        """
        SELECT link.entry_id AS entryId, image.id AS mediaId, image.mime, image.byte_count AS byteCount
        FROM entry_media AS link JOIN media AS image ON image.id = link.media_id
        WHERE link.entry_id = :entryId AND link.media_id = :mediaId
          AND image.kind = 'image' AND image.purpose = 'attachment'
          AND image.mime IN ('image/jpeg', 'image/png', 'image/webp', 'image/avif', 'image/heic', 'image/heif')
          AND image.byte_count > 0 AND image.width_px > 0 AND image.height_px > 0 AND image.duration_ms IS NULL
        """,
    )
    suspend fun findLinkedPhoto(
        entryId: String,
        mediaId: String,
    ): LinkedPhotoMetadata?

    @Query(
        """
        SELECT image.* FROM draft_media AS link JOIN media AS image ON image.id = link.media_id
        WHERE link.draft_id = :draftId AND link.media_id = :mediaId
          AND image.kind = 'image' AND image.purpose = 'attachment'
          AND image.mime IN ('image/jpeg', 'image/png', 'image/webp', 'image/avif', 'image/heic', 'image/heif')
          AND image.byte_count > 0 AND image.width_px > 0 AND image.height_px > 0 AND image.duration_ms IS NULL
        """,
    )
    suspend fun findLinkedDraftImage(
        draftId: String,
        mediaId: String,
    ): MediaEntity?

    @Query("SELECT * FROM entry_media WHERE entry_id = :entryId ORDER BY position ASC")
    fun observeEntryMedia(entryId: String): Flow<List<EntryMediaEntity>>

    @Query("SELECT DISTINCT entry_id FROM entry_media WHERE media_id = :mediaId")
    suspend fun getEntriesUsingMedia(mediaId: String): List<String>

    @Query("SELECT * FROM entry_media")
    suspend fun getAllEntryMedia(): List<EntryMediaEntity>

    @Query(
        """
        SELECT COUNT(*) FROM (
            SELECT media_id FROM entry_media WHERE media_id = :mediaId
            UNION ALL
            SELECT media_id FROM draft_media WHERE media_id = :mediaId
            UNION ALL
            SELECT avatar_id AS media_id FROM profile WHERE avatar_id = :mediaId
            UNION ALL
            SELECT avatar_id AS media_id FROM person WHERE avatar_id = :mediaId
        )
        """,
    )
    suspend fun countReferences(mediaId: String): Int

    @Query(
        """
        SELECT id FROM media
        WHERE id NOT IN (SELECT media_id FROM entry_media)
          AND id NOT IN (SELECT media_id FROM draft_media)
          AND id NOT IN (SELECT avatar_id FROM profile WHERE avatar_id IS NOT NULL)
          AND id NOT IN (SELECT avatar_id FROM person WHERE avatar_id IS NOT NULL)
        """,
    )
    suspend fun findUnreferencedIds(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTranscript(transcript: TranscriptEntity)

    @Query("SELECT * FROM transcript WHERE media_id = :mediaId")
    suspend fun getTranscript(mediaId: String): TranscriptEntity?

    @Query("SELECT * FROM transcript WHERE media_id = :mediaId")
    fun observeTranscript(mediaId: String): Flow<TranscriptEntity?>

    @Query("SELECT * FROM transcript")
    suspend fun getAllTranscripts(): List<TranscriptEntity>

    @Query("DELETE FROM transcript WHERE media_id = :mediaId")
    suspend fun deleteTranscript(mediaId: String)
}

@Dao
interface ProfileAndPeopleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProfile(profile: ProfileEntity)

    @Query("SELECT * FROM profile WHERE singleton = 1")
    suspend fun getProfile(): ProfileEntity?

    @Query("SELECT * FROM profile WHERE singleton = 1")
    fun observeProfile(): Flow<ProfileEntity?>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertPerson(person: PersonEntity)

    @Update
    suspend fun updatePerson(person: PersonEntity)

    @Query("SELECT * FROM person WHERE id = :id")
    suspend fun getPersonById(id: String): PersonEntity?

    @Query("SELECT * FROM person WHERE id IN (:ids)")
    suspend fun getPeopleByIds(ids: List<String>): List<PersonEntity>

    @Query("SELECT * FROM person WHERE id = :id")
    fun observePersonById(id: String): Flow<PersonEntity?>

    @Query("SELECT * FROM person WHERE handle_key = :handleKey")
    suspend fun getPersonByHandleKey(handleKey: String): PersonEntity?

    @Query("SELECT * FROM person ORDER BY COALESCE(display_name, handle) COLLATE NOCASE ASC, handle ASC")
    fun observeAllPeople(): Flow<List<PersonEntity>>

    @Query("SELECT * FROM person")
    suspend fun getAllPeople(): List<PersonEntity>

    @Query("DELETE FROM person WHERE id = :id")
    suspend fun deletePersonById(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMentions(mentions: List<MentionEntity>)

    @Query("DELETE FROM mention WHERE entry_id = :entryId")
    suspend fun clearMentions(entryId: String)

    @Query("SELECT * FROM mention WHERE entry_id = :entryId ORDER BY start_u16 ASC")
    suspend fun getMentionsForEntry(entryId: String): List<MentionEntity>

    @Query("SELECT * FROM mention WHERE entry_id IN (:entryIds) ORDER BY entry_id ASC, start_u16 ASC")
    suspend fun getMentionsForEntries(entryIds: List<String>): List<MentionEntity>

    @Query("SELECT DISTINCT entry_id FROM mention WHERE person_id = :personId")
    suspend fun getEntryIdsMentioning(personId: String): List<String>

    @Query("SELECT * FROM mention")
    suspend fun getAllMentions(): List<MentionEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategory(category: NoteCategoryEntity)

    @Update
    suspend fun updateCategory(category: NoteCategoryEntity)

    @Query("SELECT * FROM note_category ORDER BY position ASC, name COLLATE NOCASE ASC")
    fun observeCategories(): Flow<List<NoteCategoryEntity>>

    @Query("SELECT * FROM note_category WHERE name_key = :nameKey")
    suspend fun getCategoryByKey(nameKey: String): NoteCategoryEntity?

    @Query("SELECT * FROM note_category")
    suspend fun getAllCategories(): List<NoteCategoryEntity>

    @Query("DELETE FROM note_category WHERE id = :id")
    suspend fun deleteCategoryById(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertNote(note: PersonNoteEntity)

    @Update
    suspend fun updateNote(note: PersonNoteEntity)

    @Query("SELECT * FROM person_note WHERE person_id = :personId ORDER BY updated_ms DESC, id ASC")
    fun observeNotesForPerson(personId: String): Flow<List<PersonNoteEntity>>

    @Query("SELECT COUNT(*) FROM person_note WHERE person_id = :personId")
    suspend fun countNotesForPerson(personId: String): Int

    @Query("SELECT * FROM person_note WHERE id = :id")
    suspend fun getNoteById(id: String): PersonNoteEntity?

    @Query("DELETE FROM person_note WHERE id = :id")
    suspend fun deleteNoteById(id: String)

    @Query("SELECT * FROM person_note")
    suspend fun getAllNotes(): List<PersonNoteEntity>
}

@Dao
interface TagDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTag(tag: TagEntity)

    @Update
    suspend fun updateTag(tag: TagEntity)

    @Query("SELECT * FROM tag WHERE id = :id")
    suspend fun getTagById(id: String): TagEntity?

    @Query("SELECT * FROM tag WHERE id = :id")
    fun observeTagById(id: String): Flow<TagEntity?>

    @Query("SELECT * FROM tag WHERE name_key = :nameKey")
    suspend fun getTagByKey(nameKey: String): TagEntity?

    @Query("SELECT * FROM tag ORDER BY name COLLATE NOCASE ASC")
    fun observeAllTags(): Flow<List<TagEntity>>

    @Query("SELECT * FROM tag")
    suspend fun getAllTags(): List<TagEntity>

    @Query("DELETE FROM tag WHERE id = :id")
    suspend fun deleteTagById(id: String)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertEntryTags(links: List<EntryTagEntity>)

    @Query("DELETE FROM entry_tag WHERE entry_id = :entryId")
    suspend fun clearEntryTags(entryId: String)

    @Query("SELECT * FROM entry_tag WHERE entry_id = :entryId ORDER BY position ASC")
    suspend fun getEntryTags(entryId: String): List<EntryTagEntity>

    @Query(
        """
        SELECT tag.* FROM tag JOIN entry_tag ON tag.id = entry_tag.tag_id
        WHERE entry_tag.entry_id = :entryId ORDER BY entry_tag.position
    """,
    )
    fun observeTagsForEntry(entryId: String): Flow<List<TagEntity>>

    @Query("SELECT DISTINCT entry_id FROM entry_tag WHERE tag_id = :tagId")
    suspend fun getEntryIdsForTag(tagId: String): List<String>

    @Query("SELECT * FROM entry_tag")
    suspend fun getAllEntryTags(): List<EntryTagEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTagSpans(spans: List<TagSpanEntity>)

    @Query("SELECT * FROM tag_span WHERE entry_id = :entryId ORDER BY start_u16 ASC")
    suspend fun getTagSpans(entryId: String): List<TagSpanEntity>

    @Query("SELECT * FROM tag_span WHERE entry_id IN (:entryIds) ORDER BY entry_id ASC, start_u16 ASC")
    suspend fun getTagSpansForEntries(entryIds: List<String>): List<TagSpanEntity>

    @Query("SELECT * FROM tag_span")
    suspend fun getAllTagSpans(): List<TagSpanEntity>
}

@Dao
interface DaySourceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVisit(visit: VisitEntity)

    @Query("SELECT * FROM visit WHERE start_ms < :endExclusiveMs AND end_ms > :startInclusiveMs ORDER BY start_ms ASC")
    suspend fun getVisitsOverlapping(
        startInclusiveMs: Long,
        endExclusiveMs: Long,
    ): List<VisitEntity>

    @Query("SELECT * FROM visit ORDER BY start_ms DESC")
    fun observeAllVisits(): Flow<List<VisitEntity>>

    @Query("SELECT * FROM visit")
    suspend fun getAllVisits(): List<VisitEntity>

    @Query("DELETE FROM visit")
    suspend fun clearAllVisits()

    @Query("DELETE FROM visit WHERE id = :id")
    suspend fun deleteVisitById(id: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminder(reminder: ReminderEntity)

    @Query("SELECT * FROM reminder ORDER BY minute ASC, id ASC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminder")
    suspend fun getAllReminders(): List<ReminderEntity>

    @Query("DELETE FROM reminder WHERE id = :id")
    suspend fun deleteReminderById(id: String)
}

@Dao
interface SearchDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMap(map: SearchMapEntity): Long

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertMaps(maps: List<SearchMapEntity>): List<Long>

    @Query("SELECT rowid FROM search_map WHERE entry_id = :entryId")
    suspend fun getRowId(entryId: String): Long?

    @Query("DELETE FROM search_map WHERE entry_id = :entryId")
    suspend fun deleteMapByEntryId(entryId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFts(fts: EntryFtsEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFtsAll(fts: List<EntryFtsEntity>)

    @Query("DELETE FROM entry_fts WHERE rowid = :rowid")
    suspend fun deleteFtsByRowId(rowid: Long)

    @Query("DELETE FROM entry_fts")
    suspend fun clearFts()

    @Query("DELETE FROM search_map")
    suspend fun clearMap()

    @Query(
        """
        SELECT m.entry_id FROM search_map m
        JOIN entry_fts f ON m.rowid = f.rowid
        JOIN entry e ON m.entry_id = e.id
        WHERE entry_fts MATCH :matchQuery
        ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC
        """,
    )
    suspend fun matchEntryIds(matchQuery: String): List<String>

    @Transaction
    suspend fun upsertDocument(
        entryId: String,
        content: String,
    ) {
        val existingRowId = getRowId(entryId)
        val rowId = existingRowId ?: insertMap(SearchMapEntity(entryId = entryId))
        upsertFts(EntryFtsEntity(rowid = rowId, content = content))
    }

    @Transaction
    suspend fun deleteDocument(entryId: String) {
        val rowId = getRowId(entryId) ?: return
        deleteFtsByRowId(rowId)
        deleteMapByEntryId(entryId)
    }
}

@Dao
interface VaultPreferenceDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(pref: VaultPreferenceEntity)

    @Query("SELECT value FROM vault_preference WHERE key = :key")
    suspend fun get(key: String): String?

    @Query("SELECT value FROM vault_preference WHERE key = :key")
    fun observe(key: String): Flow<String?>

    @Query("SELECT key FROM vault_preference WHERE value = :value")
    suspend fun keysWithValue(value: String): List<String>

    @Query("DELETE FROM vault_preference WHERE key = :key")
    suspend fun delete(key: String)
}
