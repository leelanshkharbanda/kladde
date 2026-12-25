package com.kladde.app.restore

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RoomRestoreStage
import com.kladde.app.importer.ValidateRestore
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.KeyWrapper
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class RestoreGenerationRoomTest {
    @Test fun detachedGenerationCanBeSelectedAndColdReopenedWithoutWritingOldJournal() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val scratch = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k44-synthetic-").toFile()
            val source = Scratch(app, File(scratch, "source"))
            val target = Scratch(app, File(scratch, "target"))
            val keys = FixtureKeys()
            var openOld: VaultSession? = null
            try {
                withTimeout(40_000) {
                    val archive = File(scratch, "synthetic-backup.pgp")
                    val password = "ordinary synthetic K44 archive passphrase"
                    val backedUp = writeFixtureArchive(source, keys, archive, password)
                    val old = seedVault(target, keys, "Only in the previous journal")
                    val selection = target.selection()
                    selection.publish(old.first)
                    val active =
                        VaultController(
                            target.metadataStore(),
                            keys,
                            { DeviceCredentialStatus.AVAILABLE },
                            openGeneration = { session, mode -> KladdeDatabaseFactory.openForSession(target, session, mode) },
                        )
                    active.initialize()
                    val oldSession = (active.unlock { AuthResult.Success } as VaultState.Open).session
                    openOld = oldSession
                    assertTrue(oldSession.isOpen)
                    val stage =
                        ValidateRestore({ RoomRestoreStage.open(target) }, 3..KladdeDatabase.CURRENT_VERSION)
                            .read(archive::inputStream, password.toCharArray()) as RestoreOutcome.Preview
                    val receipt = mutableListOf<String>()
                    val admission =
                        object : ReplacementAdmission {
                            override suspend fun readyCutoff(previous: WrappedVaultMetadata?) = ReplacementCutoff(previous?.generationId, 8)

                            override suspend fun withExact(
                                cutoff: ReplacementCutoff,
                                publish: suspend () -> ReplacementResult,
                            ) = if (cutoff.generationId != old.first.generationId || cutoff.captureRevision != 8L) {
                                null
                            } else {
                                publish()
                            }
                        }

                    fun operation() =
                        RestoreReplacement(
                            target,
                            target.selection(),
                            keys,
                            admission,
                            publishPrepared = { expected, cutoff, publish ->
                                active.whileQuiescedForReplacement(expected, publish) { commit ->
                                    admission.withExact(cutoff, commit)
                                }
                            },
                            reconcileSelected = {
                                assertEquals("Only in the previous journal", read(target, keys, old.first).second)
                                receipt.add("reconciled ${it.generationId}")
                            },
                            retire = { receipt.add("can retire ${it.generationId}") },
                        )
                    stage.use {
                        val review = checkNotNull(operation().review(it))
                        assertEquals(old.first, target.selection().selected())
                        assertEquals(
                            ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                            operation().install(review, { true }) { AuthResult.Success },
                        )
                    }
                    val installed = checkNotNull(target.selection().selected())
                    assertFalse(oldSession.isOpen)
                    assertEquals(VaultState.Locked(installed.generationId), active.state.value)
                    assertEquals("Only in the previous journal", read(target, keys, old.first).second)
                    assertTrue(receipt.isEmpty())
                    assertEquals(
                        GenerationRecovery.RESTORED,
                        operation().afterFreshColdUnlock {
                            GenerationReadability.NOT_CHECKED
                        },
                    )
                    assertEquals(listOf("reconciled ${installed.generationId}", "can retire ${old.first.generationId}"), receipt)
                    assertEquals(backedUp.second to "Only in the restored journal", read(target, keys, installed))
                }
            } finally {
                try {
                    openOld?.close()
                } finally {
                    keys.close()
                    scratch.deleteRecursively()
                }
            }
        }

    @Test fun unreadableColdCandidateRollsBackToTheLastOrdinaryWriter() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val scratch = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k44-rollback-").toFile()
            val source = Scratch(app, File(scratch, "source"))
            val target = Scratch(app, File(scratch, "target"))
            val keys = FixtureKeys()
            try {
                withTimeout(40_000) {
                    val archive = File(scratch, "synthetic-backup.pgp")
                    val password = "ordinary synthetic K44 rollback fixture"
                    writeFixtureArchive(source, keys, archive, password)
                    val old = seedVault(target, keys, "Earlier saved draft")
                    val selection = target.selection()
                    selection.publish(old.first)
                    val retired = mutableListOf<String>()
                    val reconciled = mutableListOf<String>()
                    val cutoff = ReplacementCutoff(old.first.generationId, 3)
                    val admission =
                        object : ReplacementAdmission {
                            override suspend fun readyCutoff(previous: WrappedVaultMetadata?) = cutoff.takeIf { previous == old.first }

                            override suspend fun withExact(
                                cutoff: ReplacementCutoff,
                                publish: suspend () -> ReplacementResult,
                            ) = if (cutoff == readyCutoff(selection.selected())) publish() else null
                        }

                    var bound: KladdeDatabase? = null

                    fun controller() =
                        VaultController(
                            target.metadataStore(),
                            keys,
                            { DeviceCredentialStatus.AVAILABLE },
                            openGeneration = { session, mode ->
                                bound = KladdeDatabaseFactory.openForSession(target, session, mode)
                            },
                        )

                    fun operation(active: VaultController) =
                        RestoreReplacement(
                            target,
                            target.selection(),
                            keys,
                            admission,
                            publishPrepared = { expected, cutoff, publish ->
                                active.whileQuiescedForReplacement(expected, publish) { commit ->
                                    admission.withExact(cutoff, commit)
                                }
                            },
                            reconcileSelected = {
                                assertEquals(old.first, it)
                                assertEquals(old.first, target.selection().selected())
                                reconciled.add(it.generationId)
                            },
                            retire = { retired.add(it.generationId) },
                        )

                    val active = controller()
                    active.initialize()
                    val writer = (active.unlock { AuthResult.Success } as VaultState.Open).session
                    val latest = "Synthetic edits saved by the ordinary writer"
                    writer.use {
                        editDraft(checkNotNull(bound), latest)
                        val stage =
                            ValidateRestore({ RoomRestoreStage.open(target) }, 3..KladdeDatabase.CURRENT_VERSION)
                                .read(archive::inputStream, password.toCharArray()) as RestoreOutcome.Preview
                        stage.use {
                            val replace = operation(active)
                            val review = checkNotNull(replace.review(it))
                            assertEquals(
                                ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                                replace.install(review, { true }) { AuthResult.Success },
                            )
                        }
                        assertFalse(writer.isOpen)
                    }
                    val candidate = checkNotNull(target.selection().selected())
                    assertEquals(VaultState.Locked(candidate.generationId), active.state.value)
                    assertTrue(retired.isEmpty())
                    val database = target.getDatabasePath(KladdeDatabase.fileNameForGeneration(candidate.generationId))
                    val detached = File(scratch, "temporarily-unavailable-fixture.db")
                    assertTrue(database.isFile)
                    Files.move(database.toPath(), detached.toPath())

                    // A fresh controller confirms an actual missing synthetic file, not an auth cancellation.
                    bound = null
                    val cold = controller()
                    assertEquals(VaultState.Locked(candidate.generationId), cold.initialize())
                    assertEquals(
                        VaultState.RecoveryRequired(RecoveryReason.DATA_FILE_MISSING, candidate.generationId, false),
                        cold.unlock { AuthResult.Success },
                    )
                    assertEquals(candidate, target.selection().selected())
                    assertTrue(retired.isEmpty())

                    var verified: String? = null
                    val recovery =
                        operation(cold).afterFreshColdUnlock { previous ->
                            assertEquals(old.first, previous)
                            assertEquals(candidate, target.selection().selected())
                            assertTrue(retired.isEmpty())
                            assertEquals(old.second to latest, read(target, keys, previous))
                            verified = previous.generationId
                            GenerationReadability.VERIFIED
                        }
                    assertEquals(GenerationRecovery.ROLLED_BACK, recovery)
                    assertEquals(old.first.generationId, verified)
                    assertEquals(old.first, target.selection().selected())
                    assertEquals(listOf(old.first.generationId), reconciled)
                    assertEquals(listOf(candidate.generationId), retired)
                    assertNull(target.selection().plan())

                    val rolledBack = controller()
                    assertEquals(VaultState.Locked(old.first.generationId), rolledBack.initialize())
                    val reopened = (rolledBack.unlock { AuthResult.Success } as VaultState.Open).session
                    val resumed = "Synthetic edits after the rollback"
                    reopened.use {
                        assertEquals(old.first.generationId, it.generationId)
                        val db = checkNotNull(bound)
                        val draft = checkNotNull(EntriesRepository(db).recover(DraftSlot.New))
                        assertEquals(old.second to latest, draft.stamp.id.value to draft.payload.body)
                        editDraft(db, resumed)
                    }
                    assertEquals(old.second to resumed, read(target, keys, old.first))
                }
            } finally {
                keys.close()
                scratch.deleteRecursively()
            }
        }

    private suspend fun editDraft(
        db: KladdeDatabase,
        text: String,
    ) {
        val entries = EntriesRepository(db)
        val current = checkNotNull(entries.recover(DraftSlot.New))
        checkNotNull(entries.autosave(current.stamp.id, current.stamp.revision + 1, current.payload.copy(body = text)))
    }

    private suspend fun writeFixtureArchive(
        source: Context,
        keys: KeyWrapper,
        archive: File,
        password: String,
    ): Pair<WrappedVaultMetadata, String> =
        seedVault(source, keys, "Only in the restored journal") { db, session ->
            val capture =
                object : BackupCaptureBoundary {
                    override val pendingCount = MutableStateFlow<Int?>(0)

                    override suspend fun resolvePending() = Unit

                    override suspend fun beginReadySnapshot() = Closeable {}
                }
            val snapshot = RoomBackupSnapshot(db, session, capture) { 1_800_000_000_000L }
            val doc =
                object : NewBackupDocument {
                    override fun openNewOutput() = archive.outputStream()

                    override fun reopenInput() = archive.inputStream()
                }
            assertEquals(
                BackupOutcome.Verified(1_800_000_000_000L),
                VerifyBackup(snapshot, { session.isOpen }) {}.write(doc, password.toCharArray()) {},
            )
        }

    private suspend fun seedVault(
        context: Context,
        keys: KeyWrapper,
        text: String,
        after: suspend (KladdeDatabase, VaultSession) -> Unit = { _, _ -> },
    ): Pair<WrappedVaultMetadata, String> {
        val generation = UUID.randomUUID().toString()
        val secret = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, secret)
        val alias = WrappedVaultMetadata.alias(generation)
        val metadata =
            try {
                keys.ensureKey(alias)
                WrappedVaultMetadata(generation, keys.wrap(alias, secret), true)
            } finally {
                secret.fill(0)
            }
        return session.use {
            val db = KladdeDatabaseFactory.openForSession(context, it, VaultOpenMode.CREATE)
            val entries = EntriesRepository(db)
            val draft = checkNotNull(entries.begin(DraftSlot.New))
            val edited = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = text)))
            after(db, it)
            metadata to edited.stamp.id.value
        }
    }

    private suspend fun read(
        context: Context,
        keys: KeyWrapper,
        vault: WrappedVaultMetadata,
    ): Pair<String, String> {
        val secret = keys.unwrap(vault.keystoreAlias, vault.wrappedDbKey)
        val session =
            try {
                VaultSession(vault.generationId, secret)
            } finally {
                secret.fill(0)
            }
        return session.use {
            val db = KladdeDatabaseFactory.openForSession(context, it, VaultOpenMode.EXISTING)
            val draft = checkNotNull(EntriesRepository(db).recover(DraftSlot.New))
            draft.stamp.id.value to draft.payload.body
        }
    }

    private class Scratch(
        base: Context,
        private val dir: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir() = File(dir, "vault").apply { mkdirs() }

        override fun getDatabasePath(name: String) = File(File(dir, "db").apply { mkdirs() }, name)

        private fun selectionDirectory() = File(noBackupFilesDir, "selection")

        fun metadataStore() = FileVaultMetadataStore(File(selectionDirectory(), "metadata.json"))

        fun selection() = FileGenerationSelection(selectionDirectory(), metadataStore())
    }

    private class FixtureKeys :
        KeyWrapper,
        Closeable {
        private val values = mutableMapOf<String, ByteArray>()

        override fun ensureKey(alias: String) = Unit

        override fun hasKey(alias: String) = values.containsKey(alias)

        override fun wrap(
            alias: String,
            plaintext: ByteArray,
        ): WrappedSecret {
            values[alias] = plaintext.copyOf()
            return WrappedSecret("fixture", "fixture")
        }

        override fun unwrap(
            alias: String,
            wrapped: WrappedSecret,
        ) = values.getValue(alias).copyOf()

        override fun close() = values.values.forEach { it.fill(0) }
    }
}
