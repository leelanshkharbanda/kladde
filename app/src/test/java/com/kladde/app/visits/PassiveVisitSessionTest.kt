package com.kladde.app.visits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.ZoneId

class PassiveVisitSessionTest {
    @Test
    fun absentOptInOrSeparateBackgroundGrantDoesNotRegisterEvenWithForegroundPermission() {
        val fixture = Fixture()
        fixture.access = fixture.access.copy(optedIn = false)
        assertEquals(VisitCollectionStatus.OFF, fixture.session.resume())
        fixture.access = fixture.access.copy(optedIn = true, hasBackground = false)
        assertEquals(VisitCollectionStatus.NEEDS_BACKGROUND_PERMISSION, fixture.session.resume())
        fixture.access = fixture.access.copy(hasBackground = true, batteryRestricted = true)
        assertEquals(VisitCollectionStatus.BATTERY_RESTRICTED, fixture.session.resume())
        assertTrue(fixture.provider.callbacks.isEmpty())
    }

    @Test
    fun optOutUnregistersAndQueuedOldCallbacksCannotReachTheSinkAfterRegrant() {
        val fixture = Fixture()
        assertEquals(VisitCollectionStatus.PASSIVE_ONLY, fixture.session.resume())
        assertEquals(VisitCollectionStatus.PASSIVE_ONLY, fixture.session.resume())
        assertEquals(1, fixture.provider.callbacks.size)
        val old = fixture.provider.callbacks.single()
        old(fixture.sample(120))
        fixture.access = fixture.access.copy(optedIn = false)
        fixture.session.detachIfInvalidated()
        assertEquals(1, fixture.provider.removals)
        old(fixture.sample(121))
        fixture.access = fixture.access.copy(optedIn = true)
        fixture.token = VisitRegistrationToken("fixture", 4)
        fixture.now = 100L
        fixture.session.resume()
        old(fixture.sample(122))
        fixture.provider.callbacks.last()(fixture.sample(123))
        assertEquals(listOf(3L, 4L), fixture.received.map { it.registration.admissionRevision })
        assertNotEquals(fixture.received[0].observation.operation, fixture.received[1].observation.operation)
    }

    @Test
    fun retryOfTheSamePlatformFixAfterProcessRecreationUsesTheSameDurableOperation() {
        val firstProcess = Fixture()
        val secondProcess = Fixture()
        firstProcess.session.resume()
        secondProcess.session.resume()
        val platformFix = firstProcess.sample(120)
        firstProcess.provider.callbacks.single()(platformFix)
        secondProcess.sample(120)
        secondProcess.provider.callbacks.single()(platformFix)
        secondProcess.provider.callbacks.single()(platformFix.copy(fromBootNanos = 160))

        val original =
            firstProcess.received
                .single()
                .observation.operation
        assertEquals(
            original,
            secondProcess.received
                .first()
                .observation.operation,
        )
        assertNotEquals(
            original,
            secondProcess.received
                .last()
                .observation.operation,
        )
    }

    @Test
    fun rejectsOlderThanSubscriptionRepeatedFutureAndGrantRevokedDelivery() {
        val fixture = Fixture()
        fixture.session.resume()
        val callback = fixture.provider.callbacks.single()
        callback(fixture.sample(99))
        callback(fixture.sample(130))
        callback(fixture.sample(130))
        callback(fixture.sample(201))
        assertEquals(1, fixture.received.size)
        fixture.access = fixture.access.copy(hasCoarseForeground = false)
        callback(fixture.sample(180))
        assertEquals(1, fixture.received.size)
        assertEquals(1, fixture.provider.removals)
        assertEquals(VisitCollectionStatus.NEEDS_FOREGROUND_PERMISSION, fixture.session.status)
    }

    @Test
    fun fullSinkUnregistersAndRefusesAnotherSubscriptionInTheSameSession() {
        val fixture = Fixture()
        fixture.sinkCanAccept = false
        fixture.session.resume()
        fixture.provider.callbacks.single()(fixture.sample(130))
        assertEquals(VisitCollectionStatus.SINK_UNAVAILABLE, fixture.session.status)
        assertEquals(1, fixture.provider.removals)
        assertEquals(VisitCollectionStatus.SINK_UNAVAILABLE, fixture.session.resume())
        assertEquals(1, fixture.provider.callbacks.size)
        fixture.session.close()
        assertEquals(1, fixture.provider.removals)
    }

    @Test
    fun failedDurableAdmissionPausesRatherThanDroppingRepeatedly() {
        val fixture = Fixture()
        fixture.storageFailure = true
        fixture.session.resume()
        val callback = fixture.provider.callbacks.single()
        callback(fixture.sample(130))
        callback(fixture.sample(131))
        assertEquals(VisitCollectionStatus.SINK_UNAVAILABLE, fixture.session.status)
        assertEquals(1, fixture.provider.removals)
        assertTrue(fixture.received.isEmpty())
    }

    @Test
    fun durableRejectionFromPauseCannotDetachANewListenerWithTheSameGrant() {
        val fixture = Fixture()
        fixture.session.resume()
        fixture.provider.callbacks.single()(fixture.sample(120))
        val retired = fixture.received.single()
        fixture.session.pause()
        fixture.now = 100
        fixture.session.resume()
        fixture.provider.callbacks.last()(fixture.sample(130))
        val renewed = fixture.received.last()
        assertEquals(retired.registration, renewed.registration)
        assertNotEquals(retired.listenerEpoch, renewed.listenerEpoch)
        fixture.session.admissionRejected(retired)
        assertEquals(VisitCollectionStatus.PASSIVE_ONLY, fixture.session.status)
        fixture.session.admissionRejected(renewed)
        assertEquals(VisitCollectionStatus.SINK_UNAVAILABLE, fixture.session.status)
    }

    private class FakeProvider : PassiveVisitProvider {
        val callbacks = mutableListOf<(PassiveObservation) -> Unit>()
        var removals = 0

        override fun observe(onFix: (PassiveObservation) -> Unit): Closeable {
            callbacks += onFix
            return Closeable { removals++ }
        }
    }

    private class Fixture {
        val provider = FakeProvider()
        var access = VisitCollectionAccess(true, true, true, true, true, false)
        var token: VisitRegistrationToken? = VisitRegistrationToken("fixture", 3)
        var now = 100L
        var sinkCanAccept = true
        var storageFailure = false
        val received = mutableListOf<VisitAdmission>()
        val session =
            PassiveVisitSession(provider, { access }, { token }, { now }) { input ->
                if (storageFailure) throw IOException("synthetic storage failure")
                if (sinkCanAccept) received += input
                sinkCanAccept
            }

        fun sample(ticks: Long): PassiveObservation {
            now = 200L
            return PassiveObservation(
                ticks,
                Instant.parse("2026-12-18T01:00:00Z"),
                ZoneId.of("UTC"),
                checkNotNull(VisitFix.coarse(1.2, 2.3, 180f)),
            )
        }
    }
}
