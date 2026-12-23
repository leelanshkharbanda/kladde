package com.kladde.app.benchmark

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaReadResult
import com.kladde.app.search.SearchIndex
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.HexFormat
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class K48SeedDeviceTest {
    @Test fun exportOrdinaryVerifiedBenchmarkSeed(): Unit =
        runBlocking {
            val args = InstrumentationRegistry.getArguments()
            assumeTrue(args.getString("kladdeK48Seed") == "disposable")
            val run = checkNotNull(args.getString("kladdeK48Run"))
            require(run.matches(Regex("[A-Z0-9]{6,12}")))
            val app = ApplicationProvider.getApplicationContext<Context>()
            check(
                app.packageName == "com.kladde.app.debug" && Build.VERSION.SDK_INT == 37 &&
                    Build.HARDWARE == "ranchu" && (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
            )
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k48-fixture-").toFile()
            val isolated =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            try {
                check(StatFs(root.absolutePath).availableBytes >= 256L * 1024 * 1024)
                withTimeout(600_000) {
                    val key = ByteArray(32).also(SecureRandom()::nextBytes)
                    val session =
                        try {
                            VaultSession(UUID.randomUUID().toString(), key)
                        } finally {
                            key.fill(0)
                        }
                    session.use {
                        val db = KladdeDatabaseFactory.openForSession(isolated, it, VaultOpenMode.CREATE)
                        seed(db)
                        publish(app, db, it, run)
                    }
                }
            } finally {
                root.deleteRecursively()
            }
        }

    private suspend fun seed(db: KladdeDatabase) {
        for (person in 0 until K48SeedRecipe.PEOPLE) {
            val handle = K48SeedRecipe.handle(person)
            db.peopleDao().insertPerson(
                PersonEntity(
                    K48SeedRecipe.personId(person),
                    handle,
                    handle,
                    displayName = "Synthetic Person $person",
                    createdMs = SNAPSHOT_MS,
                    updatedMs = SNAPSHOT_MS,
                ),
            )
        }
        val index = SearchIndex(db)
        for (start in 0 until K48SeedRecipe.POSTS step 100) {
            db.withTransaction {
                for (i in start until start + 100) {
                    val row = K48SeedRecipe.post(i)
                    db.entryDao().insert(
                        EntryEntity(
                            row.id(),
                            row.body(),
                            row.at(),
                            "UTC",
                            0,
                            row.day(),
                            row.minute(),
                            mood = row.mood(),
                            bookmarkedMs = row.at().takeIf { i % 20 == 0 },
                            createdMs = row.at(),
                            updatedMs = row.at(),
                        ),
                    )
                    val at = row.body().indexOf('@')
                    db.peopleDao().insertMentions(
                        listOf(
                            MentionEntity(
                                row.id(),
                                at,
                                at + 1 + row.handle().length,
                                row.personId(),
                            ),
                        ),
                    )
                    index.refresh(row.id())
                }
            }
        }

        for (i in 0 until K48SeedRecipe.PHOTOS) {
            val original = K48SeedRecipe.png(i, false)
            val thumb = K48SeedRecipe.png(i, true)
            val id =
                original.inputStream().use {
                    db.media
                        .importImage(
                            MediaOwner.Entry(K48SeedRecipe.entryId(K48SeedRecipe.photoOwner(i))),
                            it,
                            K48SeedRecipe.WIDTH,
                            K48SeedRecipe.HEIGHT,
                            "image/png",
                        ).id
                }
            thumb.inputStream().use { db.media.writeThumbnail(id, it, "image/png") }
            if (i < K48SeedRecipe.SHARED_PHOTOS) {
                db.media.link(MediaOwner.Entry(K48SeedRecipe.entryId(K48SeedRecipe.sharedPhotoOwner(i))), id)
            }
            if (i == 0 || i == K48SeedRecipe.PHOTOS - 1) {
                val read = db.media.openThumbnail(id) as MediaReadResult.Ready
                assertArrayEquals(thumb, read.stream.use { it.readBytes() })
            }
        }

        for (i in 0 until K48SeedRecipe.CLIPS) {
            val entry = K48SeedRecipe.entryId(K48SeedRecipe.clipOwner(i))
            val clip =
                K48SeedRecipe.wave(i).inputStream().use {
                    db.media.importAudio(MediaOwner.Entry(entry), it, K48SeedRecipe.CLIP_MILLIS.toLong(), "audio/wav")
                }
            val state = K48SeedRecipe.transcriptState(i)
            if (state.isNotEmpty()) {
                db.withTransaction {
                    db.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            clip.id,
                            state,
                            locale = listOf("en", "de", "es")[i % 3],
                            engine = "offline",
                            text = K48SeedRecipe.transcript(i).takeIf { state == "complete" },
                            updatedMs = SNAPSHOT_MS,
                        ),
                    )
                    index.refresh(entry)
                }
            }
        }

        fun count(query: String) =
            db.openHelper.readableDatabase.query(query).use { rows ->
                check(rows.moveToFirst())
                rows.getInt(0)
            }
        assertEquals(K48SeedRecipe.POSTS, count("SELECT COUNT(*) FROM entry"))
        assertEquals(K48SeedRecipe.SAVED_DAYS, count("SELECT COUNT(DISTINCT local_day) FROM entry"))
        assertEquals(K48SeedRecipe.LONG_UNICODE, count("SELECT COUNT(*) FROM entry WHERE length(body) > 500"))
        assertEquals(K48SeedRecipe.PEOPLE, count("SELECT COUNT(*) FROM person"))
        assertEquals(K48SeedRecipe.POSTS, count("SELECT COUNT(*) FROM mention"))
        assertEquals(K48SeedRecipe.PHOTOS, count("SELECT COUNT(*) FROM media WHERE kind='image'"))
        assertEquals(K48SeedRecipe.PHOTOS, db.mediaStorageDao().thumbnails().size)
        assertEquals(
            K48SeedRecipe.SHARED_PHOTOS,
            count(
                "SELECT COUNT(*) FROM (SELECT media_id FROM entry_media GROUP BY media_id HAVING COUNT(*) = 2)",
            ),
        )
        assertEquals(
            K48SeedRecipe.PHOTOS + K48SeedRecipe.SHARED_PHOTOS + K48SeedRecipe.CLIPS,
            count("SELECT COUNT(*) FROM entry_media"),
        )
        assertEquals(K48SeedRecipe.CLIPS, count("SELECT COUNT(*) FROM media WHERE kind='audio'"))
        assertEquals(
            K48SeedRecipe.COMPLETE_TRANSCRIPTS,
            count("SELECT COUNT(*) FROM transcript WHERE state='complete'"),
        )
        assertEquals(
            K48SeedRecipe.FAILED_TRANSCRIPTS,
            count("SELECT COUNT(*) FROM transcript WHERE state='failed'"),
        )
        assertEquals(K48SeedRecipe.COMPLETE_TRANSCRIPTS, db.searchDao().matchEntryIds("transcriptfixture").size)
    }

    private suspend fun publish(
        app: Context,
        db: KladdeDatabase,
        vault: VaultSession,
        run: String,
    ) {
        val resolver = app.contentResolver
        val name = "K48-SYNTH-$run.pgp"
        val values =
            ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/pgp-encrypted")
                put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/")
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
        val uri = checkNotNull(resolver.insert(MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
        var visible = false
        try {
            val actualName =
                resolver
                    .query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)
                    ?.use { rows -> if (rows.moveToFirst()) rows.getString(0) else null }
            assertEquals("Use a new synthetic run ID", name, actualName)
            val doc =
                object : NewBackupDocument {
                    override fun openNewOutput() = checkNotNull(resolver.openOutputStream(uri, "w"))

                    override fun reopenInput() = checkNotNull(resolver.openInputStream(uri))
                }
            val captures =
                object : BackupCaptureBoundary {
                    override val pendingCount = MutableStateFlow<Int?>(0)

                    override suspend fun beginReadySnapshot() = Closeable {}

                    override suspend fun resolvePending() = Unit
                }
            val snapshot = RoomBackupSnapshot(db, vault, captures) { SNAPSHOT_MS }
            assertEquals(
                BackupOutcome.Verified(SNAPSHOT_MS),
                VerifyBackup(snapshot, { vault.isOpen }) {}.write(doc, FIXTURE_PHRASE.toCharArray()) {},
            )
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            doc.reopenInput().use { input ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    bytes += read
                    check(bytes <= 96L * 1024 * 1024)
                    digest.update(buffer, 0, read)
                }
            }
            assertTrue(bytes > 0)
            assertEquals(
                1,
                resolver.update(
                    uri,
                    ContentValues().apply {
                        put(MediaStore.Downloads.IS_PENDING, 0)
                    },
                    null,
                    null,
                ),
            )
            visible = true
            InstrumentationRegistry.getInstrumentation().sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK48_SEED recipe=${K48SeedRecipe.VERSION} run=$run bytes=$bytes " +
                            "archiveSha256=${HexFormat.of().formatHex(digest.digest())} posts=${K48SeedRecipe.POSTS} " +
                            "photos=${K48SeedRecipe.PHOTOS} sourceThumbs=${K48SeedRecipe.PHOTOS} " +
                            "sharedPhotos=${K48SeedRecipe.SHARED_PHOTOS} people=${K48SeedRecipe.PEOPLE} " +
                            "clips=${K48SeedRecipe.CLIPS} portableCompletedTranscripts=${K48SeedRecipe.COMPLETE_TRANSCRIPTS}\n",
                    )
                },
            )
        } finally {
            if (!visible) resolver.delete(uri, null, null)
        }
    }

    private companion object {
        const val SNAPSHOT_MS = 1_767_225_600_000L

        // Public synthetic archive input, never a device credential or personal backup passphrase.
        const val FIXTURE_PHRASE = "generated K48 disposable journal fixture"
    }
}
