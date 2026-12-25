package com.kladde.app.visits

import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.nio.ByteBuffer
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal class VisitInboxAdmission(
    scope: CoroutineScope,
    private val isCurrent: (VisitAdmission) -> Boolean,
    private val enqueue: suspend (CaptureGrant, UUID, ByteArray) -> CaptureAdmission,
    private val rejected: (VisitAdmission) -> Unit,
) : VisitAdmissionSink,
    Closeable {
    private val pending = Channel<VisitAdmission>(capacity = 4)
    private val worker =
        scope
            .launch(Dispatchers.IO) {
                for (item in pending) {
                    if (!isCurrent(item)) continue
                    val accepted =
                        try {
                            val grant = CaptureGrant(item.registration.generation, CaptureKind.VISIT, item.registration.admissionRevision)
                            val bytes = VisitCapturePayload.encode(item.observation)
                            try {
                                coroutineContext.ensureActive()
                                if (!isCurrent(item)) continue
                                val result = enqueue(grant, item.observation.operation, bytes)
                                result == CaptureAdmission.Queued || result == CaptureAdmission.AlreadyQueued
                            } finally {
                                bytes.fill(0)
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            false
                        }
                    if (!accepted && isCurrent(item)) rejected(item)
                }
            }.also { job -> job.invokeOnCompletion { pending.cancel() } }

    override fun offer(input: VisitAdmission): Boolean = worker.isActive && isCurrent(input) && pending.trySend(input).isSuccess

    override fun close() {
        pending.cancel()
        worker.cancel()
    }
}

internal object VisitCapturePayload {
    private const val VERSION: Byte = 1
    private const val FIXED_BYTES = 26
    private val allowedZone = Regex("[A-Za-z0-9_+:/.-]{1,128}")

    fun encode(sample: VisitSample): ByteArray {
        require(sample.zone.id.matches(allowedZone))
        val zone = sample.zone.id.encodeToByteArray()
        return ByteBuffer
            .allocate(FIXED_BYTES + zone.size)
            .put(VERSION)
            .putLong(sample.at.epochSecond)
            .putInt(sample.at.nano)
            .putInt(sample.fix.latE7)
            .putInt(sample.fix.lonE7)
            .putFloat(sample.fix.accuracyMeters)
            .put(zone.size.toByte())
            .put(zone)
            .array()
    }

    fun decode(
        identity: CaptureIdentity,
        payload: ByteArray,
    ): VisitSample? {
        if (identity.grant.kind != CaptureKind.VISIT || payload.size !in (FIXED_BYTES + 1)..(FIXED_BYTES + 128)) return null
        val data = ByteBuffer.wrap(payload)
        if (data.get() != VERSION) return null
        val seconds = data.long
        val nanos = data.int
        if (nanos !in 0..999_999_999) return null
        val lat = data.int
        val lon = data.int
        val accuracy = data.float
        val count = data.get().toInt() and 0xff
        if (count != data.remaining()) return null
        val zoneId = payload.decodeToString(FIXED_BYTES)
        if (!zoneId.matches(allowedZone)) return null
        val fix = VisitFix.coarse(lat / 1e7, lon / 1e7, accuracy) ?: return null
        if (fix.latE7 != lat || fix.lonE7 != lon || fix.accuracyMeters != accuracy) return null
        return try {
            val at = Instant.ofEpochSecond(seconds, nanos.toLong())
            val zone = ZoneId.of(zoneId)
            if (at <= Instant.EPOCH || at.atZone(zone).year !in 1..9999) {
                null
            } else {
                VisitSample(identity.operation, at, zone, fix)
            }
        } catch (_: java.time.DateTimeException) {
            null
        }
    }
}
