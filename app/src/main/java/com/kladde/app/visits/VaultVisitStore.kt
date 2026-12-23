package com.kladde.app.visits

import androidx.room.withTransaction
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.VisitEntity
import com.kladde.app.inbox.OpenedVisitSample
import com.kladde.app.inbox.RecordCommittedVisits
import com.kladde.app.inbox.VisitSettlement
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal class VaultVisitStore(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) : RecordCommittedVisits,
    SavedVisits {
    override suspend fun plan(
        samples: List<OpenedVisitSample>,
        alreadyCommitted: Set<UUID>,
        now: Instant,
    ): VisitSettlement {
        checkOpen()
        val generation = vault.generationId
        if (samples.any { it.id.grant.generation != generation }) return VisitSettlement(emptySet()) {}
        return visitSettlement(samples, alreadyCommitted, now) { finalized ->
            val visits = database.daySourceDao()
            for (visit in finalized) {
                checkOpen()
                visits.upsertVisit(
                    VisitEntity(
                        id = visit.id.toString(),
                        startMs = visit.start.toEpochMilli(),
                        endMs = visit.end.toEpochMilli(),
                        zoneId = visit.zone.id,
                        latE7 = visit.fix.latE7,
                        lonE7 = visit.fix.lonE7,
                        accuracyM = visit.fix.accuracyMeters,
                    ),
                )
            }
            checkOpen()
        }
    }

    override suspend fun overlapping(
        start: Instant,
        endExclusive: Instant,
    ): List<RecordedVisit> {
        checkOpen()
        if (start >= endExclusive) return emptyList()
        val rows = database.daySourceDao().getVisitsOverlapping(start.toEpochMilli(), endExclusive.toEpochMilli())
        checkOpen()
        return rows.mapNotNull { row ->
            val coarse =
                VisitFix
                    .coarse(row.latE7 / 1e7, row.lonE7 / 1e7, row.accuracyM)
                    ?.takeIf { it.latE7 == row.latE7 && it.lonE7 == row.lonE7 && it.accuracyMeters == row.accuracyM }
                    ?: return@mapNotNull null
            runCatching {
                RecordedVisit(
                    UUID.fromString(row.id),
                    Instant.ofEpochMilli(row.startMs),
                    Instant.ofEpochMilli(row.endMs),
                    ZoneId.of(row.zoneId),
                    coarse,
                )
            }.getOrNull()?.takeIf { it.start < it.end && it.start < endExclusive && start < it.end }
        }
    }

    /** Observe only the Visit table signal; never enumerate other days or provider rows. */
    fun visitChanges(): Flow<Unit> =
        flow {
            checkOpen()
            emitAll(
                database.invalidationTracker
                    .createFlow("visit")
                    .takeWhile { vault.isOpen }
                    .map { Unit },
            )
        }

    suspend fun deleteConfirmedVisit(id: UUID) =
        database.withTransaction {
            checkOpen()
            database.daySourceDao().deleteVisitById(id.toString())
        }

    suspend fun clearConfirmedVisits() =
        database.withTransaction {
            checkOpen()
            database.daySourceDao().clearAllVisits()
        }

    private suspend fun checkOpen() {
        currentCoroutineContext().ensureActive()
        if (!vault.isOpen) throw CancellationException("Vault closed")
    }
}
