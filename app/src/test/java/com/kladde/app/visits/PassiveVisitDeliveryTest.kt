package com.kladde.app.visits

import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class PassiveVisitDeliveryTest {
    @Test fun noPayloadReadBeforeExactPersistedGrantAndBothOsPermissions() =
        runBlocking {
            val fixture = Fixture()
            fixture.access = fixture.access.copy(hasBackground = false)
            assertEquals(PassiveDeliveryResult.IGNORED, fixture.deliver())
            assertEquals(emptyList<String>(), fixture.calls)

            fixture.access = fixture.access.copy(hasBackground = true)
            fixture.admitted = false
            assertEquals(PassiveDeliveryResult.STOP_PROVIDER, fixture.deliver())
            assertEquals(listOf("admission"), fixture.calls)
        }

    @Test fun pendingFixBeforeOptInOrAfterOsRevokeMakesNoQueueWrite() =
        runBlocking {
            val fixture = Fixture()
            fixture.fix = fixture.fix.copy(fromBootNanos = 99L)
            assertEquals(PassiveDeliveryResult.IGNORED, fixture.deliver())
            assertEquals(listOf("admission", "read"), fixture.calls)

            fixture.calls.clear()
            fixture.fix = fixture.fix.copy(fromBootNanos = 110L)
            fixture.onRead = { fixture.access = fixture.access.copy(hasCoarseForeground = false) }
            assertEquals(PassiveDeliveryResult.IGNORED, fixture.deliver())
            assertEquals(listOf("admission", "read"), fixture.calls)
        }

    @Test fun exactQueueReturnDefinesSuccessAndNeverLeavesUnsealedBytes() =
        runBlocking {
            val fixture = Fixture()
            assertEquals(PassiveDeliveryResult.SAVED_TO_INBOX, fixture.deliver())
            assertEquals(listOf("admission", "read", "enqueue"), fixture.calls)
            val first = fixture.operation
            assertTrue(fixture.body.all { it == 0.toByte() })

            fixture.admissionResult = CaptureAdmission.AlreadyQueued
            assertEquals(PassiveDeliveryResult.SAVED_TO_INBOX, fixture.deliver())
            assertEquals(first, fixture.operation)
            fixture.admissionResult = CaptureAdmission.Inactive
            assertEquals(PassiveDeliveryResult.IGNORED, fixture.deliver())
            fixture.admissionResult = CaptureAdmission.Full
            assertEquals(PassiveDeliveryResult.STOP_PROVIDER, fixture.deliver())
        }

    private class Fixture {
        val expectedGrant = CaptureGrant("b87dc5b5-8edc-4cd1-9d54-fbd4507af0c4", CaptureKind.VISIT, 4)
        val registration = PassiveVisitRegistration(VisitRegistrationToken(expectedGrant.generation, 4), 100)
        val currentTime = Instant.parse("2026-12-18T12:00:00Z")
        var access = VisitCollectionAccess(true, true, true, true, true, false)
        var fix =
            PassiveObservation(
                110,
                currentTime.minusSeconds(1),
                ZoneId.of("UTC"),
                checkNotNull(VisitFix.coarse(1.23456, 2.34567, 175f)),
            )
        var admitted = true
        var admissionResult: CaptureAdmission = CaptureAdmission.Queued
        var onRead: () -> Unit = {}
        val calls = mutableListOf<String>()
        var operation: UUID? = null
        lateinit var body: ByteArray

        suspend fun deliver(): PassiveDeliveryResult =
            acceptPassiveVisitDelivery(
                registration,
                { access },
                { grant ->
                    assertEquals(expectedGrant, grant)
                    calls += "admission"
                    admitted
                },
                {
                    calls += "read"
                    onRead()
                    fix
                },
                { 120L },
                { currentTime },
                { grant, id, bytes ->
                    assertEquals(expectedGrant, grant)
                    val decoded = checkNotNull(VisitCapturePayload.decode(CaptureIdentity(grant, id), bytes))
                    assertEquals(1.235, decoded.fix.latE7 / 1e7, 0.0)
                    assertEquals(2.346, decoded.fix.lonE7 / 1e7, 0.0)
                    calls += "enqueue"
                    operation = id
                    body = bytes
                    admissionResult
                },
            )
    }
}
