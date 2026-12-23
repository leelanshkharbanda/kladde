package com.kladde.app.inbox

import androidx.room.withTransaction
import com.kladde.app.database.CaptureReceiptEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.vault.VaultSession
import java.time.Instant
import java.util.UUID

internal class VisitSettlement(
    val retiredOperations: Set<UUID>,
    val persistFinalizedVisits: suspend () -> Unit,
)

internal fun interface RecordCommittedVisits {
    /** Plan only for this authenticated cohort. The returned writer runs inside its receipt transaction. */
    suspend fun plan(
        samples: List<OpenedVisitSample>,
        alreadyCommitted: Set<UUID>,
        now: Instant,
    ): VisitSettlement
}

internal fun interface RecordCommittedInlineReplies {
    /** Persist finalized inline reply entries inside the same Room transaction as their capture receipts. */
    suspend fun persist(
        replies: List<OpenedInlineReply>,
        alreadyCommitted: Set<UUID>,
        now: Instant,
    ): Set<UUID>
}

internal class RoomCaptureWriter(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
    private val visits: RecordCommittedVisits?,
    private val inlineReplies: RecordCommittedInlineReplies? = null,
    private val clock: () -> Long = System::currentTimeMillis,
) : ApplyCapture {
    override suspend fun commitVisits(samples: List<OpenedVisitSample>): Set<UUID> {
        if (!vault.isOpen || samples.isEmpty() || samples.size > CaptureKind.VISIT.quota) return emptySet()
        val grant = samples.first().id.grant
        if (grant.kind != CaptureKind.VISIT || grant.generation != vault.generationId ||
            samples.any { it.id.grant != grant }
        ) {
            return emptySet()
        }
        val operations = samples.map { it.id.operation }.toSet()
        if (operations.size != samples.size) return emptySet()
        return database.withTransaction {
            check(vault.isOpen)
            val receipts = database.captureReceiptDao()
            val known = operations.filterTo(linkedSetOf()) { receipts.exists(receiptKey(CaptureKind.VISIT, it)) }
            val writer = visits ?: return@withTransaction known
            val capturedNow = clock()
            val settlement = writer.plan(samples, known, Instant.ofEpochMilli(capturedNow))
            val retired = settlement.retiredOperations
            check(retired.all { it in operations })
            val newlyRetired = retired - known
            if (newlyRetired.isNotEmpty()) {
                settlement.persistFinalizedVisits()
                check(vault.isOpen)
                newlyRetired.forEach {
                    check(receipts.insert(CaptureReceiptEntity(receiptKey(CaptureKind.VISIT, it), capturedNow)) != -1L)
                }
            }
            known + retired
        }
    }

    override suspend fun commitInlineReplies(replies: List<OpenedInlineReply>): Set<UUID> {
        if (!vault.isOpen || replies.isEmpty() || replies.size > CaptureKind.INLINE_REPLY.quota) return emptySet()
        val grant = replies.first().id.grant
        if (grant.kind != CaptureKind.INLINE_REPLY || grant.generation != vault.generationId ||
            replies.any { it.id.grant != grant }
        ) {
            return emptySet()
        }
        val operations = replies.map { it.id.operation }.toSet()
        if (operations.size != replies.size) return emptySet()
        return database.withTransaction {
            check(vault.isOpen)
            val receipts = database.captureReceiptDao()
            val known = operations.filterTo(linkedSetOf()) { receipts.exists(receiptKey(CaptureKind.INLINE_REPLY, it)) }
            val writer = inlineReplies ?: return@withTransaction known
            val capturedNow = clock()
            val retired = writer.persist(replies, known, Instant.ofEpochMilli(capturedNow))
            check(retired.all { it in operations })
            val newlyRetired = retired - known
            if (newlyRetired.isNotEmpty()) {
                check(vault.isOpen)
                newlyRetired.forEach {
                    check(receipts.insert(CaptureReceiptEntity(receiptKey(CaptureKind.INLINE_REPLY, it), capturedNow)) != -1L)
                }
            }
            known + retired
        }
    }

    private fun receiptKey(
        kind: CaptureKind,
        id: UUID,
    ) = "${kind.key}:$id"
}
