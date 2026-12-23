package com.kladde.app.inbox

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class VisitCaptureInboxTest {
    @Test fun revocationPurgesOnlyAdmittedVisitsAndOldRevisionCannotBeReactivated() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val one = grant(3)
            val id = UUID(0, 1)
            assertFalse(inbox.isAdmitted(one))
            assertTrue(inbox.grant(one))
            assertTrue(inbox.isAdmitted(one))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(one, id, byteArrayOf(1)))
            assertEquals(CaptureAdmission.AlreadyQueued, inbox.enqueue(one, id, byteArrayOf(1)))
            assertEquals(CaptureAdmission.Inactive, inbox.enqueue(grant(4), id, byteArrayOf(1)))

            assertTrue(inbox.revoke(one))
            assertTrue(inbox.revoke(one))
            assertFalse(inbox.isAdmitted(one))
            assertFalse(inbox.grant(one))
            assertTrue(storage.state.pending.isEmpty())

            val two = grant(4)
            assertTrue(inbox.grant(two))
            assertFalse(inbox.revoke(one))
            assertTrue(inbox.isAdmitted(two))
        }

    @Test fun staleGenerationAfterSealingDoesNotPersistOrAcknowledgeVisit() =
        runBlocking {
            val storage = TestStorage()
            var generationStillSelected = true
            val inbox =
                CaptureInbox(
                    GENERATION,
                    storage,
                    SealCapture { _, plaintext ->
                        generationStillSelected = false
                        seal(plaintext)
                    },
                ) { generationStillSelected }
            val active = grant(1)
            assertTrue(inbox.grant(active))
            val before = storage.writes
            assertEquals(CaptureAdmission.Inactive, inbox.enqueue(active, UUID(0, 1), byteArrayOf(8)))
            assertEquals(before, storage.writes)
            assertTrue(storage.state.pending.isEmpty())
            assertFalse(inbox.isAdmitted(active))
        }

    @Test fun onlySettledOperationsRetireAndReplayDoesNotDuplicateQueueItems() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val active = grant(1)
            val settled = UUID(0, 1)
            val stillOpen = UUID(0, 2)
            assertTrue(inbox.grant(active))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(active, settled, byteArrayOf(4)))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(active, stillOpen, byteArrayOf(5)))
            var seen = emptyList<OpenedVisitSample>()
            inbox
                .openSession(
                    OpenCapture { _, ciphertext -> ciphertext.copyOfRange(1, ciphertext.size) },
                    { true },
                    ApplyCapture { cohort ->
                        assertEquals(listOf(4, 5), cohort.map { it.bytes.single().toInt() })
                        seen = cohort.toList()
                        setOf(settled)
                    },
                ).use { session ->
                    assertEquals(CaptureResolution(1, 1), session.resolvePending())
                }
            assertEquals(listOf(stillOpen), storage.state.pending.map { it.id.operation })
            assertTrue(seen.all { it.bytes.all { byte -> byte == 0.toByte() } })
            assertEquals(CaptureAdmission.AlreadyQueued, inbox.enqueue(active, settled, byteArrayOf(4)))
            assertEquals(listOf(stillOpen), storage.state.pending.map { it.id.operation })
        }

    @Test fun ownerStopAndReenableAfterRestartUsesThePersistedRevision() =
        runBlocking {
            val storage = TestStorage()
            val first = inbox(storage)
            val before = checkNotNull(first.activateVisits())
            assertEquals(CaptureAdmission.Queued, first.enqueue(before, UUID(0, 3), byteArrayOf(7)))

            val restarted = inbox(storage)
            assertEquals(before, restarted.activateVisits())
            assertTrue(restarted.stopVisits())
            assertFalse(restarted.isAdmitted(before))
            assertTrue(storage.state.pending.isEmpty())
            val after = checkNotNull(inbox(storage).activateVisits())
            assertEquals(before.revision + 1, after.revision)
            assertFalse(restarted.isAdmitted(before))
            assertTrue(restarted.isAdmitted(after))
        }

    @Test fun corruptStorageIsNotTreatedAsAnEmptyInbox() =
        runBlocking {
            val storage = TestStorage().apply { readable = false }
            val inbox = inbox(storage)
            val active = grant(1)
            assertFalse(inbox.grant(active))
            assertFalse(inbox.isAdmitted(active))
            assertEquals(CaptureAdmission.StorageUnavailable, inbox.enqueue(active, UUID(0, 1), byteArrayOf(1)))
            assertEquals(0, storage.writes)
        }

    @Test fun settledArrivalInvalidatesApprovalAndOldWritersWaitForPublication() =
        runBlocking {
            val durable = TestStorage()
            var selected = true
            val inbox = CaptureInbox(GENERATION, durable, SealCapture { _, bytes -> seal(bytes) }) { selected }
            val grant = checkNotNull(inbox.activateVisits())
            val session =
                inbox.openSession(
                    OpenCapture { _, sealed -> sealed.copyOfRange(1, sealed.size) },
                    { selected },
                    ApplyCapture { captures -> captures.mapTo(mutableSetOf()) { it.id.operation } },
                )

            val previous = checkNotNull(inbox.replacementEpoch(session))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(grant, UUID(0, 93), byteArrayOf(2)))
            assertEquals(CaptureResolution(1, 0), session.resolvePending())
            assertNull(inbox.publishReplacement<Boolean>(previous) { error("An old approval cannot publish") })

            val current = checkNotNull(inbox.replacementEpoch(session))
            var sameProcessWrite: kotlinx.coroutines.Deferred<CaptureAdmission>? = null
            assertEquals(
                true,
                inbox.publishReplacement(current) {
                    session.close()
                    val pending =
                        async(start = CoroutineStart.UNDISPATCHED) {
                            inbox.enqueue(grant, UUID(0, 94), byteArrayOf(3))
                        }
                    sameProcessWrite = pending
                    assertFalse(pending.isCompleted)
                    selected = false
                    true
                },
            )
            assertEquals(CaptureAdmission.Inactive, checkNotNull(sameProcessWrite).await())
            assertTrue(durable.state.pending.isEmpty())
        }

    private class TestStorage : CaptureInboxStorage {
        var state = InboxSnapshot()
        var writes = 0
        var readable = true

        override fun load(): InboxSnapshot {
            if (!readable) throw IOException("synthetic bad read")
            return state
        }

        override fun store(snapshot: InboxSnapshot) {
            writes++
            state = snapshot
        }
    }

    private fun inbox(storage: CaptureInboxStorage) =
        CaptureInbox(GENERATION, storage, SealCapture { _, plaintext -> seal(plaintext) }) { true }

    private fun grant(revision: Long) = CaptureGrant(GENERATION, CaptureKind.VISIT, revision)

    private fun seal(plaintext: ByteArray) = byteArrayOf(11) + plaintext

    private companion object {
        const val GENERATION = "b4ebbebb-f4a0-4da2-8a31-9303895259eb"
    }
}
