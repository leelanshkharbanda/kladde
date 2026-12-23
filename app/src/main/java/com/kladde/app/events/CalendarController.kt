package com.kladde.app.events

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import java.io.Closeable

internal interface CalendarProvider {
    suspend fun visibleCalendars(): List<VisibleCalendar>?

    suspend fun instances(
        range: CalendarRange,
        selected: Set<CalendarId>,
        occurrence: CalendarOccurrenceId? = null,
    ): List<CalendarInstance>?
}

internal sealed interface CalendarResult<out T> {
    data class Available<T>(
        val value: T,
    ) : CalendarResult<T>

    data object Disabled : CalendarResult<Nothing>

    data object Requesting : CalendarResult<Nothing>

    data object Revoked : CalendarResult<Nothing>

    data object Unavailable : CalendarResult<Nothing>
}

internal class CalendarController(
    private val gate: SourceConsentGate,
    private val provider: CalendarProvider,
) {
    fun onInvalidated(clear: () -> Unit): Closeable = gate.onInvalidate(JournalSource.CALENDAR, clear)

    suspend fun visibleCalendars(publish: (CalendarResult<List<VisibleCalendar>>) -> Unit) =
        guarded(publish) {
            provider.visibleCalendars()?.let { CalendarResult.Available(it.distinctBy(VisibleCalendar::id)) }
                ?: CalendarResult.Unavailable
        }

    suspend fun load(
        window: CalendarDayWindow,
        selection: CalendarSelection,
        publish: (CalendarDayWindow, CalendarResult<List<CalendarOccurrence>>) -> Unit,
    ) {
        val snapshot = CalendarSelection(selection.ids.toSet())
        guarded({ publish(window, it) }) { read(window, snapshot) }
    }

    suspend fun open(
        window: CalendarDayWindow,
        selection: CalendarSelection,
        id: CalendarOccurrenceId,
        publish: (CalendarDayWindow, CalendarResult<CalendarViewRequest?>) -> Unit,
    ) {
        val snapshot = CalendarSelection(selection.ids.toSet())
        guarded({ publish(window, it) }) {
            if (id.calendarId !in snapshot.ids) {
                CalendarResult.Available(null)
            } else {
                provider.instances(CalendarRange.forDay(window), setOf(id.calendarId), id)?.let { rows ->
                    CalendarResult.Available(calendarView(window, snapshot, rows, id))
                } ?: CalendarResult.Unavailable
            }
        }
    }

    private suspend fun read(
        window: CalendarDayWindow,
        selection: CalendarSelection,
    ): CalendarResult<List<CalendarOccurrence>> {
        if (selection.ids.isEmpty()) return CalendarResult.Available(emptyList())
        return provider.instances(CalendarRange.forDay(window), selection.ids)?.let { rows ->
            CalendarResult.Available(calendarOccurrences(window, selection, rows))
        } ?: CalendarResult.Unavailable
    }

    private suspend fun <T> guarded(
        publish: (CalendarResult<T>) -> Unit,
        load: suspend () -> CalendarResult<T>,
    ) {
        val exposed = gate.read(JournalSource.CALENDAR, load = { load() }, publish = publish)
        if (!exposed) {
            val access = gate.status(JournalSource.CALENDAR).access
            if (access == SourceAccess.READY) return
            publish(
                when (access) {
                    SourceAccess.DISABLED -> CalendarResult.Disabled
                    SourceAccess.REQUESTING -> CalendarResult.Requesting
                    SourceAccess.REVOKED -> CalendarResult.Revoked
                    SourceAccess.READY -> error("unreachable")
                    SourceAccess.UNAVAILABLE, SourceAccess.PARTIAL -> CalendarResult.Unavailable
                },
            )
        }
    }
}
