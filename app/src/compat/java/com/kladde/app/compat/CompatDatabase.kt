package com.kladde.app.compat

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase

@Entity(tableName = "compat_entry")
data class CompatEntryEntity(
    @PrimaryKey(autoGenerate = true) val rowid: Int = 0,
    val content: String,
)

@Fts4(
    contentEntity = CompatEntryEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61,
)
@Entity(tableName = "compat_entry_fts")
data class CompatEntryFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowid: Int,
    val content: String,
)

@Dao
interface CompatDao {
    @Insert
    suspend fun insert(entry: CompatEntryEntity): Long

    @Query("SELECT COUNT(*) FROM compat_entry")
    suspend fun count(): Int

    @Query("SELECT content FROM compat_entry WHERE rowid = :id")
    suspend fun getById(id: Long): String?

    @Query(
        """
        SELECT e.content FROM compat_entry e
        JOIN compat_entry_fts f ON e.rowid = f.rowid
        WHERE compat_entry_fts MATCH :query
        """,
    )
    suspend fun search(query: String): List<String>
}

@Database(
    entities = [CompatEntryEntity::class, CompatEntryFtsEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class CompatDatabase : RoomDatabase() {
    abstract fun dao(): CompatDao
}
