package com.kladde.app.database

import android.database.sqlite.SQLiteConstraintException
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.vault.AndroidDeviceCredential
import com.kladde.app.vault.AndroidKeystoreKeyWrapper
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultFixtureActivity
import com.kladde.app.vault.VaultState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.Instant
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class KladdeDatabaseProcessTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val time = Instant.parse("2026-10-20T18:29:00Z").toEpochMilli()
    private val entry =
        EntryEntity(
            id = "390ad8fd-efda-419f-b287-e67590d6e081",
            body = "Café ☕😀 @ana $MARKER",
            occurredMs = time,
            zoneId = "Asia/Kolkata",
            offsetSec = 19_800,
            localDay = "2026-10-20",
            minute = 1439,
            createdMs = time,
            updatedMs = time,
        )
    private val person =
        PersonEntity(
            id = "aaa22104-2907-480f-9177-9126fcbf25b4",
            handle = "ana",
            handleKey = "ana",
            displayName = "Anā",
            createdMs = time,
            updatedMs = time,
        )
    private val mention = MentionEntity(entry.id, 9, 13, person.id)

    @Test
    fun seed() =
        runFixture {
            assertEquals(VaultState.New, controller.initialize())
            val opened = controller.createVault { authenticate() } as VaultState.Open
            db.withTransaction {
                db.entryDao().insert(entry)
                db.peopleDao().insertPerson(person)
                db.peopleDao().insertMentions(listOf(mention))
                db.searchDao().upsertDocument(entry.id, entry.body)
            }
            verifyCommitted()
            assertLockedReaders()
            assertCiphertextHasNoMarker(databaseFile(opened.session.generationId))
            report("K04_SEEDED")
        }

    @Test
    fun coldRead() =
        runFixture {
            assertTrue(controller.initialize() is VaultState.Locked)
            val result =
                coroutineScope {
                    val firstProgress =
                        async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                            controller.state.first { it is VaultState.Opening }
                            SystemClock.elapsedRealtimeNanos()
                        }
                    var startNs = 0L
                    val opened =
                        controller.unlock {
                            authenticate().also { if (it == AuthResult.Success) startNs = SystemClock.elapsedRealtimeNanos() }
                        } as VaultState.Open
                    verifyCommitted()
                    val doneNs = SystemClock.elapsedRealtimeNanos()
                    val progressNs = withTimeout(2_000) { firstProgress.await() }
                    check(startNs > 0 && progressNs in startNs..doneNs)
                    assertLockedReaders()
                    assertCiphertextHasNoMarker(databaseFile(opened.session.generationId))
                    "K04_PROGRESS_NS=${progressNs - startNs} K04_DURABLE_NS=${doneNs - startNs}"
                }
            report(result)
        }

    @Test
    fun interruptWrite() =
        runFixture {
            unlock()
            verifyCommitted()
            db.withTransaction {
                stageReplacement()
                assertEquals(listOf(entry.id), db.searchDao().matchEntryIds("\"replacement\"*"))
                report("K04_TRANSACTION_PENDING")
                awaitCancellation()
            }
        }

    @Test
    fun denyMissingFile() =
        runFixture {
            val locked = controller.initialize() as VaultState.Locked
            val file = databaseFile(locked.generationId)
            val unavailable = File(file.parentFile, "${file.name}.k04-temporary")
            val metadataBefore = metadata.readBytes()
            check(file.isFile && !unavailable.exists())
            val databaseBefore = file.readBytes()
            check(file.renameTo(unavailable))
            try {
                assertEquals(
                    VaultState.RecoveryRequired(RecoveryReason.DATA_FILE_MISSING, locked.generationId, false),
                    controller.unlock { authenticate() },
                )
                assertFalse(file.exists())
                assertTrue("Encrypted database changed", databaseBefore.contentEquals(unavailable.readBytes()))
                assertTrue("Vault metadata changed", metadataBefore.contentEquals(metadata.readBytes()))
            } finally {
                check(!file.exists() && unavailable.renameTo(file))
            }
            unlock()
            verifyCommitted()
            assertLockedReaders()
            report("K04_MISSING_FILE_PRESERVED")
        }

    @Test
    fun rejectInvalidBatch() =
        runFixture {
            unlock()
            val orphan =
                entry.copy(
                    id = "96a9a57d-3135-4fe8-b38c-69b0da857e15",
                    parentId = "dde6480f-1a90-46dd-a05a-2e01f5427957",
                )
            val duplicate = person.copy(id = "d72e5be8-1fc6-4f7d-b83a-ef0135922109")
            for (duplicateHandle in listOf(true, false)) {
                val failure =
                    runCatching {
                        db.withTransaction {
                            db.openHelper.writableDatabase.execSQL("PRAGMA defer_foreign_keys = ON")
                            stageReplacement()
                            db.entryDao().insert(orphan)
                            assertTrue("The orphan must reach the pending transaction", db.entryDao().getById(orphan.id) == orphan)
                            if (duplicateHandle) db.peopleDao().insertPerson(duplicate)
                        }
                    }.exceptionOrNull()
                val constraint = if (duplicateHandle) "UNIQUE constraint failed" else "FOREIGN KEY constraint failed"
                assertTrue(
                    "The expected constraint did not reject the batch",
                    failure is SQLiteConstraintException &&
                        failure.message.orEmpty().contains(constraint),
                )
                verifyCommitted()
            }
            assertLockedReaders()
            report("K04_BATCH_ROLLED_BACK")
        }

    private fun runFixture(check: suspend Fixture.() -> Unit) {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("kladdeK04Fixture") == "disposable")
        assertEquals("com.kladde.app.debug", context.packageName)
        assertEquals(37, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertEquals(DeviceCredentialStatus.AVAILABLE, AndroidDeviceCredential.status(context))
        val runId = checkNotNull(args.getString("kladdeK04RunId"))
        require(UUID.fromString(runId).toString() == runId)
        val metadata = File(context.noBackupFilesDir, "k04-room-fixture/$runId/metadata.json")
        ActivityScenario.launch(VaultFixtureActivity::class.java).use { scenario ->
            lateinit var activity: VaultFixtureActivity
            scenario.onActivity { activity = it }
            val fixture = Fixture(activity, metadata)
            try {
                runBlocking(Dispatchers.IO) { fixture.check() }
            } finally {
                fixture.controller.lock()
            }
        }
    }

    private inner class Fixture(
        private val activity: VaultFixtureActivity,
        val metadata: File,
    ) {
        lateinit var db: KladdeDatabase
            private set
        val controller =
            VaultController(
                metadataStore = FileVaultMetadataStore(metadata),
                keyWrapper = AndroidKeystoreKeyWrapper(),
                credentialStatusProvider = { AndroidDeviceCredential.status(context) },
                openGeneration = { session, mode -> db = KladdeDatabaseFactory.openForSession(context, session, mode) },
            )

        suspend fun authenticate() =
            withContext(Dispatchers.Main) {
                withTimeout(90_000) {
                    AndroidDeviceCredential.authenticate(activity, "Kladde storage test", "Disposable Android fixture")
                }
            }

        suspend fun unlock() {
            assertTrue(controller.unlock { authenticate() } is VaultState.Open)
        }

        suspend fun verifyCommitted() {
            val rows = db.entryDao().getFeedPage(2)
            assertTrue("Committed Unicode body, timestamp, and saved day must remain unchanged", rows == listOf(entry))
            assertEquals(listOf(mention), db.peopleDao().getMentionsForEntry(entry.id))
            assertTrue("Exactly one original person must remain", db.peopleDao().getAllPeople() == listOf(person))
            assertEquals(listOf(entry.id), db.searchDao().matchEntryIds("\"cafe\"*"))
            assertEquals(emptyList<String>(), db.searchDao().matchEntryIds("\"replacement\"*"))
        }

        suspend fun stageReplacement() {
            db.entryDao().update(entry.copy(body = "replacement"))
            db.peopleDao().clearMentions(entry.id)
            db.searchDao().upsertDocument(entry.id, "replacement")
        }

        suspend fun assertLockedReaders() {
            controller.lock()
            controller.awaitClose()
            assertFalse(db.isOpen)
            assertTrue(
                "A stale DAO must not reopen the database",
                runCatching { db.entryDao().getById(entry.id) }.exceptionOrNull() is IllegalStateException,
            )
            assertFalse(db.isOpen)
        }
    }

    private fun databaseFile(generation: String) = context.getDatabasePath(KladdeDatabase.fileNameForGeneration(generation))

    private fun assertCiphertextHasNoMarker(file: File) {
        assertTrue(file.isFile)
        listOf("", "-wal", "-shm", "-journal")
            .map { File(file.path + it) }
            .filter(File::isFile)
            .forEach { assertFalse(it.readBytes().toString(Charsets.ISO_8859_1).contains(MARKER)) }
    }

    private fun report(label: String) {
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$label K04_PID=${Process.myPid()}\n") })
    }

    private companion object {
        const val MARKER = "K04SyntheticDurabilityFixture"
    }
}
