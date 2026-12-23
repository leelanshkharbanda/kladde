package com.kladde.app.media

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.kladde.app.database.MediaEntity
import java.io.IOException
import java.io.InputStream

sealed interface MediaOwner {
    data class Entry(
        val id: String,
    ) : MediaOwner

    data class Draft(
        val id: String,
    ) : MediaOwner

    data object Profile : MediaOwner

    data class Person(
        val id: String,
    ) : MediaOwner
}

internal enum class MediaPurpose(
    val code: String,
) {
    ATTACHMENT("attachment"),
    AVATAR("avatar"),
    THUMBNAIL("thumbnail"),
}

sealed interface MediaReadResult {
    data class Ready(
        val stream: InputStream,
        val byteCount: Long,
    ) : MediaReadResult

    data class Unavailable(
        val reason: Reason,
    ) : MediaReadResult

    enum class Reason { NO_RECORD, MISSING_FILE, UNREADABLE, LOCKED }
}

data class MediaSnapshot<T>(
    val data: T,
    val mediaIds: Set<String>,
)

data class MediaReconciliation(
    val reclaimedFiles: Int,
    val unavailableIds: List<String>,
)

class UnavailableMediaException(
    val mediaId: String,
    val reason: MediaReadResult.Reason,
) : IOException("Media is unavailable")

class MediaSizeLimitException : IOException("Media exceeds its size limit")

class UnsupportedMediaTypeException : IOException("Unsupported or mismatched media type")

internal class DraftMediaClosedException : IOException("Draft is closed")

internal class PersonMissingException : IOException("Person does not exist")

@Entity(tableName = "media_keyset")
internal class MediaKeysetEntity(
    @PrimaryKey val version: Int,
    @ColumnInfo(name = "keyset_proto", typeAffinity = ColumnInfo.BLOB) val keysetProto: ByteArray,
)

@Entity(
    tableName = "media_thumbnail",
    foreignKeys = [
        ForeignKey(
            entity = MediaEntity::class,
            parentColumns = ["id"],
            childColumns = ["source_id"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index(value = ["object_id"], unique = true)],
)
internal data class MediaThumbnailEntity(
    @PrimaryKey @ColumnInfo(name = "source_id") val sourceId: String,
    @ColumnInfo(name = "object_id") val objectId: String,
    @ColumnInfo(name = "byte_count") val byteCount: Long,
    @ColumnInfo(name = "key_version") val keyVersion: Int,
)

@Dao
internal interface MediaStorageDao {
    @Query("SELECT * FROM media_keyset ORDER BY version DESC")
    suspend fun keysets(): List<MediaKeysetEntity>

    @Insert
    suspend fun insertKeyset(keyset: MediaKeysetEntity)

    @Query("SELECT * FROM media_thumbnail WHERE source_id = :id")
    suspend fun thumbnail(id: String): MediaThumbnailEntity?

    @Query("SELECT * FROM media_thumbnail")
    suspend fun thumbnails(): List<MediaThumbnailEntity>

    @Upsert
    suspend fun writeThumbnail(thumbnail: MediaThumbnailEntity)

    @Query("DELETE FROM media_thumbnail WHERE source_id = :id")
    suspend fun removeThumbnail(id: String)

    @Query("UPDATE profile SET avatar_id = :mediaId, updated_ms = :updatedMs WHERE singleton = 1")
    suspend fun setProfileAvatar(
        mediaId: String?,
        updatedMs: Long,
    ): Int

    @Query("UPDATE person SET avatar_id = :mediaId, updated_ms = :updatedMs WHERE id = :personId")
    suspend fun setPersonAvatar(
        personId: String,
        mediaId: String?,
        updatedMs: Long,
    ): Int
}
