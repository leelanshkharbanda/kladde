package com.kladde.app.database

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import com.kladde.app.feed.FeedDao
import com.kladde.app.media.MediaKeysetEntity
import com.kladde.app.media.MediaRepository
import com.kladde.app.media.MediaStorageDao
import com.kladde.app.media.MediaThumbnailEntity
import com.kladde.app.mooddetail.MoodDao
import com.kladde.app.notes.NoteDraft
import com.kladde.app.notes.NotesDao
import com.kladde.app.notes.NotesRepository
import com.kladde.app.notes.noteDraftMigration
import com.kladde.app.people.PeopleDao
import com.kladde.app.profile.ProfileDao
import com.kladde.app.tags.TagReadDao
import com.kladde.app.vault.VaultDataMissingException
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSchemaTooNewException
import com.kladde.app.vault.VaultSession
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.Closeable
import java.io.File

@Database(
    entities = [
        EntryEntity::class,
        EntryPlaceEntity::class,
        DraftEntity::class,
        DraftMediaEntity::class,
        CaptureReceiptEntity::class,
        MediaEntity::class,
        MediaKeysetEntity::class,
        MediaThumbnailEntity::class,
        EntryMediaEntity::class,
        TranscriptEntity::class,
        ProfileEntity::class,
        PersonEntity::class,
        MentionEntity::class,
        NoteCategoryEntity::class,
        PersonNoteEntity::class,
        NoteDraft::class,
        TagEntity::class,
        EntryTagEntity::class,
        TagSpanEntity::class,
        VisitEntity::class,
        ReminderEntity::class,
        SearchMapEntity::class,
        EntryFtsEntity::class,
        VaultPreferenceEntity::class,
    ],
    version = KladdeDatabase.CURRENT_VERSION,
    exportSchema = true,
    autoMigrations = [AutoMigration(from = 1, to = 2)],
)
abstract class KladdeDatabase : RoomDatabase() {
    abstract fun entryDao(): EntryDao

    internal abstract fun feedDao(): FeedDao

    internal abstract fun moodDao(): MoodDao

    abstract fun entryPlaceDao(): EntryPlaceDao

    abstract fun draftDao(): DraftDao

    abstract fun captureReceiptDao(): CaptureReceiptDao

    abstract fun mediaDao(): MediaDao

    internal abstract fun mediaStorageDao(): MediaStorageDao

    lateinit var media: MediaRepository
        internal set

    abstract fun peopleDao(): ProfileAndPeopleDao

    internal abstract fun noteQueries(): NotesDao

    internal lateinit var notes: NotesRepository

    internal abstract fun peopleQueries(): PeopleDao

    internal abstract fun profileDao(): ProfileDao

    abstract fun tagDao(): TagDao

    internal abstract fun tagReadDao(): TagReadDao

    abstract fun daySourceDao(): DaySourceDao

    abstract fun searchDao(): SearchDao

    abstract fun preferenceDao(): VaultPreferenceDao

    companion object {
        const val CURRENT_VERSION = 4
        const val DEFAULT_DB_PREFIX = "kladde_vault_"

        fun fileNameForGeneration(generationId: String): String = "$DEFAULT_DB_PREFIX$generationId.db"
    }
}

object KladdeDatabaseFactory {
    private object NativeLibrary {
        init {
            System.loadLibrary("sqlcipher")
        }
    }

    internal fun ensureNativeLoaded() {
        NativeLibrary
    }

    suspend fun openForSession(
        context: Context,
        session: VaultSession,
        mode: VaultOpenMode,
    ): KladdeDatabase {
        val appContext = context.applicationContext
        val dbName = KladdeDatabase.fileNameForGeneration(session.generationId)
        val file = appContext.getDatabasePath(dbName)
        val key = session.copyDbKey()
        var database: KladdeDatabase? = null
        var registered = false
        try {
            ensureNativeLoaded()
            when (mode) {
                VaultOpenMode.CREATE -> check(!file.exists()) { "Vault database already exists" }
                VaultOpenMode.EXISTING -> verifyExisting(file, key)
            }

            val opened =
                Room
                    .databaseBuilder(appContext, KladdeDatabase::class.java, dbName)
                    .addMigrations(PlacementMigration, noteDraftMigration)
                    .openHelperFactory { config ->
                        VaultOpenHelper(SupportOpenHelperFactory(key).create(config))
                    }.setQueryCoroutineContext(session.scope.coroutineContext)
                    .addCallback(
                        object : RoomDatabase.Callback() {
                            override fun onOpen(db: SupportSQLiteDatabase) {
                                db.setForeignKeyConstraintsEnabled(true)
                                // Reclaim file bytes only after ownership deletion survives a power loss.
                                db.execSQL("PRAGMA synchronous = FULL")
                                // Keep temp B-trees in RAM (avoids plaintext temp spill on flash) and
                                // expand SQLCipher's page cache to cut repeated AES/HMAC page decrypts.
                                db.execSQL("PRAGMA temp_store = MEMORY")
                                db.execSQL("PRAGMA cache_size = -8000")
                            }
                        },
                    ).build()
            database = opened
            // Room builds lazily. Do not publish the vault until the schema has opened.
            opened.openHelper.writableDatabase
            session.registerDatabase(Closeable { closeAndClear(opened, key) })
            registered = true
            opened.media = MediaRepository.openForSession(appContext, opened, session)
            opened.notes = NotesRepository(opened, opened.noteQueries(), session)
            check(session.isOpen) { "Vault session is closed" }
            return opened
        } catch (error: Exception) {
            if (registered) session.close()
            throw error
        } finally {
            if (!registered) closeAndClear(database, key)
        }
    }

    private fun verifyExisting(
        file: File,
        key: ByteArray,
    ) {
        if (!file.isFile || file.length() == 0L) throw VaultDataMissingException()
        // Reject future versions before the writable helper can touch the database.
        SQLiteDatabase.openDatabase(file.path, key, null, SQLiteDatabase.OPEN_READONLY, null).use {
            val version = it.version
            if (version > KladdeDatabase.CURRENT_VERSION) throw VaultSchemaTooNewException()
            check(version > 0) { "Vault database has no journal schema" }
        }
    }

    private fun closeAndClear(
        db: KladdeDatabase?,
        key: ByteArray,
    ) {
        try {
            db?.close()
        } finally {
            key.fill(0)
        }
    }
}

private class VaultOpenHelper(
    private val helper: SupportSQLiteOpenHelper,
) : SupportSQLiteOpenHelper by helper {
    private var closed = false

    override val writableDatabase: SupportSQLiteDatabase
        get() =
            synchronized(this) {
                check(!closed) { "Vault database is closed" }
                helper.writableDatabase
            }

    override val readableDatabase: SupportSQLiteDatabase
        get() = writableDatabase

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            helper.close()
        }
    }
}
