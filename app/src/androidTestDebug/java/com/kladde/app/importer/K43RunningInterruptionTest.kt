package com.kladde.app.importer

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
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
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class K43RunningInterruptionTest {
    @Test
    fun cancelRealValidationWithAnOpenStageAndCiphertextInFlight(): Unit =
        runBlocking {
            val (app, root) = fixture()
            check(root.mkdir()) { "Choose a new synthetic interruption run ID." }
            val target = Scratch(app, File(root, "target"))
            val source = Scratch(app, File(root, "source"))
            val generation = uuid()
            val marker = uuid()
            val startedAt = AtomicLong()
            val stageReadyAt = AtomicLong()
            var retainForReopen = false
            try {
                withTimeout(35_000) {
                    reopenableSession(generation).use { original ->
                        val db = KladdeDatabaseFactory.openForSession(target, original, VaultOpenMode.CREATE)
                        db.entryDao().insert(entry(marker, TARGET))
                    }
                    val archive = File(root, "verified-synthetic-interruption-source.pgp")
                    writeVerifiedSource(source, archive)
                    assertTrue(archive.length() in (PREFIX.toLong() + 1)..(1024L * 1024))
                    assertEquals(0, stages(target))

                    val input = PausedInput(archive.inputStream())
                    val validator =
                        ValidateRestore({
                            RoomRestoreStage.open(target).also { stageReadyAt.set(SystemClock.elapsedRealtimeNanos()) }
                        }, 3..KladdeDatabase.CURRENT_VERSION)
                    val validatorCanceled = AtomicBoolean()
                    val job =
                        async {
                            startedAt.set(SystemClock.elapsedRealtimeNanos())
                            val result =
                                try {
                                    validator.read({ input }, TEST_PHRASE.toCharArray())
                                } catch (canceled: CancellationException) {
                                    validatorCanceled.set(true)
                                    throw canceled
                                }
                            if (result is RestoreOutcome.Preview) result.close()
                            result
                        }
                    try {
                        val firstByteAt = withTimeout(10_000) { input.prefixReadAndNextReadWaiting.await() }
                        assertTrue("Importer must still be in progress at the synchronized read", job.isActive)
                        assertEquals("A real detached Room stage must be present at the interruption", 1, stages(target))
                        assertTrue(stageReadyAt.get() > startedAt.get())
                        assertTrue(firstByteAt >= stageReadyAt.get())
                        val canceledAt = SystemClock.elapsedRealtimeNanos()
                        job.cancel(CancellationException("Cancel the synthetic running validation"))
                        input.release()
                        job.join()
                        val cleanupAt = SystemClock.elapsedRealtimeNanos()
                        assertTrue("ValidateRestore must propagate cancellation, not return an outcome", validatorCanceled.get())
                        assertEquals("ValidateRestore must discard its real stage on cancellation", 0, stages(target))
                        File(root, "reopen.txt").writeText("${Process.myPid()}\n$generation\n$marker\n")
                        retainForReopen = true
                        evidence(
                            "INTERRUPTED pid=${Process.myPid()} " +
                                "stageReadyNs=${stageReadyAt.get() - startedAt.get()} " +
                                "firstByteNs=${firstByteAt - startedAt.get()} " +
                                "cancelToCleanupNs=${cleanupAt - canceledAt} cipherPrefixBytes=$PREFIX " +
                                "validatorCanceled=true stageAtCancel=1 remaining=0",
                        )
                    } finally {
                        input.release()
                        job.cancel()
                        input.close()
                    }
                }
            } finally {
                if (!retainForReopen) root.deleteRecursively()
            }
        }

    @Test
    fun reopenTheSameOriginalAndReadItsCommittedMarkerInAnotherProcess(): Unit =
        runBlocking {
            val (app, root) = fixture()
            val witness = File(root, "reopen.txt").readLines()
            check(witness.size == 3)
            val (previousPid, generation, marker) = witness
            assertNotEquals("Run this selector in a fresh Android instrumentation process", previousPid.toInt(), Process.myPid())
            val target = Scratch(app, File(root, "target"))
            try {
                withTimeout(20_000) {
                    assertEquals("No orphan may survive the fresh process launch", 0, stages(target))
                    reopenableSession(generation).use { original ->
                        val db = KladdeDatabaseFactory.openForSession(target, original, VaultOpenMode.EXISTING)
                        val saved = checkNotNull(db.entryDao().getById(marker))
                        assertTrue("The committed synthetic entry changed", saved == entry(marker, TARGET))
                        assertEquals(listOf(marker), db.entryDao().getAll().map { it.id })
                    }
                    assertEquals(0, stages(target))
                    evidence(
                        "ORIGINAL_REOPENED seedPid=$previousPid reopenPid=${Process.myPid()} " +
                            "sameEntryAndContent=true remaining=0",
                    )
                }
            } finally {
                root.deleteRecursively()
            }
        }

    private fun fixture(): Pair<Context, File> {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("k43RunningInterruptionOptIn") == "true")
        val app = ApplicationProvider.getApplicationContext<Context>()
        check(
            app.packageName == "com.kladde.app.debug" &&
                (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )
        val run = checkNotNull(args.getString("k43InterruptionRun"))
        check(run.matches(Regex("[A-Z0-9]{6,12}")))
        return app to File(app.noBackupFilesDir, "k43-running-interruption-$run")
    }

    private fun stages(context: Context): Int {
        val dir = File(context.noBackupFilesDir, "restore-staging-v1")
        return if (!dir.exists()) 0 else checkNotNull(dir.list()).count { it.startsWith("stage-") }
    }

    private suspend fun writeVerifiedSource(
        context: Context,
        path: File,
    ) {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val source =
            try {
                VaultSession(uuid(), key)
            } finally {
                key.fill(0)
            }
        source.use {
            val db = KladdeDatabaseFactory.openForSession(context, it, VaultOpenMode.CREATE)
            db.entryDao().insert(entry(uuid(), "Independent synthetic portable source"))
            val empty =
                object : BackupCaptureBoundary {
                    override val pendingCount = MutableStateFlow<Int?>(0)

                    override suspend fun beginReadySnapshot() = Closeable {}

                    override suspend fun resolvePending() = Unit
                }
            val document =
                object : NewBackupDocument {
                    override fun openNewOutput() = path.outputStream()

                    override fun reopenInput() = path.inputStream()
                }
            val snapshot = RoomBackupSnapshot(db, it, empty) { System.currentTimeMillis() }
            val result =
                VerifyBackup(snapshot, { it.isOpen }) {}
                    .write(document, TEST_PHRASE.toCharArray()) {}
            assertTrue("The independent ordinary K42 writer must verify this positive archive", result is BackupOutcome.Verified)
        }
    }

    // Known test bytes for this independently created synthetic Room only. Never an active journal key.
    private fun reopenableSession(generation: String): VaultSession {
        val fixtureKey = ByteArray(32) { 0x43 }
        return try {
            VaultSession(generation, fixtureKey)
        } finally {
            fixtureKey.fill(0)
        }
    }

    private fun entry(
        id: String,
        text: String,
    ) = EntryEntity(
        id,
        text,
        1_709_287_200_000L,
        "UTC",
        0,
        "2024-03-01",
        10 * 60,
        createdMs = 1_709_287_200_000L,
        updatedMs = 1_709_287_200_000L,
    )

    private fun evidence(line: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(
            2,
            Bundle().apply {
                putString("stream", "\nK43_RUNNING $line\n")
            },
        )
    }

    private class Scratch(
        base: Context,
        private val root: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

        override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
    }

    private class PausedInput(
        delegate: InputStream,
    ) : FilterInputStream(delegate) {
        private val gate = CountDownLatch(1)
        val prefixReadAndNextReadWaiting = CompletableDeferred<Long>()
        private var headBytes = 0
        private var firstByteAt = 0L

        override fun read(): Int {
            holdIfPrefixComplete()
            val v = super.read()
            if (v != -1) count(1)
            return v
        }

        override fun read(
            bytes: ByteArray,
            offset: Int,
            want: Int,
        ): Int {
            if (want == 0) return 0
            holdIfPrefixComplete()
            val actual = super.read(bytes, offset, if (headBytes < PREFIX) minOf(want, PREFIX - headBytes) else want)
            if (actual > 0) count(actual)
            return actual
        }

        private fun count(n: Int) {
            if (headBytes == 0) firstByteAt = SystemClock.elapsedRealtimeNanos()
            headBytes += n
        }

        private fun holdIfPrefixComplete() {
            if (headBytes < PREFIX || prefixReadAndNextReadWaiting.isCompleted) return
            prefixReadAndNextReadWaiting.complete(firstByteAt)
            check(gate.await(10, TimeUnit.SECONDS)) { "The synthetic reader was not released" }
        }

        fun release() = gate.countDown()
    }

    private companion object {
        const val PREFIX = 64
        const val TARGET = "K43 interrupted check original committed marker"

        // A nonsecret phrase used only for this independent positive fixture.
        const val TEST_PHRASE = "generated K43 running interruption fixture"

        fun uuid() = UUID.randomUUID().toString()
    }
}
