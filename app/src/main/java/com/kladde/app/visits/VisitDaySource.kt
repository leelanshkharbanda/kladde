package com.kladde.app.visits

import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceProvider
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue
import java.time.Instant

internal fun interface SavedVisits {
    suspend fun overlapping(
        start: Instant,
        endExclusive: Instant,
    ): List<RecordedVisit>
}

internal class VisitDaySource(
    private val store: SavedVisits,
) : DaySourceProvider {
    override suspend fun read(request: DaySourceRequest): DaySourceState.Complete {
        if (request.source != DaySource.VISITS) {
            return DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
        }
        val window = request.day.window
        if (window.start >= window.endExclusive) return DaySourceState.Empty
        val visits =
            store
                .overlapping(window.start, window.endExclusive)
                .filter { window.overlaps(it.start, it.end) }
        if (visits.isEmpty()) return DaySourceState.Empty
        val byId = visits.groupBy(RecordedVisit::id)
        if (byId.values.any { sameId -> sameId.any { it != sameId.first() } }) {
            return DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
        }
        return DaySourceState.Ready(
            DaySourceValue.Rows(
                byId.values.map { duplicates ->
                    val visit = duplicates.first()
                    DaySourceRow(
                        DaySourceId(DaySource.VISITS, "saved-visit", visit.id.toString()),
                        DayEventTime.Span(visit.start, visit.end),
                    )
                },
            ),
        )
    }
}
