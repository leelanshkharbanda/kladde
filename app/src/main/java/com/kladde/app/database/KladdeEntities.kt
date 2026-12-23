package com.kladde.app.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "entry",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["parent_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["local_day", "occurred_ms", "id"]),
        Index(value = ["parent_id", "occurred_ms", "id"]),
        Index(value = ["bookmarked_ms", "id"]),
        Index(value = ["mood", "local_day", "id"]),
    ],
)
data class EntryEntity(
    @PrimaryKey val id: String,
    val body: String,
    @ColumnInfo(name = "occurred_ms") val occurredMs: Long,
    @ColumnInfo(name = "zone_id") val zoneId: String,
    @ColumnInfo(name = "offset_sec") val offsetSec: Int,
    @ColumnInfo(name = "local_day") val localDay: String,
    val minute: Int,
    val mood: Int? = null,
    @ColumnInfo(name = "parent_id") val parentId: String? = null,
    @ColumnInfo(name = "bookmarked_ms") val bookmarkedMs: Long? = null,
    val revision: Int = 1,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
    @ColumnInfo(name = "manual_time", defaultValue = "0") val manualTime: Boolean = false,
    @ColumnInfo(name = "manual_place", defaultValue = "0") val manualPlace: Boolean = false,
)

@Entity(
    tableName = "entry_place",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class EntryPlaceEntity(
    @PrimaryKey @ColumnInfo(name = "entry_id") val entryId: String,
    @ColumnInfo(name = "lat_e7") val latE7: Int?,
    @ColumnInfo(name = "lon_e7") val lonE7: Int?,
    val label: String? = null,
    val source: String,
    @ColumnInfo(name = "accuracy_m") val accuracyM: Float? = null,
)

@Entity(
    tableName = "draft",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["target_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["parent_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["slot"], unique = true),
        Index(value = ["target_id"]),
        Index(value = ["parent_id"]),
    ],
)
data class DraftEntity(
    @PrimaryKey val id: String,
    val slot: String,
    @ColumnInfo(name = "target_id") val targetId: String? = null,
    @ColumnInfo(name = "base_revision") val baseRevision: Int? = null,
    @ColumnInfo(name = "parent_id") val parentId: String? = null,
    @ColumnInfo(name = "payload_version") val payloadVersion: Int,
    val payload: String,
    val revision: Int,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(tableName = "media")
data class MediaEntity(
    @PrimaryKey val id: String,
    val kind: String,
    val mime: String,
    @ColumnInfo(name = "byte_count") val byteCount: Long,
    @ColumnInfo(name = "width_px") val widthPx: Int? = null,
    @ColumnInfo(name = "height_px") val heightPx: Int? = null,
    @ColumnInfo(name = "duration_ms") val durationMs: Long? = null,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(defaultValue = "'attachment'") val purpose: String = "attachment",
    @ColumnInfo(name = "key_version", defaultValue = "1") val keyVersion: Int = 1,
)

@Entity(
    tableName = "draft_media",
    primaryKeys = ["draft_id", "position"],
    foreignKeys = [
        ForeignKey(
            entity = DraftEntity::class,
            parentColumns = ["id"],
            childColumns = ["draft_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["media_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["draft_id", "media_id"], unique = true),
        Index(value = ["media_id"]),
    ],
)
data class DraftMediaEntity(
    @ColumnInfo(name = "draft_id") val draftId: String,
    val position: Int,
    @ColumnInfo(name = "media_id") val mediaId: String,
)

@Entity(
    tableName = "entry_media",
    primaryKeys = ["entry_id", "position"],
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["media_id"],
            onDelete = ForeignKey.RESTRICT,
        ),
    ],
    indices = [
        Index(value = ["entry_id", "media_id"], unique = true),
        Index(value = ["media_id"]),
    ],
)
data class EntryMediaEntity(
    @ColumnInfo(name = "entry_id") val entryId: String,
    val position: Int,
    @ColumnInfo(name = "media_id") val mediaId: String,
)

@Entity(
    tableName = "transcript",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["media_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class TranscriptEntity(
    @PrimaryKey @ColumnInfo(name = "media_id") val mediaId: String,
    val state: String,
    val locale: String? = null,
    val engine: String? = null,
    val text: String? = null,
    @ColumnInfo(name = "attempt_id") val attemptId: String? = null,
    @ColumnInfo(name = "error_code") val errorCode: String? = null,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(tableName = "capture_receipt")
data class CaptureReceiptEntity(
    @PrimaryKey @ColumnInfo(name = "operation_id") val operationId: String,
    @ColumnInfo(name = "committed_ms") val committedMs: Long,
)

@Entity(
    tableName = "profile",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["avatar_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [Index(value = ["avatar_id"])],
)
data class ProfileEntity(
    @PrimaryKey val singleton: Int = 1,
    val name: String,
    @ColumnInfo(name = "avatar_id") val avatarId: String? = null,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(
    tableName = "person",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["avatar_id"],
            onDelete = ForeignKey.SET_NULL,
        ),
    ],
    indices = [
        Index(value = ["handle_key"], unique = true),
        Index(value = ["avatar_id"]),
    ],
)
data class PersonEntity(
    @PrimaryKey val id: String,
    val handle: String,
    @ColumnInfo(name = "handle_key") val handleKey: String,
    @ColumnInfo(name = "display_name") val displayName: String? = null,
    @ColumnInfo(name = "avatar_id") val avatarId: String? = null,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(
    tableName = "mention",
    primaryKeys = ["entry_id", "start_u16"],
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["person_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["person_id", "entry_id"]),
    ],
)
data class MentionEntity(
    @ColumnInfo(name = "entry_id") val entryId: String,
    @ColumnInfo(name = "start_u16") val startU16: Int,
    @ColumnInfo(name = "end_u16") val endU16: Int,
    @ColumnInfo(name = "person_id") val personId: String,
)

@Entity(
    tableName = "note_category",
    indices = [Index(value = ["name_key"], unique = true)],
)
data class NoteCategoryEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "name_key") val nameKey: String,
    val position: Int,
)

@Entity(
    tableName = "person_note",
    foreignKeys = [
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["person_id"],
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
        Index(value = ["person_id", "category_id", "updated_ms"]),
        Index(value = ["person_id", "id"], unique = true),
        Index(value = ["category_id"]),
    ],
)
data class PersonNoteEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "person_id") val personId: String,
    @ColumnInfo(name = "category_id") val categoryId: String? = null,
    val body: String,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(
    tableName = "tag",
    indices = [Index(value = ["name_key"], unique = true)],
)
data class TagEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "name_key") val nameKey: String,
    val emoji: String? = null,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(
    tableName = "entry_tag",
    primaryKeys = ["entry_id", "tag_id"],
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
        ForeignKey(
            entity = TagEntity::class,
            parentColumns = ["id"],
            childColumns = ["tag_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index(value = ["entry_id", "position"], unique = true),
        Index(value = ["tag_id", "entry_id"]),
    ],
)
data class EntryTagEntity(
    @ColumnInfo(name = "entry_id") val entryId: String,
    @ColumnInfo(name = "tag_id") val tagId: String,
    val position: Int,
    val picked: Int,
)

@Entity(
    tableName = "tag_span",
    primaryKeys = ["entry_id", "start_u16"],
    foreignKeys = [
        ForeignKey(
            entity = EntryTagEntity::class,
            parentColumns = ["entry_id", "tag_id"],
            childColumns = ["entry_id", "tag_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["entry_id", "tag_id"])],
)
data class TagSpanEntity(
    @ColumnInfo(name = "entry_id") val entryId: String,
    @ColumnInfo(name = "start_u16") val startU16: Int,
    @ColumnInfo(name = "end_u16") val endU16: Int,
    @ColumnInfo(name = "tag_id") val tagId: String,
)

@Entity(
    tableName = "visit",
    indices = [Index(value = ["start_ms", "end_ms"])],
)
data class VisitEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    @ColumnInfo(name = "zone_id") val zoneId: String,
    @ColumnInfo(name = "lat_e7") val latE7: Int,
    @ColumnInfo(name = "lon_e7") val lonE7: Int,
    @ColumnInfo(name = "accuracy_m") val accuracyM: Float,
    val label: String? = null,
)

@Entity(tableName = "reminder")
data class ReminderEntity(
    @PrimaryKey val id: String,
    val minute: Int,
    val weekdays: Int,
    val enabled: Int,
    val revision: Int,
    @ColumnInfo(name = "created_ms") val createdMs: Long,
    @ColumnInfo(name = "updated_ms") val updatedMs: Long,
)

@Entity(
    tableName = "search_map",
    foreignKeys = [
        ForeignKey(
            entity = EntryEntity::class,
            parentColumns = ["id"],
            childColumns = ["entry_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["entry_id"], unique = true)],
)
data class SearchMapEntity(
    @PrimaryKey(autoGenerate = true) val rowid: Long = 0,
    @ColumnInfo(name = "entry_id") val entryId: String,
)

@Fts4(tokenizer = FtsOptions.TOKENIZER_UNICODE61)
@Entity(tableName = "entry_fts")
data class EntryFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowid: Long,
    val content: String,
)

@Entity(tableName = "vault_preference")
data class VaultPreferenceEntity(
    @PrimaryKey val key: String,
    val value: String,
)
