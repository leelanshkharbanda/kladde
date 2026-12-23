package com.kladde.app.events

import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceProvider
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue

internal fun CalendarOccurrence.toDaySourceRow(): DaySourceRow =
    DaySourceRow(
        id =
            DaySourceId(
                source = DaySource.CALENDAR,
                namespace = id.calendarId.value.toString(),
                item = "${id.eventId}:${id.occurrenceStartMs}",
            ),
        time =
            when (val occurrenceTime = time) {
                is CalendarOccurrenceTime.Dates -> {
                    DayEventTime.Dates(
                        first = occurrenceTime.startDate,
                        endExclusive = occurrenceTime.endDateExclusive,
                    )
                }

                is CalendarOccurrenceTime.Span -> {
                    DayEventTime.Span(
                        start = occurrenceTime.start,
                        endExclusive = occurrenceTime.endExclusive,
                    )
                }
            },
        label = title?.takeIf(String::isNotBlank),
    )

internal fun DaySourceRow.toCalendarOccurrenceId(): CalendarOccurrenceId? {
    if (id.source != DaySource.CALENDAR) return null
    val calendarId = id.namespace.toLongOrNull()?.takeIf { it > 0 } ?: return null
    val separator = id.item.indexOf(':')
    if (separator <= 0 || separator >= id.item.lastIndex) return null
    val eventId =
        id.item
            .substring(0, separator)
            .toLongOrNull()
            ?.takeIf { it > 0 } ?: return null
    val startMs = id.item.substring(separator + 1).toLongOrNull() ?: return null
    return CalendarOccurrenceId(CalendarId(calendarId), eventId, startMs)
}

internal class CalendarDaySourceProvider(
    private val calendar: CalendarProvider,
    private val selected: CalendarSelection,
) : DaySourceProvider {
    override suspend fun read(request: DaySourceRequest): DaySourceState.Complete {
        if (request.source != DaySource.CALENDAR) {
            return DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
        }
        if (selected.ids.isEmpty()) return DaySourceState.Empty
        val visible =
            calendar.visibleCalendars()
                ?: return DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
        val selection = selected.visibleAmong(visible)
        if (selection.ids.isEmpty()) return DaySourceState.Empty
        val window = CalendarDayWindow(request.day.date, request.day.zone)
        val rows =
            calendar.instances(CalendarRange.forDay(window), selection.ids)
                ?: return DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
        val occurrences = calendarOccurrences(window, selection, rows)
        return if (occurrences.isEmpty()) {
            DaySourceState.Empty
        } else {
            DaySourceState.Ready(DaySourceValue.Rows(occurrences.map(CalendarOccurrence::toDaySourceRow)))
        }
    }
}

internal suspend fun loadCalendarDay(
    gate: DaySourceGate,
    provider: CalendarProvider,
    ticket: DaySourceRequest,
    selected: CalendarSelection,
    publish: (DaySourceRequest, DaySourceState.Complete) -> Unit,
): Boolean = gate.read(ticket, CalendarDaySourceProvider(provider, selected), publish)

internal suspend fun openCalendarOccurrence(
    controller: CalendarController,
    day: DayRequest,
    row: DaySourceRow,
    selected: CalendarSelection,
    publish: (CalendarResult<CalendarViewRequest?>) -> Unit,
) {
    val id =
        row.toCalendarOccurrenceId() ?: run {
            publish(CalendarResult.Available(null))
            return
        }
    if (id.calendarId !in selected.ids) {
        publish(CalendarResult.Available(null))
        return
    }
    var visibleResult: CalendarResult<List<VisibleCalendar>>? = null
    controller.visibleCalendars { visibleResult = it }
    val visible =
        when (val result = visibleResult) {
            is CalendarResult.Available -> {
                result.value
            }

            CalendarResult.Disabled -> {
                publish(CalendarResult.Disabled)
                return
            }

            CalendarResult.Requesting -> {
                publish(CalendarResult.Requesting)
                return
            }

            CalendarResult.Revoked -> {
                publish(CalendarResult.Revoked)
                return
            }

            CalendarResult.Unavailable, null -> {
                publish(CalendarResult.Unavailable)
                return
            }
        }
    val selection = selected.visibleAmong(visible)
    if (id.calendarId !in selection.ids) {
        publish(CalendarResult.Available(null))
        return
    }
    val window = CalendarDayWindow(day.date, day.zone)
    controller.open(window, selection, id) { _, result -> publish(result) }
}
