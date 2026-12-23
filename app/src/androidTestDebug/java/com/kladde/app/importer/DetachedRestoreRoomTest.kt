package com.kladde.app.importer

import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class DetachedRestoreRoomTest {
    @Test fun authenticBackupStagesOnADifferentRootAndLeavesActiveFixtureUntouched() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val archive = File.createTempFile("k43-synthetic-archive-", ".pgp", app.noBackupFilesDir)
            val syntheticActive = UUID.randomUUID().toString()
            val secret = ByteArray(32).also(SecureRandom()::nextBytes)
            val session = VaultSession(syntheticActive, secret)
            val password = "generated K43 disposable-fixture phrase"
            val stageRoot = File(app.noBackupFilesDir, "restore-staging-v1")
            val beforeDirs = stageRoot.list().orEmpty().toSet()
            try {
                withTimeout(25_000) {
                    phase("open and seed isolated source")
                    val source = KladdeDatabaseFactory.openForSession(app, session, VaultOpenMode.CREATE)
                    val entries = EntriesRepository(source)
                    val draft = checkNotNull(entries.begin(DraftSlot.New))
                    val edited = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Fictional active sentinel")))
                    val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
                    val pixels = ByteArrayOutputStream()
                    try {
                        bitmap.compress(Bitmap.CompressFormat.PNG, 100, pixels)
                    } finally {
                        bitmap.recycle()
                    }
                    val original =
                        source.media.importImage(
                            MediaOwner.Draft(edited.stamp.id.value),
                            pixels.toByteArray().inputStream(),
                            2,
                            2,
                            "image/png",
                        )
                    val capture =
                        object : BackupCaptureBoundary {
                            override val pendingCount = MutableStateFlow<Int?>(0)

                            override suspend fun beginReadySnapshot() = Closeable {}

                            override suspend fun resolvePending() = Unit
                        }
                    val repo = RoomBackupSnapshot(source, session, capture) { 1_800_000_000_000L }
                    val doc =
                        object : NewBackupDocument {
                            override fun openNewOutput() = archive.outputStream()

                            override fun reopenInput() = archive.inputStream()
                        }
                    assertEquals(
                        BackupOutcome.Verified(1_800_000_000_000L),
                        VerifyBackup(repo, { session.isOpen }) {}.write(doc, password.toCharArray()) {},
                    )
                    phase("production writer read-back verified; detached importer begin")
                    val staged =
                        ValidateRestore({ RoomRestoreStage.open(app) }, 3..KladdeDatabase.CURRENT_VERSION)
                            .read(archive::inputStream, password.toCharArray()) as RestoreOutcome.Preview
                    staged.use {
                        phase("detached reopened and preview returned")
                        assertEquals(0, it.summary.entries)
                        assertEquals(1, it.summary.drafts)
                        assertEquals(1, it.summary.originals)
                        assertEquals("Fictional active sentinel", entries.recover(DraftSlot.New)?.payload?.body)
                        assertEquals(listOf(original.id), entries.recover(DraftSlot.New)?.stamp?.mediaIds)
                        assertTrue(session.isOpen)
                        assertEquals(
                            1,
                            stageRoot
                                .list()
                                .orEmpty()
                                .toSet()
                                .minus(beforeDirs)
                                .size,
                        )
                    }
                    assertEquals(beforeDirs, stageRoot.list().orEmpty().toSet())
                    assertFalse(source.entryDao().getAll().any { it.body == "Fictional active sentinel" })
                    phase("detached cleanup complete; active fixture retained")
                }
            } finally {
                session.close()
                secret.fill(0)
                archive.delete()
                app.deleteDatabase(KladdeDatabase.fileNameForGeneration(syntheticActive))
                File(app.noBackupFilesDir, "media/$syntheticActive").deleteRecursively()
            }
        }

    private fun phase(message: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("stream", "\nK43_PHASE $message\n") })
    }
}
