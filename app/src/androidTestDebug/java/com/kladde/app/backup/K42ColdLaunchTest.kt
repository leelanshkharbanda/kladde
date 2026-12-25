package com.kladde.app.backup

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Process
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.ReminderEntity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.media.MediaOwner
import com.kladde.app.tags.TagWriteResult
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.util.Passphrase
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * Genuine two-PID cold-launch lane 10 for K42:
 *  1. Run [seedDurableFixture] in PID A.
 *  2. `am force-stop com.kladde.app.debug` (OS process death).
 *  3. Run [backupAfterColdLaunch] in PID B (asserts PID change, unrelated sentinel intact,
 *     and independent read-back of the cold-launched backup).
 */
@RunWith(AndroidJUnit4::class)
class K42ColdLaunchTest {
    private val sentinelText = "K42-LANE10-UNRELATED-SENTINEL"
    private val pass = "fictional cold launch passphrase 42"

    private fun rootDir(): File = File(ApplicationProvider.getApplicationContext<Context>().noBackupFilesDir, "k42-lane10")

    private fun scratchContext(root: File): Context {
        val app = ApplicationProvider.getApplicationContext<Context>()
        return object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this

            override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

            override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
        }
    }

    @Test fun seedDurableFixture(): Unit =
        runBlocking {
            val root =
                rootDir().apply {
                    deleteRecursively()
                    mkdirs()
                }
            val gen = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val pid = Process.myPid()
            val vault = VaultSession(gen, key.copyOf())
            try {
                val db = KladdeDatabaseFactory.openForSession(scratchContext(root), vault, VaultOpenMode.CREATE)
                val tags = TagsRepository(db)
                val tag = (tags.add("Cold tag") as TagWriteResult.Saved).tag
                assertTrue(tags.rename(tag.id, "Cold renamed tag") is TagWriteResult.Saved)
                val sentinelId = UUID.randomUUID().toString()
                db.entryDao().insert(
                    EntryEntity(
                        id = sentinelId,
                        body = sentinelText,
                        occurredMs = 1_709_226_000_000L,
                        zoneId = "UTC",
                        offsetSec = 0,
                        localDay = "2024-02-29",
                        minute = 12 * 60,
                        createdMs = 1_709_226_000_000L,
                        updatedMs = 1_709_226_000_000L,
                    ),
                )
                val draft =
                    checkNotNull(
                        EntriesRepository(db).begin(
                            DraftSlot.New,
                            EntryMoment.fromInstant(Instant.parse("2024-02-29T17:00:00Z"), ZoneOffset.UTC),
                        ),
                    )
                val png =
                    ByteArrayOutputStream()
                        .also { out ->
                            val bmp = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                            try {
                                bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                            } finally {
                                bmp.recycle()
                            }
                        }.toByteArray()
                db.media.importImage(MediaOwner.Draft(draft.stamp.id.value), png.inputStream(), 2, 2, "image/png")
                db.daySourceDao().upsertReminder(
                    ReminderEntity(UUID.randomUUID().toString(), 8 * 60, 0x7F, 1, 1, 1_709_226_000_000L, 1_709_226_000_000L),
                )
                File(root, "fixture.meta").writeText("$gen\n$pid\n$sentinelId\n${tag.id}")
                File(root, "fixture.key").writeBytes(key)
                Log.i("K42_LANE10", "seeded pid=$pid gen=$gen sentinel=$sentinelId")
            } finally {
                vault.close()
                key.fill(0)
            }
        }

    @Test fun backupAfterColdLaunch(): Unit =
        runBlocking {
            val root = rootDir()
            val lines = File(root, "fixture.meta").readLines()
            val gen = lines[0]
            val seedPid = lines[1].toInt()
            val sentinelId = lines[2]
            val tagId = lines[3]
            val key = File(root, "fixture.key").readBytes()
            val currentPid = Process.myPid()
            assertNotEquals("Cold launch must run in a fresh PID", seedPid, currentPid)
            val vault = VaultSession(gen, key.copyOf())
            val archive = File(root, "cold-backup.pgp")
            try {
                val db = KladdeDatabaseFactory.openForSession(scratchContext(root), vault, VaultOpenMode.EXISTING)
                val ready =
                    object : BackupCaptureBoundary {
                        override val pendingCount = MutableStateFlow<Int?>(0)

                        override suspend fun beginReadySnapshot() = Closeable {}

                        override suspend fun resolvePending() = Unit
                    }
                val doc =
                    object : NewBackupDocument {
                        override fun openNewOutput(): OutputStream = archive.outputStream()

                        override fun reopenInput(): InputStream = archive.inputStream()
                    }
                val outcome =
                    VerifyBackup(RoomBackupSnapshot(db, vault, ready) { 1_800_000_000_555L }, { vault.isOpen }) {}
                        .write(doc, pass.toCharArray()) {}
                assertEquals(BackupOutcome.Verified(1_800_000_000_555L), outcome)
                assertEquals(sentinelText, db.entryDao().getById(sentinelId)?.body)

                var sawTag = false
                var sawSentinel = false
                var sawEnabledReminder = false
                val api = PGPainless.getInstance()
                val cred = Passphrase.fromPassword(pass)
                try {
                    archive.inputStream().use { input ->
                        api
                            .processMessage()
                            .onInputStream(input)
                            .withOptions(ConsumerOptions.get(api).addMessagePassphrase(cred))
                            .use { clear ->
                                val zip = ZipInputStream(clear)
                                while (true) {
                                    val entry = zip.nextEntry ?: break
                                    when (entry.name) {
                                        BackupCollection.Tag.member -> {
                                            val txt = zip.readBytes().decodeToString()
                                            sawTag = txt.contains(tagId) && txt.contains("Cold renamed tag")
                                        }

                                        BackupCollection.Entry.member -> {
                                            sawSentinel = zip.readBytes().decodeToString().contains(sentinelText)
                                        }

                                        BackupCollection.Reminder.member -> {
                                            sawEnabledReminder =
                                                zip.readBytes().decodeToString().contains("\"enabled\":1")
                                        }
                                    }
                                }
                                clear.transferTo(OutputStream.nullOutputStream())
                                zip.close()
                            }
                    }
                } finally {
                    cred.clear()
                }
                assertTrue(sawTag)
                assertTrue(sawSentinel)
                assertFalse(sawEnabledReminder)
                Log.i("K42_LANE10", "PASS seedPid=$seedPid coldPid=$currentPid sentinelUnchanged=true bytes=${archive.length()}")
            } finally {
                vault.close()
                key.fill(0)
                root.deleteRecursively()
            }
        }
}
