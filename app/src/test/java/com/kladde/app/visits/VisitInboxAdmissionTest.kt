package com.kladde.app.visits

import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class VisitInboxAdmissionTest {
    private val generation = "3becf2ea-e914-4d04-9e3a-3909cba7ad91"
    private val token = VisitRegistrationToken(generation, 34)
    private val sample =
        VisitSample(
            UUID.fromString("9a04e6fb-ea2a-4fd8-9d1d-c116ca56644b"),
            Instant.parse("2026-12-21T10:01:03.123458Z"),
            ZoneId.of("UTC"),
            checkNotNull(VisitFix.coarse(0.123232, 0.654321, 220f)),
        )
    private val exact = VisitAdmission(token, sample, 8)
    private val grant = CaptureGrant(generation, CaptureKind.VISIT, 34)

    @Test
    fun coarsePayloadUsesAuthenticatedOperationAndRejectsUnknownEncodingAndUnroundedCoordinates() {
        val bytes = VisitCapturePayload.encode(sample)
        val id = CaptureIdentity(grant, sample.operation)
        assertEquals(sample, VisitCapturePayload.decode(id, bytes))
        assertNull(VisitCapturePayload.decode(id, bytes.clone().apply { this[0] = 99.toByte() }))
        assertNull(VisitCapturePayload.decode(id, bytes.copyOf(bytes.size - 1)))
        val nonCoarse = bytes.clone().apply { this[16] = (this[16] + 1).toByte() }
        assertNull(VisitCapturePayload.decode(id, nonCoarse))
        val owned = id.copy(operation = UUID.fromString("3bf99c00-8d04-459e-8f81-dfe80a883675"))
        assertEquals(owned.operation, VisitCapturePayload.decode(owned, bytes)?.operation)
    }

    @Test
    fun acceptsOnlyTheLiveRegistrationAndZeroesPlaintextAfterDurableAdmission() =
        runBlocking {
            val admitted = CompletableDeferred<ByteArray>()
            val bridge =
                VisitInboxAdmission(this, isCurrent = { it === exact }, enqueue = { actual, operation, bytes ->
                    assertEquals(grant, actual)
                    assertEquals(sample, VisitCapturePayload.decode(CaptureIdentity(actual, operation), bytes))
                    admitted.complete(bytes)
                    CaptureAdmission.Queued
                }, rejected = { error("Committed visit was rejected") })
            try {
                assertFalse(bridge.offer(exact.copy(listenerEpoch = 7)))
                assertTrue(bridge.offer(exact))
                val raw = withTimeout(2_000) { admitted.await() }
                withTimeout(2_000) { while (raw.any { it != 0.toByte() }) delay(10) }
            } finally {
                bridge.close()
            }
        }

    @Test
    fun staleInFlightRejectionNeverDetachesALaterListenerWithTheSameDurableGrant() =
        runBlocking {
            val active = AtomicReference(exact)
            val firstBegins = CompletableDeferred<Unit>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondBegs = CompletableDeferred<Unit>()
            val replacement =
                exact.copy(
                    observation = sample.copy(operation = UUID.fromString("3bf99c00-8d04-459e-8f81-dfe80a883675")),
                    listenerEpoch = 9,
                )
            val rejected = mutableListOf<VisitAdmission>()
            val bridge =
                VisitInboxAdmission(this, isCurrent = { active.get() === it }, enqueue = { actual, id, _ ->
                    assertEquals(grant, actual)
                    if (id == sample.operation) {
                        firstBegins.complete(Unit)
                        releaseFirst.await()
                        CaptureAdmission.Inactive
                    } else {
                        secondBegs.complete(Unit)
                        CaptureAdmission.AlreadyQueued
                    }
                }, rejected = { rejected += it })
            try {
                assertTrue(bridge.offer(exact))
                withTimeout(2_000) { firstBegins.await() }
                active.set(replacement)
                assertTrue(bridge.offer(replacement))
                releaseFirst.complete(Unit)
                withTimeout(2_000) { secondBegs.await() }
                assertTrue(rejected.isEmpty())
            } finally {
                bridge.close()
            }
        }

    @Test
    fun realQueueCapacityRefusalIsReportedForTheExactCurrentRegistration() =
        runBlocking {
            val refused = CompletableDeferred<VisitAdmission>()
            val bridge =
                VisitInboxAdmission(this, isCurrent = { it === exact }, enqueue = { _, _, _ ->
                    CaptureAdmission.Full
                }, rejected = { refused.complete(it) })
            try {
                assertTrue(bridge.offer(exact))
                assertEquals(exact, withTimeout(2_000) { refused.await() })
            } finally {
                bridge.close()
            }
        }
}
