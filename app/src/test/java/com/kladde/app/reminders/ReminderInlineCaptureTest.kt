package com.kladde.app.reminders

import com.kladde.app.inbox.ApplyCapture
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureInbox
import com.kladde.app.inbox.CaptureInboxStorage
import com.kladde.app.inbox.CaptureKind
import com.kladde.app.inbox.CaptureResolution
import com.kladde.app.inbox.InboxSnapshot
import com.kladde.app.inbox.OpenCapture
import com.kladde.app.inbox.OpenedInlineReply
import com.kladde.app.inbox.OpenedVisitSample
import com.kladde.app.inbox.SealCapture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class ReminderInlineCaptureTest {
    @Test
    fun payloadRoundTripsAndDoesNotLeakTextInToString() {
        val op = UUID.fromString("00000000-0000-0000-0000-000000000042")
        val grant = CaptureGrant(GENERATION, CaptureKind.INLINE_REPLY, 1L)
        val identity = CaptureIdentity(grant, op)
        val secret = "Private evening reflection"
        val sample =
            InlineReplySample(
                operation = op,
                text = "  $secret  ",
                capturedAt = Instant.parse("2026-12-20T20:15:00Z"),
                zone = ZoneId.of("Europe/Berlin"),
            )

        assertFalse(sample.toString().contains(secret))

        val encoded = InlineReplyPayload.encode(sample)
        assertNotNull(encoded)
        val decoded = InlineReplyPayload.decode(identity, encoded!!)
        assertNotNull(decoded)
        assertEquals(op, decoded!!.operation)
        assertEquals(secret, decoded.text)
        assertEquals(sample.capturedAt, decoded.capturedAt)
        assertEquals(sample.zone, decoded.zone)

        // Blank, oversized, and wrong-kind payloads are rejected.
        assertNull(InlineReplyPayload.encode(sample.copy(text = "   ")))
        assertNull(InlineReplyPayload.encode(sample.copy(text = "x".repeat(CaptureKind.INLINE_REPLY.maxBytes))))
        val visitIdentity = CaptureIdentity(CaptureGrant(GENERATION, CaptureKind.VISIT, 1L), op)
        assertNull(InlineReplyPayload.decode(visitIdentity, encoded))
    }

    @Test
    fun inlineReplyAndVisitGrantsRemainIndependentAcrossRevocation() =
        runBlocking {
            val storage = MemoryStorage()
            val inbox = inbox(storage)

            val visitGrant = checkNotNull(inbox.activateVisits())
            val replyGrant = checkNotNull(inbox.activateInlineReplies())
            val visitOp = UUID(0, 1)
            val replyOp = UUID(0, 2)

            assertEquals(CaptureAdmission.Queued, inbox.enqueue(visitGrant, visitOp, byteArrayOf(1, 2)))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(replyGrant, replyOp, byteArrayOf(3, 4)))
            assertEquals(2, storage.state.pending.size)

            // Revoking inline replies purges only inline replies and leaves visits admitted and intact.
            assertTrue(inbox.stopInlineReplies())
            assertFalse(inbox.isAdmitted(replyGrant))
            assertTrue(inbox.isAdmitted(visitGrant))
            assertEquals(listOf(visitOp), storage.state.pending.map { it.id.operation })
            assertEquals(CaptureAdmission.Inactive, inbox.enqueue(replyGrant, UUID(0, 3), byteArrayOf(5)))

            // Re-enabling inline replies mints a strictly higher revision.
            val nextReplyGrant = checkNotNull(inbox.activateInlineReplies())
            assertEquals(replyGrant.revision + 1L, nextReplyGrant.revision)
            assertFalse(inbox.isAdmitted(replyGrant))
            assertTrue(inbox.isAdmitted(nextReplyGrant))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(nextReplyGrant, UUID(0, 4), byteArrayOf(6)))

            // Stopping visits leaves inline replies untouched.
            assertTrue(inbox.stopVisits())
            assertFalse(inbox.isAdmitted(visitGrant))
            assertTrue(inbox.isAdmitted(nextReplyGrant))
            assertEquals(listOf(UUID(0, 4)), storage.state.pending.map { it.id.operation })
        }

    @Test
    fun replayingInlineReplyTwiceAfterSettlementProducesSingleCommitAndZeroesPlaintext() =
        runBlocking {
            val storage = MemoryStorage()
            val inbox = inbox(storage)
            val grant = checkNotNull(inbox.activateInlineReplies())
            val op = UUID(0, 10)
            val body =
                checkNotNull(
                    InlineReplyPayload.encode(
                        InlineReplySample(op, "One-time reply", Instant.parse("2026-12-20T21:00:00Z"), ZoneId.of("UTC")),
                    ),
                )

            assertEquals(CaptureAdmission.Queued, inbox.enqueue(grant, op, body))
            // Immediate duplicate replay (e.g. receiver replay before unlock) does not duplicate queue item.
            assertEquals(CaptureAdmission.AlreadyQueued, inbox.enqueue(grant, op, body))
            assertEquals(1, storage.state.pending.size)

            val committedTexts = mutableListOf<String>()
            var observedOpened = emptyList<OpenedInlineReply>()
            val apply =
                object : ApplyCapture {
                    override suspend fun commitVisits(samples: List<OpenedVisitSample>): Set<UUID> = emptySet()

                    override suspend fun commitInlineReplies(replies: List<OpenedInlineReply>): Set<UUID> {
                        observedOpened = replies.toList()
                        return replies
                            .mapNotNull { item ->
                                InlineReplyPayload.decode(item.id, item.bytes)?.let {
                                    committedTexts += it.text
                                    item.id.operation
                                }
                            }.toSet()
                    }
                }

            val openCapture = OpenCapture { _, ct -> ct.copyOfRange(1, ct.size) }
            inbox.openSession(openCapture, { true }, apply).use { session ->
                assertEquals(CaptureResolution(1, 0), session.resolvePending())
                assertEquals(listOf("One-time reply"), committedTexts)
                assertTrue(storage.state.pending.isEmpty())
                // Decrypted bytes must be zeroed in memory after settlement.
                assertTrue(observedOpened.all { it.bytes.all { b -> b == 0.toByte() } })
                // Replay after settlement is rejected as AlreadyQueued and commits nothing further.
                assertEquals(CaptureAdmission.AlreadyQueued, inbox.enqueue(grant, op, body))
                assertEquals(CaptureResolution(0, 0), session.resolvePending())
                assertEquals(listOf("One-time reply"), committedTexts)
            }
        }

    @Test
    fun fullReplyInboxRejectsOverflowWithoutBlockingVisits() =
        runBlocking {
            val storage = MemoryStorage()
            val inbox = inbox(storage)
            val replyGrant = checkNotNull(inbox.activateInlineReplies())
            val visitGrant = checkNotNull(inbox.activateVisits())

            for (i in 1..CaptureKind.INLINE_REPLY.quota) {
                assertEquals(CaptureAdmission.Queued, inbox.enqueue(replyGrant, UUID(0, i.toLong()), byteArrayOf(9)))
            }
            assertEquals(
                CaptureAdmission.Full,
                inbox.enqueue(replyGrant, UUID(0, 999L), byteArrayOf(9)),
            )
            // Visit quota is completely separate.
            assertEquals(
                CaptureAdmission.Queued,
                inbox.enqueue(visitGrant, UUID(1, 1L), byteArrayOf(7)),
            )
        }

    @Test
    fun vaultLockPreventsResolutionUntilNextUnlock() =
        runBlocking {
            val storage = MemoryStorage()
            val inbox = inbox(storage)
            val grant = checkNotNull(inbox.activateInlineReplies())
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(grant, UUID(0, 20), byteArrayOf(1, 2, 3)))

            var vaultOpen = false
            val apply = acceptAllReplies()

            val openCapture = OpenCapture { _, ct -> ct.copyOfRange(1, ct.size) }
            val lockedSession = inbox.openSession(openCapture, { vaultOpen }, apply)
            assertEquals(CaptureResolution(0, null), lockedSession.resolvePending())
            assertEquals(1, storage.state.pending.size)
            lockedSession.close()

            vaultOpen = true
            inbox.openSession(openCapture, { vaultOpen }, apply).use { unlocked ->
                assertEquals(CaptureResolution(1, 0), unlocked.resolvePending())
                assertTrue(storage.state.pending.isEmpty())
            }
        }

    @Test
    fun malformedUtf8PayloadIsRejectedStrictly() {
        val op = UUID(0, 77)
        val grant = CaptureGrant(GENERATION, CaptureKind.INLINE_REPLY, 1L)
        val identity = CaptureIdentity(grant, op)
        val sample =
            InlineReplySample(
                op,
                "Valid text",
                Instant.parse("2026-12-20T20:00:00Z"),
                ZoneId.of("UTC"),
            )
        val valid = checkNotNull(InlineReplyPayload.encode(sample))
        val corrupted =
            valid.copyOf().also {
                it[it.lastIndex] = 0xFF.toByte()
            }
        assertNull(InlineReplyPayload.decode(identity, corrupted))
    }

    @Test
    fun pendingInlineCountIsIsolatedFromVisitsAndDecryptFailuresReportCountOnly() =
        runBlocking {
            val storage = MemoryStorage()
            val inbox = inbox(storage)
            val visitGrant = checkNotNull(inbox.activateVisits())
            val replyGrant = checkNotNull(inbox.activateInlineReplies())
            val visitOp = UUID(10, 1)
            val badReplyOp = UUID(10, 2)
            val goodReplyOp = UUID(10, 3)

            assertEquals(CaptureAdmission.Queued, inbox.enqueue(visitGrant, visitOp, byteArrayOf(1, 2)))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(replyGrant, badReplyOp, byteArrayOf(9, 9)))
            assertEquals(CaptureAdmission.Queued, inbox.enqueue(replyGrant, goodReplyOp, byteArrayOf(4, 5)))

            val apply = acceptAllReplies()

            // First byte 9 triggers decrypt failure for badReplyOp while goodReplyOp commits cleanly.
            val open =
                OpenCapture { id, ct ->
                    if (id.operation == badReplyOp) error("simulated decrypt failure")
                    ct.copyOfRange(1, ct.size)
                }
            inbox.openSession(open, { true }, apply).use { session ->
                assertEquals(3, session.refreshPending())
                assertEquals(2, session.pendingInlineCount.value)

                assertEquals(CaptureResolution(1, 2), session.resolvePending())
                assertEquals(2, session.pendingCount.value)
                assertEquals(1, session.pendingInlineCount.value)
                assertEquals(1, session.failedInlineCount.value)
            }
        }

    @Test
    fun submissionCoordinatorEnforcesLockGrantRevocationAndZeroesPayload() =
        runBlocking {
            val grant = CaptureGrant(GENERATION, CaptureKind.INLINE_REPLY, 2L)
            val op = UUID(0, 55)
            var capturedBytes: ByteArray? = null
            var unlocked = false
            var mirrored: CaptureGrant? = grant
            var admitted = true
            var nextAdmission: CaptureAdmission = CaptureAdmission.Queued

            suspend fun submit(text: String?) =
                acceptInlineReplySubmission(
                    grant = grant,
                    operationId = op,
                    rawText = text,
                    isUserUnlocked = { unlocked },
                    currentGrant = { mirrored },
                    isAdmitted = { admitted },
                    enqueue = { _, _, bytes ->
                        capturedBytes = bytes
                        nextAdmission
                    },
                    now = { Instant.parse("2026-12-20T22:00:00Z") },
                    zone = { ZoneId.of("UTC") },
                )

            // Locked device fails closed before enqueue.
            assertEquals(InlineReplyOutcome.Inactive, submit("Secret"))
            assertNull(capturedBytes)

            // Unlocked with revoked/mismatched mirror fails closed.
            unlocked = true
            mirrored = grant.copy(revision = 3L)
            assertEquals(InlineReplyOutcome.Inactive, submit("Secret"))
            assertNull(capturedBytes)

            // Admitted grant with blank text is invalid.
            mirrored = grant
            assertEquals(InlineReplyOutcome.Invalid, submit("   "))

            // Active grant queues and zeroes the temporary plaintext buffer.
            assertEquals(InlineReplyOutcome.Queued, submit("Private note"))
            assertNotNull(capturedBytes)
            assertTrue(capturedBytes!!.all { it == 0.toByte() })

            // Full inbox surfaces Full visibly.
            nextAdmission = CaptureAdmission.Full
            assertEquals(InlineReplyOutcome.Full, submit("Another note"))

            // Revoked admission fails closed.
            admitted = false
            assertEquals(InlineReplyOutcome.Inactive, submit("After revoke"))
        }

    private class MemoryStorage : CaptureInboxStorage {
        var state = InboxSnapshot()

        override fun load(): InboxSnapshot = state

        override fun store(snapshot: InboxSnapshot) {
            state = snapshot
        }
    }

    private fun acceptAllReplies(): ApplyCapture =
        object : ApplyCapture {
            override suspend fun commitVisits(samples: List<OpenedVisitSample>): Set<UUID> = emptySet()

            override suspend fun commitInlineReplies(replies: List<OpenedInlineReply>): Set<UUID> = replies.map { it.id.operation }.toSet()
        }

    private fun inbox(storage: CaptureInboxStorage): CaptureInbox =
        CaptureInbox(
            GENERATION,
            storage,
            SealCapture { _, plaintext -> byteArrayOf(42) + plaintext },
        ) { true }

    private companion object {
        const val GENERATION = "b4ebbebb-f4a0-4da2-8a31-9303895259eb"
    }
}
