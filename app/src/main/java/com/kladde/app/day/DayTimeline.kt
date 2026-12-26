package com.kladde.app.day

import com.kladde.app.database.EntryEntity
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal sealed interface DayRowId {
    data class Journal(
        val id: String,
    ) : DayRowId

    data class External(
        val id: DaySourceId,
    ) : DayRowId
}

internal sealed interface DayRow {
    val id: DayRowId
    val sortTime: Instant

    data class Post(
        val entry: EntryEntity,
    ) : DayRow {
        override val id = DayRowId.Journal(entry.id)
        override val sortTime: Instant = Instant.ofEpochMilli(entry.occurredMs)
    }

    data class External(
        val source: DaySourceRow,
        override val sortTime: Instant,
    ) : DayRow {
        override val id = DayRowId.External(source.id)
    }
}

@ConsistentCopyVisibility
internal data class DayTimeline private constructor(
    val request: DayRequest,
    val journal: DayJournal? = null,
    private val lanes: Map<DaySource, DaySourceState> = emptyMap(),
    private val pending: Map<DaySource, DaySourceRequest> = emptyMap(),
    private val serial: Long = request.generation,
) {
    fun select(
        date: LocalDate,
        zone: ZoneId,
    ): DayTimeline = DayTimeline(request.copy(date = date, zone = zone, generation = Math.addExact(serial, 1)))

    fun updateJournal(result: DayJournal): DayTimeline = if (result.request == request) copy(journal = result) else this

    fun sourceState(source: DaySource): DaySourceState = lanes[source] ?: DaySourceState.Disabled

    fun load(source: DaySource): Pair<DayTimeline, DaySourceRequest> {
        val generation = Math.addExact(serial, 1)
        val ticket = DaySourceRequest(request, source, generation)
        return copy(
            lanes = lanes + (source to DaySourceState.Loading),
            pending = pending + (source to ticket),
            serial = generation,
        ) to ticket
    }

    fun disable(source: DaySource): DayTimeline = copy(lanes = lanes - source, pending = pending - source)

    fun deny(source: DaySource): DayTimeline = copy(lanes = lanes + (source to DaySourceState.Denied), pending = pending - source)

    fun finish(
        ticket: DaySourceRequest,
        state: DaySourceState.Complete,
    ): DayTimeline =
        if (pending[ticket.source] != ticket) {
            this
        } else {
            copy(
                lanes = lanes + (ticket.source to normalizeDaySource(ticket, state)),
                pending = pending - ticket.source,
            )
        }

    fun allDay(): List<DaySourceRow> =
        externalRows()
            .filter { it.time is DayEventTime.Dates }
            .sortedWith(compareBy({ it.id.namespace }, { it.id.item }))

    fun timed(): List<DayRow> =
        buildList<DayRow> {
            journal?.rows.orEmpty().forEach { add(DayRow.Post(it)) }
            externalRows().forEach { row ->
                row.timelineTime(request.window)?.let { add(DayRow.External(row, it)) }
            }
        }.sortedWith(
            compareBy<DayRow> { it.sortTime }
                .thenBy { row ->
                    when (row) {
                        is DayRow.Post -> -1
                        is DayRow.External -> row.source.id.source.ordinal
                    }
                }.thenBy { row ->
                    (row as? DayRow.External)
                        ?.source
                        ?.id
                        ?.namespace
                        .orEmpty()
                }.thenBy { row ->
                    when (row) {
                        is DayRow.Post -> row.entry.id
                        is DayRow.External -> row.source.id.item
                    }
                },
        )

    private fun externalRows(): List<DaySourceRow> =
        lanes.values.flatMap {
            ((it as? DaySourceState.Ready)?.value as? DaySourceValue.Rows)?.rows.orEmpty()
        }

    companion object {
        fun open(
            date: LocalDate,
            zone: ZoneId,
        ): DayTimeline = DayTimeline(DayRequest(date, zone, DayOwnerToken(), 0))
    }
}
