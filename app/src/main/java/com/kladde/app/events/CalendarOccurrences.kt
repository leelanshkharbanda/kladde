package com.kladde.app.events

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

@JvmInline
internal value class CalendarId(
    val value: Long,
) {
    init {
        require(value > 0)
    }
}

internal data class CalendarSelection(
    val ids: Set<CalendarId>,
)

internal data class VisibleCalendar(
    val id: CalendarId,
    val name: String?,
)

/**
 * Half-open local calendar day `[start, endExclusive)` in [zone].
 * A DST transition day can span 23 or 25 hours.
 */
internal data class CalendarDayWindow(
    val date: LocalDate,
    val zone: ZoneId,
) {
    val start: Instant = date.atStartOfDay(zone).toInstant()
    val endExclusive: Instant = date.plusDays(1).atStartOfDay(zone).toInstant()
}

internal data class CalendarRange(
    val start: Instant,
    val endExclusive: Instant,
) {
    companion object {
        fun forDay(window: CalendarDayWindow): CalendarRange {
            val utc = window.date.atStartOfDay(ZoneOffset.UTC).toInstant()
            val utcEnd =
                window.date
                    .plusDays(1)
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
            return CalendarRange(minOf(window.start, utc), maxOf(window.endExclusive, utcEnd))
        }
    }
}

internal data class CalendarOccurrenceId(
    val calendarId: CalendarId,
    val eventId: Long,
    val occurrenceStartMs: Long,
)

internal sealed interface CalendarOccurrenceTime {
    fun includes(window: CalendarDayWindow): Boolean

    fun timelineTime(window: CalendarDayWindow): Instant?

    data class Dates(
        val startDate: LocalDate,
        val endDateExclusive: LocalDate,
    ) : CalendarOccurrenceTime {
        override fun includes(window: CalendarDayWindow): Boolean = window.date >= startDate && window.date < endDateExclusive

        override fun timelineTime(window: CalendarDayWindow): Instant? = null
    }

    data class Span(
        val start: Instant,
        val endExclusive: Instant,
    ) : CalendarOccurrenceTime {
        override fun includes(window: CalendarDayWindow): Boolean = start < window.endExclusive && endExclusive > window.start

        override fun timelineTime(window: CalendarDayWindow): Instant = maxOf(start, window.start)
    }
}

internal data class CalendarInstance(
    val calendarId: CalendarId,
    val eventId: Long,
    val beginMs: Long,
    val endMs: Long,
    val allDay: Boolean,
    val title: String?,
    val canceled: Boolean,
    val originalEventId: Long? = null,
    val originalStartMs: Long? = null,
) {
    val isException: Boolean get() = originalEventId != null && originalStartMs != null
    val id: CalendarOccurrenceId
        get() =
            if (isException) {
                CalendarOccurrenceId(calendarId, checkNotNull(originalEventId), checkNotNull(originalStartMs))
            } else {
                CalendarOccurrenceId(calendarId, eventId, beginMs)
            }
}

@ConsistentCopyVisibility
internal data class CalendarOccurrence internal constructor(
    val id: CalendarOccurrenceId,
    val time: CalendarOccurrenceTime,
    val title: String?,
) {
    val stableKey: String
        get() = "calendar:${id.calendarId.value}:${id.eventId}:${id.occurrenceStartMs}"
}

@ConsistentCopyVisibility
internal data class CalendarViewRequest internal constructor(
    val eventId: Long,
    val beginMs: Long,
    val endMs: Long,
)

internal fun calendarOccurrences(
    window: CalendarDayWindow,
    selection: CalendarSelection,
    instances: List<CalendarInstance>,
): List<CalendarOccurrence> =
    currentInstances(selection, instances)
        .mapNotNull { it.toOccurrence(window) }
        .sortedWith(
            compareBy<CalendarOccurrence> { it.time !is CalendarOccurrenceTime.Dates }
                .thenBy { it.time.timelineTime(window) ?: window.start }
                .thenBy { it.id.calendarId.value }
                .thenBy { it.id.eventId }
                .thenBy { it.id.occurrenceStartMs },
        )

internal fun calendarView(
    window: CalendarDayWindow,
    selection: CalendarSelection,
    instances: List<CalendarInstance>,
    id: CalendarOccurrenceId,
): CalendarViewRequest? =
    currentInstances(selection, instances)
        .firstOrNull {
            it.id == id && it.toOccurrence(window) != null
        }?.let { CalendarViewRequest(it.eventId, it.beginMs, it.endMs) }

internal fun formatOccurrenceTime(
    time: CalendarOccurrenceTime,
    window: CalendarDayWindow,
    is24Hour: Boolean,
    allDayLabel: String,
    locale: Locale = Locale.getDefault(),
): String =
    when (time) {
        is CalendarOccurrenceTime.Dates -> {
            allDayLabel
        }

        is CalendarOccurrenceTime.Span -> {
            val pattern = if (is24Hour) "HH:mm" else "h:mm a"
            val formatter = DateTimeFormatter.ofPattern(pattern, locale)
            val localStart = time.start.atZone(window.zone).toLocalTime()
            val localEnd = time.endExclusive.atZone(window.zone).toLocalTime()
            "${formatter.format(localStart)} – ${formatter.format(localEnd)}"
        }
    }

private fun currentInstances(
    selection: CalendarSelection,
    instances: List<CalendarInstance>,
): List<CalendarInstance> =
    instances
        .asSequence()
        .filter { it.calendarId in selection.ids }
        .groupBy(CalendarInstance::id)
        .values
        .mapNotNull { group ->
            if (group.any(CalendarInstance::canceled)) {
                null
            } else {
                group.filter(CalendarInstance::isException).ifEmpty { group }.minWith(
                    compareBy(CalendarInstance::beginMs, CalendarInstance::endMs, CalendarInstance::eventId)
                        .thenBy { it.title.orEmpty() },
                )
            }
        }

private fun CalendarInstance.toOccurrence(window: CalendarDayWindow): CalendarOccurrence? {
    if (eventId <= 0 || endMs <= beginMs) return null
    val begin = Instant.ofEpochMilli(beginMs)
    val end = Instant.ofEpochMilli(endMs)
    val time =
        if (allDay) {
            val startUtc = begin.atOffset(ZoneOffset.UTC)
            val endUtc = end.atOffset(ZoneOffset.UTC)
            if (startUtc.toLocalTime() != LocalTime.MIDNIGHT || endUtc.toLocalTime() != LocalTime.MIDNIGHT) {
                return null
            }
            CalendarOccurrenceTime.Dates(startUtc.toLocalDate(), endUtc.toLocalDate())
        } else {
            CalendarOccurrenceTime.Span(begin, end)
        }
    return if (time.includes(window)) CalendarOccurrence(id, time, title) else null
}
