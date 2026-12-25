package com.kladde.app.importer

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Environment
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.util.HexFormat
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class K43PortableSourceTest {
    @Test
    fun publishVerifiedSyntheticBackupWithSixPositiveCounts() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val args = InstrumentationRegistry.getArguments()
            val run =
                checkNotNull(args.getString("k43SyntheticRun")).also {
                    require(it.matches(Regex("[A-Z0-9]{6,12}")))
                }
            val lease =
                checkNotNull(args.getString("k43SyntheticSourceLease")).also {
                    require(it.matches(Regex("[A-Za-z0-9_-]{6,80}")))
                }
            check(
                app.packageName == "com.kladde.app.debug" &&
                    (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
                    args.getString("k43SyntheticSourceApproved") == "true",
            ) {
                "Use only the separately allocated disposable source under the A-verified lease."
            }
            val sourceFolder = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k43-portable-source-").toFile()
            val isolated =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(sourceFolder, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(sourceFolder, "db").apply { mkdirs() }, name)
                }
            val resolver = app.contentResolver
            val name = "K43-SAF-$run.pgp"
            val values =
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, "application/pgp-encrypted")
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/")
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
            val downloads = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            try {
                val owned = checkNotNull(resolver.insert(downloads, values))
                var verified = false
                try {
                    withTimeout(60_000) {
                        val column = MediaStore.Downloads.DISPLAY_NAME
                        val actualName =
                            resolver.query(owned, arrayOf(column), null, null, null)?.use {
                                check(it.moveToFirst())
                                it.getString(0)
                            }
                        check(actualName == name) { "Choose a new synthetic run ID; never overwrite or rename an existing file." }
                        val document =
                            object : NewBackupDocument {
                                override fun openNewOutput() = checkNotNull(resolver.openOutputStream(owned, "w"))

                                override fun reopenInput() = checkNotNull(resolver.openInputStream(owned))
                            }
                        val key = ByteArray(32).also(SecureRandom()::nextBytes)
                        val source =
                            try {
                                VaultSession(UUID.randomUUID().toString(), key)
                            } finally {
                                key.fill(0)
                            }
                        val snapshotTime = System.currentTimeMillis()
                        source.use {
                            val db = KladdeDatabaseFactory.openForSession(isolated, it, VaultOpenMode.CREATE)
                            seed(db)
                            val empty =
                                object : BackupCaptureBoundary {
                                    override val pendingCount = MutableStateFlow<Int?>(0)

                                    override suspend fun beginReadySnapshot() = Closeable {}

                                    override suspend fun resolvePending() = Unit
                                }
                            val portable = RoomBackupSnapshot(db, it, empty) { snapshotTime }
                            val written =
                                VerifyBackup(portable, { it.isOpen }) {}
                                    .write(document, DISPOSABLE_FIXTURE_PHRASE.toCharArray()) {}
                            assertEquals(BackupOutcome.Verified(snapshotTime), written)
                        }
                        val count =
                            ValidateRestore(
                                { RoomRestoreStage.open(isolated) },
                                3..KladdeDatabase.CURRENT_VERSION,
                            ).read(document::reopenInput, DISPOSABLE_FIXTURE_PHRASE.toCharArray()) as RestoreOutcome.Preview
                        count.use {
                            val s = it.summary
                            assertEquals(
                                listOf(1, 1, 1, 1, 1, 1),
                                listOf(s.entries, s.drafts, s.people, s.notes, s.tags, s.originals),
                            )
                            assertEquals(snapshotTime, s.utcMillis)
                        }
                        val digest = MessageDigest.getInstance("SHA-256")
                        document.reopenInput().use { input ->
                            val buffer = ByteArray(16 * 1024)
                            var total = 0
                            while (true) {
                                val read = input.read(buffer)
                                if (read == -1) break
                                total += read
                                check(total <= 32 * 1024 * 1024) { "Unexpected fixture size" }
                                digest.update(buffer, 0, read)
                            }
                            check(total > 0)
                        }
                        val sha = HexFormat.of().formatHex(digest.digest())
                        assertEquals(
                            1,
                            resolver.update(
                                owned,
                                ContentValues().apply {
                                    put(MediaStore.Downloads.IS_PENDING, 0)
                                },
                                null,
                                null,
                            ),
                        )
                        verified = true
                        InstrumentationRegistry.getInstrumentation().sendStatus(
                            2,
                            Bundle().apply {
                                putString(
                                    "stream",
                                    "\nK43_SOURCE run=$run lease=$lease file=$name sha256=$sha " +
                                        "snapshotUtc=${Instant.ofEpochMilli(
                                            snapshotTime,
                                        )} entries=1 drafts=1 people=1 notes=1 tags=1 originals=1\n",
                                )
                            },
                        )
                    }
                } finally {
                    if (!verified) resolver.delete(owned, null, null)
                }
            } finally {
                sourceFolder.deleteRecursively()
            }
        }

    private suspend fun seed(db: KladdeDatabase) {
        val now = Instant.parse("2024-03-07T09:00:00Z").toEpochMilli()
        val person = UUID.randomUUID().toString()
        val entry = UUID.randomUUID().toString()
        val tag = UUID.randomUUID().toString()
        val body = "K43_ARCHIVE_SENTINEL_7D3 @k43friend"
        db.peopleDao().insertPerson(
            PersonEntity(
                person,
                "k43friend",
                "k43friend",
                "K43 Fixture Friend",
                createdMs = now,
                updatedMs = now,
            ),
        )
        db.entryDao().insert(
            EntryEntity(
                entry,
                body,
                now,
                "UTC",
                0,
                "2024-03-07",
                540,
                mood = 4,
                createdMs = now,
                updatedMs = now,
            ),
        )
        db.peopleDao().insertMentions(listOf(MentionEntity(entry, body.indexOf('@'), body.length, person)))
        db.peopleDao().insertNote(
            PersonNoteEntity(
                UUID.randomUUID().toString(),
                person,
                null,
                "Synthetic source private note",
                now,
                now,
            ),
        )
        db.tagDao().insertTag(TagEntity(tag, "k43fixture", "k43fixture", createdMs = now, updatedMs = now))
        db.tagDao().insertEntryTags(listOf(EntryTagEntity(entry, tag, position = 0, picked = 1)))
        val entries = EntriesRepository(db)
        val draft = checkNotNull(entries.begin(DraftSlot.New))
        checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Synthetic K43 source draft")))
        val pixels = ByteArrayOutputStream()
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(0xff8272c4.toInt())
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, pixels))
        } finally {
            bitmap.recycle()
        }
        db.media.importImage(MediaOwner.Entry(entry), pixels.toByteArray().inputStream(), 2, 2, "image/png")
    }

    private companion object {
        // This is public test data, not an app credential or a passphrase for any real archive.
        const val DISPOSABLE_FIXTURE_PHRASE = "K43 generated source violet paper frog"
    }
}
