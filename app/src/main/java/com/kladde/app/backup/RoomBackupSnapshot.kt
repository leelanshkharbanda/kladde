package com.kladde.app.backup

import android.content.Context
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteStatement
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.TranscriptState
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.inbox.RecordCommittedInlineReplies
import com.kladde.app.inbox.RecordCommittedVisits
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaSnapshot
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsFormat
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.Closeable
import java.io.IOException
import java.io.InputStream

/** K39 holds its shared capture queue until the backup establishes the committed Room cutoff. */
internal interface BackupCaptureBoundary {
    val pendingCount: StateFlow<Int?>

    /** Acquires the admission fence only when clean; release immediately after the first committed SQL read. */
    suspend fun beginReadySnapshot(): Closeable?

    suspend fun resolvePending()

    suspend fun refresh(): Int? = pendingCount.value
}

/**
 * Production backup capture boundary backed by the active vault generation's real K31/K39
 * [AndroidCaptureInboxHost] queue. Fails closed whenever capture state cannot be verified.
 */
internal class AndroidBackupCaptureBoundary(
    context: Context,
    private val database: KladdeDatabase,
    private val vault: VaultSession,
    private val visits: () -> RecordCommittedVisits?,
    private val inlineReplies: () -> RecordCommittedInlineReplies?,
) : BackupCaptureBoundary {
    private val appContext = context.applicationContext
    private val pending = MutableStateFlow<Int?>(null)
    override val pendingCount: StateFlow<Int?> = pending.asStateFlow()

    fun syncFromSession(count: Int?) {
        pending.value = if (vault.isOpen) count else null
    }

    override suspend fun refresh(): Int? {
        if (!vault.isOpen) {
            pending.value = null
            return null
        }
        val session =
            AndroidCaptureInboxHost.bindForBackup(
                context = appContext,
                database = database,
                vault = vault,
                visits = visits(),
                inlineReplies = inlineReplies(),
            )
        val count = session?.pendingCount?.value
        pending.value = count
        return count
    }

    override suspend fun beginReadySnapshot(): Closeable? {
        if (!vault.isOpen) {
            pending.value = null
            return null
        }
        val token =
            AndroidCaptureInboxHost.acquireEmptyBackupCutoff(
                context = appContext,
                database = database,
                vault = vault,
                visits = visits(),
                inlineReplies = inlineReplies(),
            )
        if (token == null) {
            pending.value = AndroidCaptureInboxHost.sessionFor(vault)?.pendingCount?.value
        } else {
            pending.value = 0
        }
        return token
    }

    override suspend fun resolvePending() {
        if (!vault.isOpen) {
            pending.value = null
            return
        }
        val session =
            AndroidCaptureInboxHost.bindForBackup(
                context = appContext,
                database = database,
                vault = vault,
                visits = visits(),
                inlineReplies = inlineReplies(),
            )
        if (session == null) {
            pending.value = null
            throw IOException("Pending captures cannot be checked")
        }
        val resolution = session.resolvePending()
        pending.value = resolution.unresolved
    }
}

internal class RoomBackupSnapshot(
    private val db: KladdeDatabase,
    private val vault: VaultSession,
    private val captures: BackupCaptureBoundary,
    private val clockMs: () -> Long = System::currentTimeMillis,
) : BackupSnapshotReader {
    override suspend fun withSnapshot(
        writeRecords: suspend (BackupRecordSnapshot) -> Unit,
        writeMedia: suspend (BackupMediaSnapshot) -> BackupManifest,
    ): BackupManifest {
        ensureOpen()
        val cutoff = captures.beginReadySnapshot() ?: throw IOException("Pending captures must be resolved")
        var beforeSnapshot: Closeable? = cutoff
        try {
            return db.media.withPinnedSnapshot(
                capture = {
                    // MediaRepository.withPinnedSnapshot holds an active Room transaction on
                    // VaultOpenHelper's single writable connection, so all queries share one snapshot.
                    useReaderConnection { connection ->
                        connection.usePrepared(BACKUP_CUTOFF) { it.step() }
                        val snapshotTime = clockMs()
                        beforeSnapshot?.close()
                        beforeSnapshot = null
                        ensureOpen()
                        val originals =
                            connection.usePrepared(OWNED_ORIGINALS) { stmt ->
                                buildList {
                                    while (stmt.step()) {
                                        check(size < MAX_ORIGINALS) { "Backup member count exceeds the archive limit" }
                                        if (stmt.isNull(1)) throw IOException("A referenced original is missing")
                                        add(BackupOriginal(stmt.getText(0), stmt.getLong(1)))
                                    }
                                }
                            }
                        // Stream records while the same Room transaction is pinned by MediaRepository.
                        writeRecords(
                            object : BackupRecordSnapshot {
                                override val schemaVersion = KladdeDatabase.CURRENT_VERSION
                                override val utcMillis = snapshotTime

                                override suspend fun records(
                                    collection: BackupCollection,
                                    emit: suspend (JsonObject) -> Unit,
                                ) {
                                    ensureOpen()
                                    if (collection == BackupCollection.Preferences) {
                                        val prefs =
                                            connection.usePrepared(PORTABLE_PREFERENCES) { stmt ->
                                                stmt.bindText(1, SettingsRepository.KEY_PORTABLE_PREFS)
                                                SettingsFormat.portable(if (stmt.step()) stmt.getText(0) else null)
                                            }
                                        val encoded = preferenceJson.encodeToJsonElement(PortablePreferences.serializer(), prefs)
                                        emit(encoded as JsonObject)
                                        return
                                    }
                                    val plan = backupRecordQueries.getValue(collection)
                                    var after = Long.MIN_VALUE
                                    while (true) {
                                        ensureOpen()
                                        val rows =
                                            connection.usePrepared(plan.statement) { stmt ->
                                                stmt.bindLong(1, after)
                                                if (collection == BackupCollection.Transcript) {
                                                    stmt.bindText(2, TranscriptState.COMPLETE.code)
                                                }
                                                buildList {
                                                    while (stmt.step()) add(stmt.getLong(0) to plan.decode(stmt))
                                                }
                                            }
                                        if (rows.isEmpty()) break
                                        for ((id, row) in rows) {
                                            ensureOpen()
                                            emit(row)
                                            after = id
                                        }
                                    }
                                }
                            },
                        )
                        MediaSnapshot(originals, originals.mapTo(mutableSetOf(), BackupOriginal::id))
                    }
                },
                consume = { pinned ->
                    // The source database transaction has ended; only immutable originals stay pinned during media IO.
                    writeMedia(
                        object : BackupMediaSnapshot {
                            override val originals = pinned.data

                            override suspend fun openOriginal(id: String): InputStream {
                                ensureOpen()
                                val expectedBytes =
                                    originals.pinnedOriginalBytes(id)
                                        ?: throw IOException("A referenced original is not pinned")
                                val result = db.media.openMedia(id)
                                if (result !is MediaReadResult.Ready) {
                                    throw IOException("A referenced original is missing")
                                }
                                if (result.byteCount != expectedBytes) {
                                    result.stream.close()
                                    throw IOException("A referenced original changed")
                                }
                                return result.stream
                            }
                        },
                    )
                },
            )
        } finally {
            beforeSnapshot?.close()
        }
    }

    private suspend fun ensureOpen() {
        currentCoroutineContext().ensureActive()
        if (!vault.isOpen) throw CancellationException("The journal is locked")
    }

    companion object {
        private const val MAX_ORIGINALS = 99_980
        private val preferenceJson = Json { encodeDefaults = true }
    }
}

internal const val BACKUP_REFERENCED_IDS = """
SELECT media_id FROM entry_media
UNION ALL SELECT media_id FROM draft_media
UNION ALL SELECT avatar_id FROM profile WHERE avatar_id IS NOT NULL
UNION ALL SELECT avatar_id FROM person WHERE avatar_id IS NOT NULL
"""

internal const val OWNED_ORIGINALS = """
SELECT DISTINCT linked.media_id, media.byte_count
  FROM ($BACKUP_REFERENCED_IDS) AS linked LEFT JOIN media ON media.id = linked.media_id
 ORDER BY linked.media_id
"""

// OWNED_ORIGINALS enumerates distinct IDs in ascending order for the pinned snapshot.
internal fun List<BackupOriginal>.pinnedOriginalBytes(id: String): Long? {
    val index = binarySearchBy(id, selector = BackupOriginal::id)
    return if (index < 0) null else this[index].bytes
}

internal const val BACKUP_CUTOFF = "SELECT singleton FROM profile LIMIT 1"

private const val PORTABLE_PREFERENCES = "SELECT value FROM vault_preference WHERE key = ?"

internal data class BackupRecordPlan(
    val table: String,
    val specification: String,
    val filter: String = "",
) {
    internal val parsedColumns = specification.split(' ').map { it.split(':') }
    val statement =
        "SELECT rowid, ${parsedColumns.joinToString { col -> col.getOrElse(2) { col[0] } }} FROM $table " +
            "WHERE rowid > ? $filter ORDER BY rowid LIMIT 256"

    fun decode(stmt: SQLiteStatement): JsonObject =
        JsonObject(
            buildMap {
                parsedColumns.forEachIndexed { index, column ->
                    val field = index + 1
                    put(
                        column[0],
                        when {
                            stmt.isNull(field) -> JsonNull
                            column.getOrNull(1) == "int" -> JsonPrimitive(stmt.getLong(field))
                            column.getOrNull(1) == "real" -> JsonPrimitive(stmt.getDouble(field))
                            else -> JsonPrimitive(stmt.getText(field))
                        },
                    )
                }
            },
        )
}

internal val backupRecordQueries =
    mapOf(
        BackupCollection.Entry to
            BackupRecordPlan(
                "entry",
                "id body occurred_ms:int zone_id offset_sec:int local_day minute:int mood:int " +
                    "parent_id bookmarked_ms:int revision:int created_ms:int updated_ms:int " +
                    "manual_time:int manual_place:int",
            ),
        BackupCollection.Place to BackupRecordPlan("entry_place", "entry_id lat_e7:int lon_e7:int label source accuracy_m:real"),
        BackupCollection.Draft to
            BackupRecordPlan(
                "draft",
                "id slot target_id base_revision:int parent_id payload_version:int payload revision:int updated_ms:int",
            ),
        BackupCollection.DraftMedia to BackupRecordPlan("draft_media", "draft_id position:int media_id"),
        BackupCollection.Media to
            BackupRecordPlan(
                "media",
                "id kind mime byte_count:int width_px:int height_px:int duration_ms:int created_ms:int",
                // Let the rowid cursor drive each page. EXISTS can stop at the first indexed owner.
                "AND EXISTS (SELECT 1 FROM ($BACKUP_REFERENCED_IDS) AS owner WHERE owner.media_id = media.id)",
            ),
        BackupCollection.EntryMedia to BackupRecordPlan("entry_media", "entry_id position:int media_id"),
        BackupCollection.Transcript to
            BackupRecordPlan(
                "transcript",
                "media_id state locale engine text attempt_id:text:NULL error_code:text:NULL updated_ms:int",
                "AND state = ? AND text IS NOT NULL AND trim(text) <> '' " +
                    "AND EXISTS (SELECT 1 FROM entry_media WHERE entry_media.media_id = transcript.media_id)",
            ),
        BackupCollection.Profile to BackupRecordPlan("profile", "singleton:int name avatar_id created_ms:int updated_ms:int"),
        BackupCollection.Person to
            BackupRecordPlan(
                "person",
                "id handle handle_key display_name avatar_id created_ms:int updated_ms:int",
            ),
        BackupCollection.Mention to BackupRecordPlan("mention", "entry_id start_u16:int end_u16:int person_id"),
        BackupCollection.NoteCategory to BackupRecordPlan("note_category", "id name name_key position:int"),
        BackupCollection.PersonNote to BackupRecordPlan("person_note", "id person_id category_id body created_ms:int updated_ms:int"),
        BackupCollection.PersonNoteDraft to
            BackupRecordPlan(
                "person_note_draft",
                "id person_id target_id category_id base_updated_ms:int body anchor:int focus:int revision:int",
            ),
        BackupCollection.Tag to BackupRecordPlan("tag", "id name name_key emoji created_ms:int updated_ms:int"),
        BackupCollection.EntryTag to BackupRecordPlan("entry_tag", "entry_id tag_id position:int picked:int"),
        BackupCollection.TagSpan to BackupRecordPlan("tag_span", "entry_id start_u16:int end_u16:int tag_id"),
        BackupCollection.Visit to
            BackupRecordPlan(
                "visit",
                "id start_ms:int end_ms:int zone_id lat_e7:int lon_e7:int accuracy_m:real label",
            ),
        BackupCollection.Reminder to
            BackupRecordPlan(
                "reminder",
                "id minute:int weekdays:int enabled:int:0 revision:int created_ms:int updated_ms:int",
            ),
    )
