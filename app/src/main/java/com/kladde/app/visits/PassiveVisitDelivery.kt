package com.kladde.app.visits

import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureKind
import java.time.Instant
import java.util.UUID

internal data class PassiveVisitRegistration(
    val token: VisitRegistrationToken,
    val afterNanos: Long,
)

internal enum class PassiveDeliveryResult {
    IGNORED,
    SAVED_TO_INBOX,
    STOP_PROVIDER,
}

internal suspend fun acceptPassiveVisitDelivery(
    registration: PassiveVisitRegistration,
    access: () -> VisitCollectionAccess,
    exactGrantAdmitted: suspend (CaptureGrant) -> Boolean,
    readPlatformFix: () -> PassiveObservation?,
    elapsedRealtimeNanos: () -> Long,
    now: () -> Instant,
    enqueue: suspend (CaptureGrant, UUID, ByteArray) -> CaptureAdmission,
): PassiveDeliveryResult {
    if (access().status != VisitCollectionStatus.PASSIVE_ONLY) return PassiveDeliveryResult.IGNORED
    val token = registration.token
    val grant = CaptureGrant(token.generation, CaptureKind.VISIT, token.admissionRevision)
    if (!exactGrantAdmitted(grant)) return PassiveDeliveryResult.STOP_PROVIDER
    if (access().status != VisitCollectionStatus.PASSIVE_ONLY) return PassiveDeliveryResult.IGNORED
    val observation = readPlatformFix() ?: return PassiveDeliveryResult.IGNORED
    if (observation.fromBootNanos < registration.afterNanos ||
        observation.fromBootNanos > elapsedRealtimeNanos() ||
        observation.wallTime <= Instant.EPOCH ||
        observation.wallTime > now() ||
        access().status != VisitCollectionStatus.PASSIVE_ONLY
    ) {
        return PassiveDeliveryResult.IGNORED
    }

    val sample = observation.toVisitSample(token)
    val body = VisitCapturePayload.encode(sample)
    return try {
        when (enqueue(grant, sample.operation, body)) {
            CaptureAdmission.Queued, CaptureAdmission.AlreadyQueued -> PassiveDeliveryResult.SAVED_TO_INBOX
            CaptureAdmission.Full, CaptureAdmission.StorageUnavailable -> PassiveDeliveryResult.STOP_PROVIDER
            CaptureAdmission.Inactive, CaptureAdmission.Invalid -> PassiveDeliveryResult.IGNORED
        }
    } finally {
        body.fill(0)
    }
}
