package com.kladde.app.visits

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceProvider
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** Keep the current Day owner's VISITS ticket revocable for the whole time its rows are presented. */
internal suspend fun retainVisitDayLane(
    gate: DaySourceGate,
    ticket: DaySourceRequest,
    provider: DaySourceProvider,
    publish: (DaySourceRequest, DaySourceState.Complete) -> Unit,
    invalidate: (DaySourceRequest) -> Unit,
) {
    require(ticket.source == DaySource.VISITS)
    val admission = gate.onInvalidate(DaySource.VISITS) { invalidate(ticket) }
    try {
        if (!gate.read(ticket, provider, publish)) return
        awaitCancellation()
    } finally {
        admission.close()
        invalidate(ticket)
    }
}

/** The caller supplies the single visible DayTimelineLanes owner and a Visit-only update signal. */
internal suspend fun observeVisitDayLane(
    consent: SourceConsentGate,
    changes: () -> Flow<Unit>,
    store: SavedVisits,
    newTicket: () -> DaySourceRequest,
    publish: (DaySourceRequest, DaySourceState.Complete) -> Unit,
    invalidate: (DaySourceRequest) -> Unit,
) {
    val gate = DaySourceGate(consent)
    val provider = VisitDaySource(store)
    consent.observe(JournalSource.VISITS).collectLatest { status ->
        if (!status.enabled || status.access != SourceAccess.READY) return@collectLatest
        changes().collectLatest {
            retainVisitDayLane(gate, newTicket(), provider, publish, invalidate)
        }
    }
}
