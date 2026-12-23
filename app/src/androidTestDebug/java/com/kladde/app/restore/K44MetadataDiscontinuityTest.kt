package com.kladde.app.restore

import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.vault.publishMetadataFile
import com.kladde.app.vault.syncDirectory
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class K44MetadataDiscontinuityTest {
    @Test fun writeAndHoldAtMetadataBoundaries(): Unit =
        runBlocking {
            val run = fixtureRun()
            Files.createDirectory(run.directory.toPath())
            val committed = Case.COMMITTED.seed(run)
            val missing = Case.MISSING_RECEIPT.seed(run)
            for (fixture in listOf(committed, missing)) {
                assertEquals(ReplacementResult.SELECTED_AWAITING_COLD_OPEN, fixture.install { publish -> publish() })
            }

            val prepared = Case.PREPARED.seed(run)
            prepared.install {
                val ordered = listOf(prepared, committed, missing)
                val pid = Process.myPid()
                val at = SystemClock.elapsedRealtimeNanos()
                val witness = listOf(run.id, pid.toString(), at.toString()) + ordered.map { it.unsettledState() }
                publishMetadataFile(run.witness.toPath(), witness.joinToString("\n").encodeToByteArray())
                assertEquals(witness, run.witness.readLines())
                report("K44_METADATA_READY run=${run.id} pid=$pid atNs=$at")
                awaitCancellation()
            }
            error("Writer returned before the disposable package was stopped")
        }

    @Test fun recoverMetadataInNewProcess(): Unit =
        runBlocking {
            val run = fixtureRun()
            assertTrue(Files.isDirectory(run.directory.toPath(), NOFOLLOW_LINKS))
            assertTrue(Files.isRegularFile(run.witness.toPath(), NOFOLLOW_LINKS))
            val witness = run.witness.readLines()
            assertEquals(3 + Case.entries.size, witness.size)
            assertEquals(run.id, witness[0])
            val recordedWriter = witness[1].toInt()
            val observedWriter = checkNotNull(arguments.getString("kladdeK44MetadataWriterPid")).toInt()
            assertTrue(observedWriter > 0)
            assertEquals(observedWriter, recordedWriter)
            val reader = Process.myPid()
            assertNotEquals(recordedWriter, reader)
            val beforeNs = witness[2].toLong()
            val afterNs = SystemClock.elapsedRealtimeNanos()
            assertTrue(beforeNs > 0L && afterNs > beforeNs)

            val fixtures = Case.entries.map { it.reopen(run) }
            assertEquals(witness.drop(3), fixtures.map { it.unsettledState() })
            for (fixture in fixtures) {
                val (previous, candidate) = fixture.plan
                checkNotNull(previous)
                val keep = if (fixture.case == Case.COMMITTED) candidate else previous
                val discard = if (keep == candidate) previous else candidate
                if (fixture.case == Case.MISSING_RECEIPT) assertTrue(fixture.removeReceipt(candidate))

                val reads = mutableListOf<String>()
                val reconciled = mutableListOf<String>()
                val discarded = mutableListOf<String>()
                val disk = fixture.selection()
                val result =
                    GenerationSwitch(disk).recover(
                        reopen = { value ->
                            reads.add(value.generationId)
                            if (fixture.matchesReceipt(value)) GenerationReadability.VERIFIED else GenerationReadability.UNREADABLE
                        },
                        reconcileSelected = { value ->
                            assertEquals(keep, value)
                            assertEquals(keep, disk.selected())
                            assertTrue(fixture.matchesReceipt(value))
                            reconciled.add(value.generationId)
                            true
                        },
                        discardUnselected = { value ->
                            assertEquals(discard, value)
                            assertEquals(keep, disk.selected())
                            if (fixture.case == Case.MISSING_RECEIPT) {
                                assertEquals(fixture.plan.copy(rollbackInProgress = true), disk.plan())
                            }
                            fixture.discardUnselected(value)
                            discarded.add(value.generationId)
                        },
                    )
                assertEquals(fixture.case.result, result)
                assertEquals(
                    when (fixture.case) {
                        Case.PREPARED -> emptyList<String>()
                        Case.COMMITTED -> listOf(candidate.generationId)
                        Case.MISSING_RECEIPT -> listOf(candidate.generationId, previous.generationId)
                    },
                    reads,
                )
                assertEquals(if (fixture.case == Case.PREPARED) emptyList() else listOf(keep.generationId), reconciled)
                assertEquals(listOf(discard.generationId), discarded)
                fixture.assertSettled(keep, discard)

                val repeat =
                    GenerationSwitch(fixture.selection()).recover(
                        reopen = { error("A settled pointer requires no receipt read") },
                        reconcileSelected = { error("A settled pointer requires no reconciliation") },
                        discardUnselected = { error("A settled pointer must not discard twice") },
                    )
                assertEquals(GenerationRecovery.NO_PENDING_SWITCH, repeat)
                fixture.assertSettled(keep, discard)
                report("K44_METADATA_CASE run=${run.id} case=${fixture.case.name} result=$result repeat=$repeat pid=$reader")
            }
            report("K44_METADATA_DONE run=${run.id} writer=$recordedWriter reader=$reader freshPidGapNs=${afterNs - beforeNs}")
        }

    private data class Run(
        val id: String,
        val directory: File,
    ) {
        val witness = File(directory, "writer-witness")
    }

    private enum class Case(
        val result: GenerationRecovery,
    ) {
        PREPARED(GenerationRecovery.KEPT_PREVIOUS),
        COMMITTED(GenerationRecovery.RESTORED),
        MISSING_RECEIPT(GenerationRecovery.ROLLED_BACK),
        ;

        fun seed(run: Run): Fixture {
            val home = File(run.directory, name)
            Files.createDirectory(home.toPath())
            val previous = stub()
            return Fixture(run.id, home, this, ReplacementPlan(previous, stub())).also {
                it.writeReceipt(previous)
                it.selection().publish(previous)
            }
        }

        fun reopen(run: Run): Fixture {
            val home = File(run.directory, name)
            assertTrue(Files.isDirectory(home.toPath(), NOFOLLOW_LINKS))
            return Fixture(run.id, home, this, checkNotNull(selectionAt(home).plan()))
        }

        private fun stub() =
            WrappedVaultMetadata(
                generationId = UUID.randomUUID().toString(),
                wrappedDbKey = WrappedSecret("fixture", "fixture"),
                setupComplete = true,
            )
    }

    private class Fixture(
        val run: String,
        val home: File,
        val case: Case,
        val plan: ReplacementPlan,
    ) {
        fun selection() = selectionAt(home)

        suspend fun install(publishSafely: suspend (suspend () -> ReplacementResult) -> ReplacementResult?): ReplacementResult =
            GenerationSwitch(selection()).install(
                plan,
                current = { true },
                stageAndReopen = {
                    writeReceipt(plan.candidate)
                    matchesReceipt(plan.candidate)
                },
                publishSafely = publishSafely,
                discardUnselected = ::discardUnselected,
            )

        fun unsettledState(): String {
            val previous = checkNotNull(plan.previous)
            val disk = selection()
            assertEquals(plan, disk.plan())
            assertFalse(plan.rollbackInProgress)
            val selected = if (case == Case.PREPARED) previous else plan.candidate
            assertEquals(selected, disk.selected())
            assertTrue(matchesReceipt(previous))
            assertTrue(matchesReceipt(plan.candidate))
            return listOf(case.name, previous.generationId, plan.candidate.generationId, selected.generationId)
                .joinToString(":")
        }

        fun assertSettled(
            keep: WrappedVaultMetadata,
            discard: WrappedVaultMetadata,
        ) {
            val disk = selection()
            assertEquals(keep, disk.selected())
            assertNull(disk.plan())
            assertTrue(matchesReceipt(keep))
            assertFalse(receipt(discard).exists())
        }

        fun writeReceipt(value: WrappedVaultMetadata) {
            val path = receipt(value)
            assertTrue(path.createNewFile())
            FileOutputStream(path).use {
                it.write(receiptText(value).encodeToByteArray())
                it.fd.sync()
            }
            syncDirectory(home.toPath())
        }

        fun removeReceipt(value: WrappedVaultMetadata): Boolean =
            Files.deleteIfExists(receipt(value).toPath()).also { if (it) syncDirectory(home.toPath()) }

        fun matchesReceipt(value: WrappedVaultMetadata): Boolean {
            val path = receipt(value)
            return Files.isRegularFile(path.toPath(), NOFOLLOW_LINKS) && path.readText() == receiptText(value)
        }

        fun discardUnselected(value: WrappedVaultMetadata) {
            assertNotEquals(value.generationId, selection().selected()?.generationId)
            removeReceipt(value)
        }

        private fun receipt(value: WrappedVaultMetadata) = File(home, "${value.generationId}.fixture-receipt")

        private fun receiptText(value: WrappedVaultMetadata) = "$run:${case.name}:${value.generationId}"
    }

    private fun fixtureRun(): Run {
        assumeTrue(arguments.getString("kladdeK44MetadataFixture") == "disposable")
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.kladde.app.debug", app.packageName)
        assertEquals(37, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertNotEquals(UserHandle.getUserHandleForUid(0), Process.myUserHandle())
        val id = checkNotNull(arguments.getString("kladdeK44MetadataRun"))
        assertEquals(id, UUID.fromString(id).toString())
        val root = File(app.cacheDir, "k44-metadata-discontinuity-test")
        if (!root.mkdir()) assertTrue(Files.isDirectory(root.toPath(), NOFOLLOW_LINKS))
        return Run(id, File(root, id))
    }

    private companion object {
        val arguments get() = InstrumentationRegistry.getArguments()

        fun selectionAt(home: File) = FileGenerationSelection(home, FileVaultMetadataStore(File(home, "metadata.json")))

        fun report(line: String) {
            InstrumentationRegistry.getInstrumentation().sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
        }
    }
}
