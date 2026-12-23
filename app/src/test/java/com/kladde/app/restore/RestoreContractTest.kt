package com.kladde.app.restore

import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.WrappedSecret
import com.kladde.app.vault.WrappedVaultMetadata
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID

class RestoreContractTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun newerIncomingWorkLeavesUnchangedSelection() =
        runBlocking {
            val fixture = fixture()
            val plan = fixture.plan
            val engine = GenerationSwitch(fixture.disk())
            val events = mutableListOf<String>()
            val result =
                engine.install(plan, { true }, {
                    fixture.stageCandidate()
                    events.add("verified separate candidate")
                }, {
                    events.add("incoming capture prevents admission")
                    null
                }, fixture::discard)
            assertEquals(ReplacementResult.NOT_APPLIED, result)
            assertEquals(listOf("verified separate candidate", "incoming capture prevents admission"), events)
            assertEquals(plan.previous, fixture.disk().selected())
            assertNull(fixture.disk().plan())
            assertEquals("unrelated existing journal", fixture.oldFile.readText())
            assertFalse(fixture.candidateFile.exists())
        }

    @Test fun recreatedCoordinatorWaitsForTheExistingPublication() =
        runBlocking {
            val fixture = fixture()
            val entered = CompletableDeferred<Unit>()
            val allowPublish = CompletableDeferred<Unit>()
            val install =
                async {
                    GenerationSwitch(fixture.disk()).install(fixture.plan, { true }, {
                        fixture.stageCandidate()
                        entered.complete(Unit)
                        allowPublish.await()
                        true
                    }, ::permit, fixture::discard)
                }
            entered.await()
            val recover =
                async(start = CoroutineStart.UNDISPATCHED) {
                    GenerationSwitch(fixture.disk()).recover(fixture::read, { true }, fixture::discard)
                }
            assertFalse(recover.isCompleted)
            assertTrue(fixture.oldFile.exists())
            allowPublish.complete(Unit)
            assertEquals(ReplacementResult.SELECTED_AWAITING_COLD_OPEN, install.await())
            assertEquals(GenerationRecovery.RESTORED, recover.await())
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
        }

    @Test fun coldBeforePointerSelectsTheUnchangedOldJournal() =
        runBlocking {
            val fixture = fixture()
            fixture.disk().prepare(fixture.plan)
            fixture.stageCandidate()
            val result =
                GenerationSwitch(fixture.disk()).recover(
                    { error("Do not open the unselected candidate") },
                    { error("Do not reconcile unchanged old jobs") },
                    fixture::discard,
                )
            assertEquals(GenerationRecovery.KEPT_PREVIOUS, result)
            assertEquals(fixture.plan.previous, fixture.disk().selected())
            assertEquals("unrelated existing journal", fixture.oldFile.readText())
            assertFalse(fixture.candidateFile.exists())
            assertNull(fixture.disk().plan())
        }

    @Test fun coldAfterSwitchKeepsPreviousUntilVerifiedAndReconciled() =
        runBlocking {
            val fixture = fixture()
            val engine = GenerationSwitch(fixture.disk())
            val installed =
                engine.install(fixture.plan, { true }, {
                    fixture.stageCandidate()
                    true
                }, ::permit, fixture::discard)
            assertEquals(ReplacementResult.SELECTED_AWAITING_COLD_OPEN, installed)
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
            assertEquals("unrelated existing journal", fixture.oldFile.readText())

            val pending =
                GenerationSwitch(fixture.disk()).recover({ GenerationReadability.NOT_CHECKED }, {
                    error("A canceled or unavailable credential cannot reconcile")
                }, fixture::discard)
            assertEquals(GenerationRecovery.NEEDS_RECOVERY, pending)
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
            assertTrue(fixture.oldFile.exists())
            assertEquals(fixture.plan, fixture.disk().plan())

            val result =
                GenerationSwitch(fixture.disk()).recover(fixture::read, {
                    assertEquals("restored journal with stable IDs", fixture.candidateFile.readText())
                    assertEquals("unrelated existing journal", fixture.oldFile.readText())
                    true
                }, fixture::discard)
            assertEquals(GenerationRecovery.RESTORED, result)
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
            assertFalse(fixture.oldFile.exists())
            assertNull(fixture.disk().plan())
        }

    @Test fun missingNewGenerationRollsBackToRealPriorData() =
        runBlocking {
            val fixture = fixture()
            val disk = fixture.disk()
            disk.prepare(fixture.plan)
            disk.publish(fixture.plan.candidate)
            val observed = mutableListOf<WrappedVaultMetadata>()
            val cold =
                GenerationSwitch(fixture.disk()).recover(fixture::read, {
                    observed.add(it)
                }, fixture::discard)
            assertEquals(GenerationRecovery.ROLLED_BACK, cold)
            assertEquals(listOf(fixture.plan.previous), observed)
            assertEquals(fixture.plan.previous, fixture.disk().selected())
            assertEquals("unrelated existing journal", fixture.oldFile.readText())
        }

    @Test fun firstInstallRollbackUsesKnownEmptyStateEvenWithTheCreationMarker() =
        runBlocking {
            val fixture = fixture(empty = true)
            val disk = fixture.disk()
            disk.prepare(fixture.plan)
            disk.publish(fixture.plan.candidate)
            val cold = GenerationSwitch(fixture.disk()).recover(fixture::read, { error("No prior journal") }, fixture::discard)
            assertEquals(GenerationRecovery.ROLLED_BACK, cold)
            assertNull(fixture.disk().selected())
            assertNull(fixture.disk().plan())
            val again =
                GenerationSwitch(fixture.disk()).install(fixture.plan, { true }, {
                    fixture.stageCandidate()
                    true
                }, ::permit, fixture::discard)
            assertEquals(ReplacementResult.SELECTED_AWAITING_COLD_OPEN, again)
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
        }

    @Test fun interruptedRollbackReconcilesPriorGenerationBeforeDroppingPlan() =
        runBlocking {
            val fixture = fixture()
            val disk = fixture.disk()
            disk.prepare(fixture.plan)
            disk.publish(fixture.plan.candidate)
            val intermediate = GenerationSwitch(fixture.disk()).recover(fixture::read, { false }, fixture::discard)
            assertEquals(GenerationRecovery.NEEDS_RECOVERY, intermediate)
            assertEquals(fixture.plan.previous, fixture.disk().selected())
            assertTrue(fixture.disk().plan()!!.rollbackInProgress)
            val complete =
                GenerationSwitch(
                    fixture.disk(),
                ).recover({ error("already selected") }, { it == fixture.plan.previous }, fixture::discard)
            assertEquals(GenerationRecovery.KEPT_PREVIOUS, complete)
            assertNull(fixture.disk().plan())
        }

    @Test fun lostSyncAcknowledgmentPreservesTheSelectedGenerationForRecovery() =
        runBlocking {
            val fixture = fixture()
            val disk = fixture.disk()
            val uncertain =
                object : GenerationSelection by disk {
                    override fun publish(value: WrappedVaultMetadata?) {
                        disk.publish(value)
                        throw java.io.IOException("Synthetic late acknowledgement failure")
                    }
                }
            val result =
                GenerationSwitch(uncertain).install(
                    fixture.plan,
                    { true },
                    {
                        fixture.stageCandidate()
                        true
                    },
                    ::permit,
                    fixture::discard,
                )
            assertEquals(ReplacementResult.NEEDS_RECOVERY, result)
            assertEquals(fixture.plan.candidate, fixture.disk().selected())
            assertEquals(fixture.plan, fixture.disk().plan())
            assertTrue(fixture.oldFile.exists())
            assertTrue(fixture.candidateFile.exists())
            assertEquals(
                GenerationRecovery.RESTORED,
                GenerationSwitch(fixture.disk()).recover(fixture::read, { true }, fixture::discard),
            )
        }

    @Test fun staleReviewAfterWriterQuiescenceCannotPublish() =
        runBlocking {
            val fixture = fixture()
            var stillCurrent = true
            val result =
                GenerationSwitch(fixture.disk()).install(
                    fixture.plan,
                    { stillCurrent },
                    {
                        fixture.stageCandidate()
                        true
                    },
                    { publish ->
                        stillCurrent = false
                        publish()
                    },
                    fixture::discard,
                )
            assertEquals(ReplacementResult.NOT_APPLIED, result)
            assertEquals(fixture.plan.previous, fixture.disk().selected())
            assertFalse(fixture.candidateFile.exists())
        }

    private fun fixture(empty: Boolean = false): Fixture {
        val root = folder.newFolder()
        val old = if (empty) null else metadata()
        val candidate = metadata()
        return Fixture(root, ReplacementPlan(old, candidate)).also {
            if (old != null) {
                it.oldFile.writeText("unrelated existing journal")
                it.disk().publish(old)
            }
        }
    }

    private fun metadata() = WrappedVaultMetadata(UUID.randomUUID().toString(), WrappedSecret("fixture", "fixture"), true)

    private suspend fun permit(publish: suspend () -> ReplacementResult) = publish()

    private class Fixture(
        private val root: File,
        val plan: ReplacementPlan,
    ) {
        val oldFile get() = path(checkNotNull(plan.previous))
        val candidateFile get() = path(plan.candidate)

        fun disk() = FileGenerationSelection(root, FileVaultMetadataStore(File(root, "metadata.json")))

        fun stageCandidate() = candidateFile.writeText("restored journal with stable IDs")

        fun read(value: WrappedVaultMetadata) = if (path(value).isFile) GenerationReadability.VERIFIED else GenerationReadability.UNREADABLE

        fun discard(value: WrappedVaultMetadata) {
            path(value).delete()
        }

        private fun path(value: WrappedVaultMetadata) = File(root, value.generationId)
    }
}
