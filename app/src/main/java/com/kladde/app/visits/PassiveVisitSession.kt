package com.kladde.app.visits

import java.io.Closeable
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal data class PassiveObservation(
    val fromBootNanos: Long,
    val wallTime: Instant,
    val zone: ZoneId,
    val fix: VisitFix,
)

internal fun PassiveObservation.toVisitSample(registration: VisitRegistrationToken): VisitSample {
    val operation =
        UUID.nameUUIDFromBytes(
            "kladde-visit/v1:${registration.generation}:${registration.admissionRevision}:$fromBootNanos:${wallTime.epochSecond}:${wallTime.nano}"
                .encodeToByteArray(),
        )
    return VisitSample(operation, wallTime, zone, fix)
}

internal data class VisitAdmission(
    val registration: VisitRegistrationToken,
    val observation: VisitSample,
    val listenerEpoch: Long,
)

internal fun interface VisitAdmissionSink {
    fun offer(input: VisitAdmission): Boolean
}

internal fun interface PassiveVisitProvider {
    fun observe(onFix: (PassiveObservation) -> Unit): Closeable?
}

internal class PassiveVisitSession(
    private val provider: PassiveVisitProvider,
    private val access: () -> VisitCollectionAccess,
    private val eligibleRegistration: () -> VisitRegistrationToken?,
    private val elapsedRealtimeNanos: () -> Long,
    private val sink: VisitAdmissionSink,
) : Closeable {
    private data class Subscription(
        val token: VisitRegistrationToken,
        val listenerEpoch: Long,
        val earliestNanos: Long,
        var lastAcceptedNanos: Long,
        var platform: Closeable? = null,
    )

    private var subscription: Subscription? = null
    private var nextListener = 0L

    @Volatile
    private var live: Pair<VisitRegistrationToken, Long>? = null
    private var closed = false
    private var sinkUnavailable = false
    var status = VisitCollectionStatus.OFF
        private set

    fun resume(): VisitCollectionStatus {
        if (closed) return VisitCollectionStatus.OFF
        val current = access().status
        if (current != VisitCollectionStatus.PASSIVE_ONLY) return stopAs(current)
        val token = eligibleRegistration() ?: return stopAs(VisitCollectionStatus.OFF)
        if (sinkUnavailable) return stopAs(VisitCollectionStatus.SINK_UNAVAILABLE)
        if (subscription?.token == token) return status
        stopAs(VisitCollectionStatus.OFF)

        val now = elapsedRealtimeNanos()
        val candidate = Subscription(token, Math.addExact(nextListener, 1L).also { nextListener = it }, now, now - 1)
        subscription = candidate
        val registration = provider.observe { delivered -> offer(candidate, delivered) }
        if (subscription !== candidate) {
            registration?.close()
            return status
        }
        if (registration == null) {
            val failedAccess = access().status
            return stopAs(
                failedAccess.takeUnless { it == VisitCollectionStatus.PASSIVE_ONLY }
                    ?: VisitCollectionStatus.LOCATION_UNAVAILABLE,
            )
        }
        candidate.platform = registration
        val actual = access().status
        if (actual != VisitCollectionStatus.PASSIVE_ONLY) return stopAs(actual)
        if (eligibleRegistration() != token) return stopAs(VisitCollectionStatus.OFF)
        status = VisitCollectionStatus.PASSIVE_ONLY
        live = token to candidate.listenerEpoch
        return status
    }

    fun detachIfInvalidated() {
        val running = subscription ?: return
        val current = access().status
        if (current != VisitCollectionStatus.PASSIVE_ONLY) {
            stopAs(current)
        } else if (eligibleRegistration() != running.token) {
            stopAs(VisitCollectionStatus.OFF)
        }
    }

    fun isCurrent(input: VisitAdmission): Boolean = live == (input.registration to input.listenerEpoch)

    fun admissionRejected(input: VisitAdmission) {
        if (isCurrent(input)) backpressure()
    }

    fun pause() {
        stopAs(VisitCollectionStatus.OFF)
    }

    private fun backpressure() {
        sinkUnavailable = true
        stopAs(VisitCollectionStatus.SINK_UNAVAILABLE)
    }

    private fun offer(
        origin: Subscription,
        delivered: PassiveObservation,
    ) {
        if (closed || subscription !== origin || origin.platform == null) return
        val current = access()
        if (!acceptsPassiveVisit(current, eligibleRegistration(), origin.token)) {
            stopAs(current.status.takeUnless { it == VisitCollectionStatus.PASSIVE_ONLY } ?: VisitCollectionStatus.OFF)
            return
        }
        if (delivered.fromBootNanos < origin.earliestNanos ||
            delivered.fromBootNanos <= origin.lastAcceptedNanos ||
            delivered.fromBootNanos > elapsedRealtimeNanos()
        ) {
            return
        }
        origin.lastAcceptedNanos = delivered.fromBootNanos
        val sample = delivered.toVisitSample(origin.token)
        val accepted =
            try {
                sink.offer(VisitAdmission(origin.token, sample, origin.listenerEpoch))
            } catch (_: IOException) {
                false
            }
        if (!accepted) backpressure()
    }

    private fun stopAs(next: VisitCollectionStatus): VisitCollectionStatus {
        val retired = subscription
        live = null
        subscription = null
        status = next
        retired?.platform?.close()
        return status
    }

    override fun close() {
        if (closed) return
        closed = true
        pause()
    }
}
