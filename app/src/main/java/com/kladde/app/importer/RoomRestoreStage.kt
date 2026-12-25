package com.kladde.app.importer

import android.content.Context
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupManifest
import com.kladde.app.backup.backupRecordQueries
import com.kladde.app.composer.icuGraphemeBoundaries
import com.kladde.app.database.JournalRules
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaPurpose
import com.kladde.app.restore.RestoreCandidate
import com.kladde.app.restore.rememberRestoreVerification
import com.kladde.app.restore.verifyRestoredDatabase
import com.kladde.app.search.SearchIndex
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsFormat
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.InputStream
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicBoolean

internal class RoomRestoreStage private constructor(
    private val storage: DetachedRestoreContext,
    private val key: ByteArray,
    private var session: VaultSession,
    private var database: KladdeDatabase,
) : RestoreStage {
    private val closed = AtomicBoolean(false)
    private val pending = ArrayList<RestoreRecord>(STAGING_BATCH_SIZE)
    private var verified: BackupManifest? = null

    override suspend fun addRecord(
        collection: BackupCollection,
        value: JsonObject,
    ) {
        val record = RestoreRecord(collection, value)
        record.validate()
        pending.add(record)
        if (pending.size == STAGING_BATCH_SIZE) flush()
    }

    private suspend fun flush() {
        if (pending.isEmpty()) return
        currentCoroutineContext().ensureActive()
        database.withTransaction {
            val sql = database.openHelper.writableDatabase
            sql.compileStatement("INSERT INTO restore_records(kind,id,payload) VALUES(?,?,?)").use { insertRecord ->
                sql.compileStatement("INSERT OR IGNORE INTO restore_avatars(id) VALUES(?)").use { insertAvatar ->
                    pending.forEach { record ->
                        insertRecord.clearBindings()
                        insertRecord.bindString(1, record.kind.path)
                        insertRecord.bindString(2, record.identity())
                        insertRecord.bindString(3, record.row.toString())
                        insertRecord.executeInsert()
                        if (record.kind == BackupCollection.Profile || record.kind == BackupCollection.Person) {
                            record.textOrNull("avatar_id")?.let { avatarId ->
                                insertAvatar.clearBindings()
                                insertAvatar.bindString(1, avatarId)
                                insertAvatar.executeInsert()
                            }
                        }
                    }
                }
            }
        }
        pending.clear()
    }

    override suspend fun stageOriginal(
        id: String,
        source: InputStream,
    ) {
        flush()
        val sql = database.openHelper.writableDatabase
        val declaration =
            sql.query("SELECT payload FROM restore_records WHERE kind='media' AND id=?", arrayOf(id)).use { row ->
                if (!row.moveToFirst()) throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
                RestoreRecord(BackupCollection.Media, restoreJson.parseToJsonElement(row.getString(0)).jsonObject)
            }
        val purpose =
            if (sql.query("SELECT 1 FROM restore_avatars WHERE id=?", arrayOf(id)).use { it.moveToFirst() }) {
                MediaPurpose.AVATAR
            } else {
                MediaPurpose.ATTACHMENT
            }
        rejectUnless(purpose != MediaPurpose.AVATAR || declaration.text("kind") == "image")
        val entity =
            MediaEntity(
                id,
                declaration.text("kind"),
                declaration.text("mime"),
                declaration.long("byte_count"),
                declaration.numberOrNull("width_px")?.toInt(),
                declaration.numberOrNull("height_px")?.toInt(),
                declaration.numberOrNull("duration_ms"),
                declaration.long("created_ms"),
                purpose.code,
            )
        database.media.restoreDetachedOriginal(entity, source)
    }

    override suspend fun complete(manifest: BackupManifest): RestorePreview {
        flush()
        val scope = currentCoroutineContext()
        val opened = database
        opened.withTransaction {
            val sql = opened.openHelper.writableDatabase

            fun verify(q: String) = rejectUnless(!sql.query(q).use { it.moveToFirst() })
            verify("SELECT id FROM restore_records WHERE kind='media' EXCEPT SELECT id FROM media")
            verify("SELECT id FROM media EXCEPT SELECT id FROM restore_records WHERE kind='media'")
            sql.execSQL("PRAGMA defer_foreign_keys = ON")
            // Parent roots before replies, all rows bounded in encrypted restore_records until authentication.
            for (kind in importOrder) {
                var after = 0L
                val plan = if (kind == BackupCollection.Preferences) null else backupRecordQueries.getValue(kind)
                val insertStmt =
                    plan?.let {
                        val fields = it.fields()
                        val columns = fields.joinToString(",") { col -> col.first() }
                        val values = List(fields.size) { "?" }.joinToString(",")
                        sql.compileStatement("INSERT INTO ${it.table} ($columns) VALUES ($values)")
                    }
                try {
                    while (true) {
                        scope.ensureActive()
                        val rows =
                            sql
                                .query(
                                    "SELECT rowid,payload FROM restore_records WHERE kind=? AND rowid>? ORDER BY rowid LIMIT $IMPORT_PAGE_SIZE",
                                    arrayOf<Any?>(kind.path, after),
                                ).use { cursor ->
                                    buildList { while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1)) }
                                }
                        if (rows.isEmpty()) break
                        for ((rowId, payload) in rows) {
                            val obj = restoreJson.parseToJsonElement(payload).jsonObject
                            if (kind == BackupCollection.Preferences) {
                                val prefs =
                                    restoreJson
                                        .decodeFromJsonElement(PortablePreferences.serializer(), obj)
                                        .copy(rememberLocationOnPost = false)
                                opened.preferenceDao().put(
                                    VaultPreferenceEntity(SettingsRepository.KEY_PORTABLE_PREFS, SettingsFormat.encode(prefs)),
                                )
                            } else {
                                val record = RestoreRecord(kind, obj)
                                val stmt = checkNotNull(insertStmt)
                                stmt.clearBindings()
                                val args = record.args()
                                for (index in args.indices) {
                                    val bindIndex = index + 1
                                    when (val arg = args[index]) {
                                        null -> stmt.bindNull(bindIndex)
                                        is Long -> stmt.bindLong(bindIndex, arg)
                                        is Int -> stmt.bindLong(bindIndex, arg.toLong())
                                        is Double -> stmt.bindDouble(bindIndex, arg)
                                        is String -> stmt.bindString(bindIndex, arg)
                                        else -> stmt.bindString(bindIndex, arg.toString())
                                    }
                                }
                                stmt.executeInsert()
                            }
                            after = rowId
                        }
                    }
                } finally {
                    insertStmt?.close()
                }
            }
            verify("PRAGMA foreign_key_check")
            verify("SELECT e.id FROM entry e JOIN entry p ON p.id=e.parent_id WHERE p.parent_id IS NOT NULL OR e.id=e.parent_id")
            verify(
                "SELECT d.id FROM draft d LEFT JOIN entry e ON e.id=d.parent_id WHERE d.parent_id IS NOT NULL AND e.parent_id IS NOT NULL",
            )
            verify(
                "SELECT t.media_id FROM transcript t JOIN media m ON t.media_id=m.id WHERE m.kind!='audio' OR NOT EXISTS(SELECT 1 FROM entry_media l WHERE l.media_id=m.id)",
            )
            verify(
                "SELECT m.id FROM media m JOIN restore_avatars a ON a.id=m.id WHERE EXISTS(SELECT 1 FROM entry_media l WHERE l.media_id=m.id UNION ALL SELECT 1 FROM draft_media d WHERE d.media_id=m.id)",
            )
            verify(
                "SELECT id FROM media WHERE id NOT IN (SELECT media_id FROM entry_media UNION SELECT media_id FROM draft_media UNION SELECT id FROM restore_avatars)",
            )
            verify(
                "SELECT e.id FROM entry e WHERE e.mood IS NULL AND trim(e.body)='' AND NOT EXISTS(SELECT 1 FROM entry_media l WHERE l.entry_id=e.id)",
            )
            listOf("entry_media" to "entry_id", "draft_media" to "draft_id", "entry_tag" to "entry_id").forEach { (table, owner) ->
                verify("SELECT $owner FROM $table GROUP BY $owner HAVING MIN(position)<>0 OR MAX(position)<>COUNT(*)-1")
            }
            sql.execSQL("DROP TABLE restore_records")
            sql.execSQL("DROP TABLE restore_avatars")
        }
        val entries = EntriesRepository(opened)
        val searchIndex = SearchIndex(opened)
        val peopleDao = opened.peopleDao()
        val tagDao = opened.tagDao()
        var last: com.kladde.app.database.EntryEntity? = null
        while (true) {
            scope.ensureActive()
            val page = entries.readPage(SPAN_PAGE_SIZE, last)
            if (page.isEmpty()) break
            val ids = page.map { it.id }
            val mentionsByEntry = peopleDao.getMentionsForEntries(ids).groupBy { it.entryId }
            val tagSpansByEntry = tagDao.getTagSpansForEntries(ids).groupBy { it.entryId }
            for (entry in page) {
                val mentions = mentionsByEntry[entry.id].orEmpty()
                val tags = tagSpansByEntry[entry.id].orEmpty()
                if (mentions.isEmpty() && tags.isEmpty()) continue
                val spans =
                    ArrayList<IntRange>(mentions.size + tags.size).apply {
                        mentions.forEach { add(it.startU16 until it.endU16) }
                        tags.forEach { add(it.startU16 until it.endU16) }
                    }
                JournalRules.validateNonOverlappingSpans(entry.body, spans)
                val boundary = icuGraphemeBoundaries(entry.body)
                rejectUnless(spans.all { boundary(it.first) && boundary(it.last + 1) })
            }
            last = page.last()
        }
        scope.ensureActive()
        opened.withTransaction { searchIndex.rebuildAll() }
        session.close()
        scope.ensureActive()
        session = VaultSession(storage.generation, key)
        database = KladdeDatabaseFactory.openForSession(storage, session, VaultOpenMode.EXISTING)
        verifyRestoredDatabase(database, manifest)
        rememberRestoreVerification(database, manifest)
        verified = manifest

        fun count(kind: BackupCollection) = manifest.collectionCounts.getOrElse(kind.path) { 0 }
        return RestorePreview(
            manifest.snapshotUtcMs,
            count(BackupCollection.Entry),
            count(BackupCollection.Draft),
            count(BackupCollection.Person),
            count(BackupCollection.PersonNote),
            count(BackupCollection.Tag),
            count(BackupCollection.Media),
        )
    }

    internal fun candidate(): RestoreCandidate? {
        val manifest = verified ?: return null
        return RestoreCandidate(
            storage = storage,
            expected = manifest,
            secret = session::copyDbKey,
            closeDetached = {
                database.openHelper.writableDatabase
                    .query("PRAGMA wal_checkpoint(TRUNCATE)")
                    .use { checkpoint -> check(checkpoint.moveToFirst() && checkpoint.getInt(0) == 0) }
                session.close()
            },
        )
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try {
            session.close()
        } finally {
            pending.clear()
            key.fill(0)
            DetachedRestoreContext.release(storage)
        }
    }

    companion object {
        private const val STAGING_BATCH_SIZE = 2048
        private const val IMPORT_PAGE_SIZE = 512
        private const val SPAN_PAGE_SIZE = 500
        private val importOrder =
            listOf(
                BackupCollection.Entry,
                BackupCollection.Place,
                BackupCollection.Draft,
                BackupCollection.DraftMedia,
                BackupCollection.EntryMedia,
                BackupCollection.Transcript,
                BackupCollection.Profile,
                BackupCollection.Person,
                BackupCollection.Mention,
                BackupCollection.NoteCategory,
                BackupCollection.PersonNote,
                BackupCollection.PersonNoteDraft,
                BackupCollection.Tag,
                BackupCollection.EntryTag,
                BackupCollection.TagSpan,
                BackupCollection.Visit,
                BackupCollection.Reminder,
                BackupCollection.Preferences,
            )

        suspend fun open(context: Context): RoomRestoreStage {
            val detached = DetachedRestoreContext.create(context)
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session = VaultSession(detached.generation, key)
            return try {
                val database = KladdeDatabaseFactory.openForSession(detached, session, VaultOpenMode.CREATE)
                val sql = database.openHelper.writableDatabase
                sql.execSQL("CREATE TABLE restore_records(kind TEXT NOT NULL, id TEXT NOT NULL, payload TEXT NOT NULL, UNIQUE(kind,id))")
                sql.execSQL("CREATE INDEX restore_records_kind ON restore_records(kind)")
                sql.execSQL("CREATE TABLE restore_avatars(id TEXT PRIMARY KEY NOT NULL)")
                RoomRestoreStage(detached, key, session, database)
            } catch (failure: Exception) {
                try {
                    session.close()
                } finally {
                    key.fill(0)
                    DetachedRestoreContext.release(detached)
                }
                throw failure
            }
        }
    }
}
