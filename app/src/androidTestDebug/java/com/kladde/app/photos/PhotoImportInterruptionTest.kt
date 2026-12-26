package com.kladde.app.photos

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaReadResult
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.vault.WrappedSecret
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class PhotoImportInterruptionTest {
    @Test
    fun leavingComposerMidReadCancelsImportAndRetainsTheExistingDraft() =
        runBlocking {
            exerciseInterruption(lockJournal = false)
        }

    @Test
    fun lockingJournalMidReadRecoversTheExistingDraftAndAcceptsTheNextPhoto() =
        runBlocking {
            exerciseInterruption(lockJournal = true)
        }

    private suspend fun exerciseInterruption(lockJournal: Boolean) =
        withContext(Dispatchers.IO) {
            assumeTrue(InstrumentationRegistry.getArguments().getString("k14PhotoAuditFixture") == "disposable")
            val app = ApplicationProvider.getApplicationContext<Context>()
            check(
                Build.VERSION.SDK_INT == 37 && Build.HARDWARE == "ranchu" && app.packageName == "com.kladde.app.debug" &&
                    app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0,
            )
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k14-photo-lock-").toFile()
            val context =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val fixtureKeys = TemporaryFixtureKeys()
            lateinit var database: KladdeDatabase
            val vault =
                VaultController(
                    metadataStore = FileVaultMetadataStore(File(context.noBackupFilesDir, "vault/metadata.json")),
                    keyWrapper = fixtureKeys,
                    credentialStatusProvider = { DeviceCredentialStatus.AVAILABLE },
                    openGeneration = { session, mode -> database = KladdeDatabaseFactory.openForSession(context, session, mode) },
                )
            val failure = AtomicReference<Throwable?>(null)
            val route =
                CoroutineScope(
                    SupervisorJob() + Dispatchers.Main.immediate +
                        CoroutineExceptionHandler { _, error ->
                            failure.set(error)
                        },
                )
            val firstPhoto = png(Color.GREEN)
            val secondPhoto = png(Color.BLUE)
            val source = PausedPhotoSource(secondPhoto, failsWhenReleased = lockJournal)
            val selected = listOf(Uri.parse("content://synthetic-photo-fixture/selection"))
            try {
                assertEquals(VaultState.New, vault.initialize())
                val session = (vault.createVault { AuthResult.Success } as VaultState.Open).session
                val directory = File(context.noBackupFilesDir, "media/${session.generationId}")
                val entries = EntriesRepository(database)
                val initial = checkNotNull(entries.begin(DraftSlot.New))
                val draftId = initial.stamp.id
                val saved = initial.payload.copy(body = "Fictional draft retained after interrupted photo")
                checkNotNull(entries.autosave(draftId, 1, saved))
                val intake = PhotoIntake(database, session)
                val first =
                    intake
                        .attachSelected(checkNotNull(intake.begin(draftId, PhotoSource.PICKER)), selected) {
                            firstPhoto.inputStream()
                        }.single() as PhotoItem.Attached
                val before = checkNotNull(entries.recover(DraftSlot.New))
                val filesBefore = directory.list().orEmpty().toSet()
                assertEquals(listOf(first.mediaId), before.stamp.mediaIds)
                assertTrue(first.mediaId in filesBefore)

                val composer = withContext(Dispatchers.Main.immediate) { ComposerController(VaultComposerDrafts(entries), route) }
                withTimeout(5_000) { composer.state.first { it.payload == before.payload && it.mediaIds == before.stamp.mediaIds } }
                val completed = CompletableDeferred<Throwable?>()
                val request = checkNotNull(intake.begin(draftId, PhotoSource.PICKER))
                withContext(Dispatchers.Main.immediate) {
                    composer.finishPicker(draftId) {
                        try {
                            intake.attachSelected(request, selected) { source }.also { completed.complete(null) }
                        } catch (error: Exception) {
                            completed.complete(error)
                            throw error
                        } finally {
                            request.cancel()
                        }
                    }
                }
                withTimeout(5_000) { source.waitingAfterHeader.await() }
                assertEquals(listOf(first.mediaId), database.mediaDao().getAll().map { it.id })
                if (lockJournal) {
                    vault.lock()
                    assertEquals(VaultState.Locked(session.generationId), vault.state.value)
                    assertTrue(vault.curtainVisible.value)
                } else {
                    route.cancel()
                }
                source.release.countDown()
                assertTrue(withTimeout(5_000) { completed.await() } is CancellationException)
                val unwound = withTimeout(5_000) { composer.state.first { it.work == null } }
                assertNull(unwound.problem)
                assertEquals(before.stamp.mediaIds, unwound.mediaIds)
                assertNull(failure.get())
                assertTrue(source.closed.isCompleted)
                assertEquals(filesBefore, directory.list().orEmpty().toSet())

                suspend fun verifyAndRetry(
                    db: KladdeDatabase,
                    current: VaultSession,
                ) {
                    val repository = EntriesRepository(db)
                    assertEquals(before, repository.recover(DraftSlot.New))
                    assertEquals(listOf(first.mediaId), db.mediaDao().getAll().map { it.id })
                    val media = db.media.openMedia(first.mediaId) as MediaReadResult.Ready
                    assertArrayEquals(firstPhoto, media.stream.use { it.readBytes() })
                    val nextIntake = PhotoIntake(db, current)
                    val retry =
                        nextIntake
                            .attachSelected(checkNotNull(nextIntake.begin(draftId, PhotoSource.PICKER)), selected) {
                                secondPhoto.inputStream()
                            }.single() as PhotoItem.Attached
                    val recovered = checkNotNull(repository.recover(DraftSlot.New))
                    assertEquals(saved, recovered.payload)
                    assertEquals(listOf(first.mediaId, retry.mediaId), recovered.stamp.mediaIds)
                    val retryThumb = checkNotNull(db.mediaStorageDao().thumbnail(retry.mediaId))
                    assertEquals(filesBefore + retry.mediaId + retryThumb.objectId, directory.list().orEmpty().toSet())
                    assertTrue(db.entryDao().getAll().isEmpty())
                }
                if (lockJournal) {
                    vault.awaitClose()
                    val reopened = (vault.unlock { AuthResult.Success } as VaultState.Open).session
                    assertEquals(session.generationId, reopened.generationId)
                    verifyAndRetry(database, reopened)
                } else {
                    verifyAndRetry(database, session)
                }
            } finally {
                source.release.countDown()
                route.cancel()
                vault.lock()
                vault.awaitClose()
                fixtureKeys.close()
                check(root.deleteRecursively())
            }
        }

    private class TemporaryFixtureKeys : KeyWrapper {
        private var stored: Pair<String, ByteArray>? = null

        override fun ensureKey(alias: String) = Unit

        override fun hasKey(alias: String) = stored?.first == alias

        override fun wrap(
            alias: String,
            plaintext: ByteArray,
        ): WrappedSecret {
            check(stored == null)
            stored = alias to plaintext.copyOf()
            return WrappedSecret("fixture-only", "fixture-only")
        }

        override fun unwrap(
            alias: String,
            wrapped: WrappedSecret,
        ): ByteArray = checkNotNull(stored?.takeIf { it.first == alias }).second.copyOf()

        fun close() {
            stored?.second?.fill(0)
        }
    }

    private class PausedPhotoSource(
        private val bytes: ByteArray,
        private val failsWhenReleased: Boolean,
    ) : InputStream() {
        val waitingAfterHeader = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closed = CompletableDeferred<Unit>()
        private var sentHeader = false

        override fun read(): Int = error("Expected a bulk photo read")

        override fun read(
            output: ByteArray,
            offset: Int,
            count: Int,
        ): Int {
            if (!sentHeader) {
                sentHeader = true
                val headerLength = minOf(8, count)
                bytes.copyInto(output, offset, endIndex = headerLength)
                return headerLength
            }
            waitingAfterHeader.complete(Unit)
            check(release.await(10, TimeUnit.SECONDS)) { "Test did not release the synthetic photo source" }
            if (failsWhenReleased) throw IOException("Synthetic photo source closed during the read")
            return -1
        }

        override fun close() {
            closed.complete(Unit)
        }
    }

    private fun png(color: Int): ByteArray =
        ByteArrayOutputStream().use { output ->
            val image = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(color)
                check(image.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally {
                image.recycle()
            }
        }
}
