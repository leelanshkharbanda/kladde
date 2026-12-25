package com.kladde.app.visits

import com.kladde.app.inbox.CaptureGrant
import com.kladde.app.inbox.CaptureIdentity
import com.kladde.app.inbox.CaptureKind
import com.kladde.app.inbox.OpenedVisitSample
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

class VisitSettlementTest {
    private val grant = CaptureGrant("3becf2ea-e914-4d04-9e3a-3909cba7ad91", CaptureKind.VISIT, 49)
    private val start = Instant.parse("2026-12-01T23:10:00Z")
    private val anchor = checkNotNull(VisitFix.coarse(0.12, 0.34, 170f))
    private val unsupported = checkNotNull(VisitFix.coarse(0.24, 0.38, 230f))

    @Test
    fun onlySettledOperationIdsRetireAndWriterRunsOnlyInsideCallersCommit() =
        runBlocking {
            val initial = sample(1, 0, anchor)
            val second = sample(2, 8, anchor)
            val pending = sample(3, 63, unsupported)
            val invalid = sample(4, 72, unsupported).let { OpenedVisitSample(it.id, byteArrayOf(0)) }
            val finalized = mutableListOf<RecordedVisit>()
            val result =
                visitSettlement(
                    listOf(second, pending, invalid, initial),
                    emptySet(),
                    start.plusSeconds(73L * 60),
                ) { finalized.addAll(it) }
            assertEquals(setOf(initial.id.operation, second.id.operation, invalid.id.operation), result.retiredOperations)
            assertTrue(finalized.isEmpty())
            result.persistFinalizedVisits()
            val row = finalized.single()
            assertEquals(initial.id.operation, row.id)
            assertEquals(start, row.start)
            assertEquals(start.plusSeconds(8L * 60), row.end)
            assertEquals(anchor, row.fix)
            assertEquals(ZoneId.of("UTC"), row.zone)
        }

    @Test
    fun alreadyCommittedPrefixCleansUpWithoutWritingAndMixedCohortsCannotRetire() =
        runBlocking {
            val initial = sample(1, 0, anchor)
            val current = sample(2, 10, anchor)
            val retired = setOf(initial.id.operation)
            val known =
                visitSettlement(listOf(initial, current), retired, start.plusSeconds(20L * 60)) {
                    error("unfinished dwell cannot be written")
                }
            assertEquals(retired, known.retiredOperations)
            known.persistFinalizedVisits()
            val other = OpenedVisitSample(current.id.copy(grant = grant.copy(revision = 50)), current.bytes)
            val mixed =
                visitSettlement(listOf(initial, other), retired, start.plusSeconds(20L * 60)) {
                    error("mixed grant cannot be written")
                }
            assertTrue(mixed.retiredOperations.isEmpty())
            mixed.persistFinalizedVisits()
        }

    private fun sample(
        id: Long,
        offsetMinutes: Long,
        fix: VisitFix,
    ): OpenedVisitSample {
        val sample = VisitSample(UUID(0, id), start.plusSeconds(offsetMinutes * 60), ZoneId.of("UTC"), fix)
        return OpenedVisitSample(CaptureIdentity(grant, sample.operation), VisitCapturePayload.encode(sample))
    }
}
