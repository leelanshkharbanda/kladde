package com.kladde.app.restore

import android.content.Context
import androidx.room.withTransaction
import com.kladde.app.backup.BackupCollection
import com.kladde.app.backup.BackupManifest
import com.kladde.app.backup.BackupMemberDigest
import com.kladde.app.backup.backupRecordQueries
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.importer.DetachedRestoreContext
import com.kladde.app.importer.RestoreIssue
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RestorePreview
import com.kladde.app.importer.RestoreRejected
import com.kladde.app.importer.RoomRestoreStage
import com.kladde.app.importer.rejectUnless
import com.kladde.app.media.MediaReadResult
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.security.MessageDigest

internal fun RestoreOutcome.Preview.candidate() = (stage as? RoomRestoreStage)?.candidate()

internal class RestoreCandidate(
    private val storage: DetachedRestoreContext,
    private val expected: BackupManifest,
    private val secret: () -> ByteArray,
    private val closeDetached: () -> Unit,
) {
    fun metadata(keys: KeyWrapper): WrappedVaultMetadata {
        val alias = WrappedVaultMetadata.alias(storage.generation)
        val key = secret()
        try {
            keys.ensureKey(alias)
            return WrappedVaultMetadata(storage.generation, keys.wrap(alias, key), setupComplete = true)
        } finally {
            key.fill(0)
        }
    }

    suspend fun materializeAndVerify(
        target: Context,
        keys: KeyWrapper,
        metadata: WrappedVaultMetadata,
    ): Boolean {
        check(metadata.generationId == storage.generation)
        closeDetached()
        storage.installFilesInto(target)
        return reopenRestoredDatabase(target, keys, metadata) { db ->
            verifyRestoredDatabase(db, expected)
            true
        }
    }
}

internal suspend fun verifyColdRestoredGeneration(
    context: Context,
    keys: KeyWrapper,
    metadata: WrappedVaultMetadata,
    onVerified: (RestorePreview) -> Unit = {},
): Boolean =
    reopenRestoredDatabase(context, keys, metadata) { db ->
        val sql = db.openHelper.readableDatabase
        rejectUnless(
            sql
                .query(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type='table' AND name IN " +
                        "('restore_expected_snapshot','restore_expected_count','restore_expected_original')",
                ).use { row ->
                    row.moveToFirst() && row.getInt(0) == 3
                },
        )
        val counts =
            sql.query("SELECT kind, rows FROM restore_expected_count").use { rows ->
                buildMap { while (rows.moveToNext()) put(rows.getString(0), rows.getInt(1)) }
            }
        rejectUnless(counts.keys == BackupCollection.entries.mapTo(mutableSetOf()) { it.path })
        verifyCounts(db, counts)
        rejectUnless(!sql.query("SELECT id FROM reminder WHERE enabled != 0 LIMIT 1").use { it.moveToFirst() })
        rejectUnless(
            !sql
                .query("SELECT id FROM media EXCEPT SELECT id FROM restore_expected_original")
                .use { it.moveToFirst() },
        )
        rejectUnless(
            !sql
                .query("SELECT id FROM restore_expected_original EXCEPT SELECT id FROM media")
                .use { it.moveToFirst() },
        )
        var after = ""
        while (true) {
            val page =
                sql
                    .query(
                        "SELECT id, bytes, digest FROM restore_expected_original WHERE id > ? ORDER BY id LIMIT 256",
                        arrayOf(after),
                    ).use { rows ->
                        buildList {
                            while (rows.moveToNext()) add(rows.getString(0) to BackupMemberDigest(rows.getLong(1), rows.getString(2)))
                        }
                    }
            if (page.isEmpty()) break
            verifyOriginalsParallel(db, page)
            after = page.last().first
        }
        val snapshot =
            sql.query("SELECT utc_ms FROM restore_expected_snapshot").use { row ->
                check(row.moveToFirst())
                row.getLong(0).also { check(it > 0 && !row.moveToNext()) }
            }

        fun count(kind: BackupCollection) = counts.getValue(kind.path)
        onVerified(
            RestorePreview(
                snapshot,
                count(BackupCollection.Entry),
                count(BackupCollection.Draft),
                count(BackupCollection.Person),
                count(BackupCollection.PersonNote),
                count(BackupCollection.Tag),
                count(BackupCollection.Media),
            ),
        )
        true
    }

// Rows are kept within the new encrypted DB, never a large CursorWindow cell or portable preference.
internal suspend fun rememberRestoreVerification(
    db: KladdeDatabase,
    manifest: BackupManifest,
) {
    val scope = currentCoroutineContext()
    db.withTransaction {
        val sql = db.openHelper.writableDatabase
        sql.execSQL("CREATE TABLE restore_expected_snapshot(utc_ms INTEGER NOT NULL)")
        sql.execSQL("INSERT INTO restore_expected_snapshot VALUES(?)", arrayOf<Any?>(manifest.snapshotUtcMs))
        sql.execSQL("CREATE TABLE restore_expected_count(kind TEXT PRIMARY KEY NOT NULL, rows INTEGER NOT NULL)")
        sql.execSQL("CREATE TABLE restore_expected_original(id TEXT PRIMARY KEY NOT NULL, bytes INTEGER NOT NULL, digest TEXT NOT NULL)")
        for (collection in BackupCollection.entries) {
            sql.execSQL(
                "INSERT INTO restore_expected_count VALUES(?,?)",
                arrayOf<Any?>(collection.path, manifest.collectionCounts.getOrElse(collection.path) { 0 }),
            )
        }
        for ((member, digest) in manifest.members) {
            scope.ensureActive()
            if (member.startsWith("media/")) {
                sql.execSQL(
                    "INSERT INTO restore_expected_original VALUES(?,?,?)",
                    arrayOf<Any?>(member.removePrefix("media/"), digest.byteCount, digest.sha256Hex),
                )
            }
        }
    }
}

internal suspend fun <T> reopenRestoredDatabase(
    target: Context,
    keys: KeyWrapper,
    metadata: WrappedVaultMetadata,
    read: suspend (KladdeDatabase) -> T,
): T {
    val secret = keys.unwrap(metadata.keystoreAlias, metadata.wrappedDbKey)
    val verification =
        try {
            require(secret.size == 32)
            VaultSession(metadata.generationId, secret)
        } finally {
            secret.fill(0)
        }
    try {
        return read(KladdeDatabaseFactory.openForSession(target, verification, VaultOpenMode.EXISTING))
    } finally {
        verification.close()
    }
}

internal suspend fun verifyRestoredDatabase(
    db: KladdeDatabase,
    expected: BackupManifest,
) {
    verifyCounts(db, expected.collectionCounts)
    val originals =
        expected.members.entries.mapNotNull { (member, digest) ->
            if (member.startsWith("media/")) member.removePrefix("media/") to digest else null
        }
    if (originals.isNotEmpty()) verifyOriginalsParallel(db, originals)
}

private suspend fun verifyOriginalsParallel(
    db: KladdeDatabase,
    originals: List<Pair<String, BackupMemberDigest>>,
) {
    if (originals.size == 1) {
        val bytes = ByteArray(32 * 1024)
        try {
            verifyOriginal(db, originals[0].first, originals[0].second, bytes)
        } finally {
            bytes.fill(0)
        }
        return
    }
    val limiter = Semaphore(4)
    coroutineScope {
        originals
            .map { (id, digest) ->
                async(Dispatchers.IO) {
                    limiter.withPermit {
                        val bytes = ByteArray(32 * 1024)
                        try {
                            verifyOriginal(db, id, digest, bytes)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                }
            }.awaitAll()
    }
}

private suspend fun verifyCounts(
    db: KladdeDatabase,
    counts: Map<String, Int>,
) {
    val scope = currentCoroutineContext()
    val sql = db.openHelper.readableDatabase
    rejectUnless(sql.query("PRAGMA quick_check").use { it.moveToFirst() && it.getString(0) == "ok" && !it.moveToNext() })
    rejectUnless(!sql.query("PRAGMA foreign_key_check").use { it.moveToFirst() })
    for ((collection, projection) in backupRecordQueries) {
        scope.ensureActive()
        val table = projection.table
        val exists =
            sql
                .query("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(table))
                .use { it.moveToFirst() }
        val count =
            if (exists) {
                sql.query("SELECT COUNT(*) FROM $table").use {
                    check(it.moveToFirst())
                    it.getInt(0)
                }
            } else {
                0
            }
        rejectUnless(count == counts.getOrElse(collection.path) { 0 })
    }
}

private suspend fun verifyOriginal(
    db: KladdeDatabase,
    id: String,
    digest: BackupMemberDigest,
    bytes: ByteArray,
) {
    val scope = currentCoroutineContext()
    val media = db.media.openMedia(id) as? MediaReadResult.Ready ?: throw RestoreRejected(RestoreIssue.INVALID_CONTENT)
    val hash = MessageDigest.getInstance("SHA-256")
    media.stream.use { stream ->
        rejectUnless(media.byteCount == digest.byteCount)
        var total = 0L
        while (true) {
            scope.ensureActive()
            val count = stream.read(bytes)
            if (count == -1) break
            total += count
            rejectUnless(count > 0 && total <= digest.byteCount)
            hash.update(bytes, 0, count)
        }
        rejectUnless(total == digest.byteCount && hash.digest().toHexString() == digest.sha256Hex)
    }
}
