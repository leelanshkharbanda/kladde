package com.kladde.app.inbox

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

class CaptureInboxCutoffTest {
    @Test fun emptyCutoffBlocksConcurrentEnqueueUntilReleasedAndIsIdempotent() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val grant = checkNotNull(inbox.activateInlineReplies())
            val session =
                inbox.openSession(
                    open = { _, cipher -> cipher.copyOfRange(1, cipher.size) },
                    vaultIsOpen = { true },
                    apply = ApplyCapture { emptySet() },
                )
            session.use {
                val cutoff = checkNotNull(inbox.acquireEmptyCutoff(it))
                assertEquals(0, it.pendingCount.value)

                val started = CompletableDeferred<Unit>()
                val enqueueJob =
                    async {
                        started.complete(Unit)
                        inbox.enqueue(grant, UUID(0, 10), "after-cutoff".encodeToByteArray())
                    }
                started.await()
                delay(30)
                assertTrue("Enqueue must wait for active backup cutoff", enqueueJob.isActive)
                assertTrue(storage.state.pending.isEmpty())

                cutoff.close()
                cutoff.close()

                assertEquals(CaptureAdmission.Queued, enqueueJob.await())
                assertEquals(1, it.pendingCount.value)
            }
        }

    @Test fun cutoffRefusesWhenVisitsOrInlineRepliesArePending() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val visitGrant = checkNotNull(inbox.activateVisits())
            val inlineGrant = checkNotNull(inbox.activateInlineReplies())
            val session =
                inbox.openSession(
                    open = { _, cipher -> cipher.copyOfRange(1, cipher.size) },
                    vaultIsOpen = { true },
                    apply = ApplyCapture { emptySet() },
                )
            session.use {
                assertEquals(CaptureAdmission.Queued, inbox.enqueue(visitGrant, UUID(0, 1), byteArrayOf(1)))
                assertNull(inbox.acquireEmptyCutoff(it))
                assertEquals(1, it.pendingCount.value)

                assertEquals(CaptureAdmission.Queued, inbox.enqueue(inlineGrant, UUID(0, 2), byteArrayOf(2)))
                assertNull(inbox.acquireEmptyCutoff(it))
                assertEquals(2, it.pendingCount.value)
            }
        }

    @Test fun cutoffFailsClosedOnUnreadableStorageOrClosedSession() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val session =
                inbox.openSession(
                    open = { _, cipher -> cipher.copyOfRange(1, cipher.size) },
                    vaultIsOpen = { true },
                    apply = ApplyCapture { emptySet() },
                )
            storage.readable = false
            assertNull(inbox.acquireEmptyCutoff(session))
            assertNull(session.pendingCount.value)

            storage.readable = true
            session.close()
            assertNull(inbox.acquireEmptyCutoff(session))
        }

    @Test fun cutoffAcquiresCleanlyAfterPendingCaptureDrains() =
        runBlocking {
            val storage = TestStorage()
            val inbox = inbox(storage)
            val grant = checkNotNull(inbox.activateVisits())
            val op = UUID(0, 77)
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(grant, op, byteArrayOf(9)))
            val session =
                inbox.openSession(
                    open = { _, cipher -> cipher.copyOfRange(1, cipher.size) },
                    vaultIsOpen = { true },
                    apply = ApplyCapture { samples -> samples.map { it.id.operation }.toSet() },
                )
            session.use {
                assertNull(inbox.acquireEmptyCutoff(it))
                assertEquals(1, it.pendingCount.value)

                assertEquals(CaptureResolution(1, 0), it.resolvePending())
                val cutoff = inbox.acquireEmptyCutoff(it)
                assertNotNull(cutoff)
                cutoff?.close()
                assertEquals(0, it.pendingCount.value)
            }
        }

    private class TestStorage : CaptureInboxStorage {
        var state = InboxSnapshot()
        var readable = true

        override fun load(): InboxSnapshot {
            if (!readable) throw IOException("synthetic unreadable inbox")
            return state
        }

        override fun store(snapshot: InboxSnapshot) {
            state = snapshot
        }
    }

    private fun inbox(storage: CaptureInboxStorage) =
        CaptureInbox(GENERATION, storage, SealCapture { _, plaintext -> byteArrayOf(7) + plaintext }) { true }

    private companion object {
        const val GENERATION = "b4ebbebb-f4a0-4da2-8a31-9303895259eb"
    }
}
