package com.kladde.app.visits

import com.kladde.app.inbox.CaptureKind
import com.kladde.app.inbox.OpenedVisitSample
import com.kladde.app.inbox.VisitSettlement
import java.time.Instant
import java.util.UUID

internal fun visitSettlement(
    opened: List<OpenedVisitSample>,
    alreadyCommitted: Set<UUID>,
    now: Instant,
    persist: suspend (List<RecordedVisit>) -> Unit,
): VisitSettlement {
    val grant = opened.firstOrNull()?.id?.grant ?: return VisitSettlement(emptySet()) {}
    if (grant.kind != CaptureKind.VISIT || opened.size > CaptureKind.VISIT.quota ||
        opened.any { it.id.grant != grant } || opened.map { it.id.operation }.toSet().size != opened.size
    ) {
        return VisitSettlement(emptySet()) {}
    }

    val invalid = linkedSetOf<UUID>()
    val samples =
        opened.mapNotNull { item ->
            if (item.id.operation in alreadyCommitted) {
                null
            } else {
                VisitCapturePayload.decode(item.id, item.bytes) ?: null.also { invalid += item.id.operation }
            }
        }
    val plan = VisitDwell.plan(samples, alreadyCommitted, now)
    val retired = (alreadyCommitted intersect opened.map { it.id.operation }.toSet()) + plan.receipts + invalid
    return VisitSettlement(retired) { if (plan.completed.isNotEmpty()) persist(plan.completed) }
}
