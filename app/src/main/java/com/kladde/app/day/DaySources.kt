package com.kladde.app.day

import java.time.Instant
import java.time.LocalDate

internal enum class DaySource { LIBRARY_PHOTOS, CALENDAR, STEPS, SLEEP, WORKOUTS, VISITS, WEATHER }

internal data class DaySourceId(
    val source: DaySource,
    val namespace: String,
    val item: String,
) {
    init {
        require(namespace.isNotBlank() && item.isNotBlank())
    }
}

internal sealed interface DayEventTime {
    data class At(
        val instant: Instant,
    ) : DayEventTime

    data class Span(
        val start: Instant,
        val endExclusive: Instant,
    ) : DayEventTime {
        init {
            require(start < endExclusive)
        }
    }

    data class Dates(
        val first: LocalDate,
        val endExclusive: LocalDate,
    ) : DayEventTime {
        init {
            require(first < endExclusive)
        }
    }
}

internal data class DaySourceRow(
    val id: DaySourceId,
    val time: DayEventTime,
    val label: String? = null,
) {
    init {
        require(
            when (id.source) {
                DaySource.LIBRARY_PHOTOS, DaySource.SLEEP -> time is DayEventTime.At
                DaySource.CALENDAR -> time is DayEventTime.Span || time is DayEventTime.Dates
                DaySource.WORKOUTS, DaySource.VISITS -> time is DayEventTime.Span
                DaySource.STEPS, DaySource.WEATHER -> false
            },
        )
    }

    fun includes(window: DayWindow): Boolean =
        when (time) {
            is DayEventTime.At -> window.contains(time.instant)
            is DayEventTime.Span -> window.overlaps(time.start, time.endExclusive)
            is DayEventTime.Dates -> window.containsDates(time.first, time.endExclusive)
        }

    fun timelineTime(window: DayWindow): Instant? =
        when (time) {
            is DayEventTime.At -> time.instant
            is DayEventTime.Span -> maxOf(time.start, window.start)
            is DayEventTime.Dates -> null
        }
}

internal sealed interface DaySourceValue {
    data class Rows(
        val rows: List<DaySourceRow>,
    ) : DaySourceValue

    data class Steps(
        val count: Long,
    ) : DaySourceValue {
        init {
            require(count >= 0)
        }
    }

    data class Weather(
        val lowC: Double,
        val highC: Double,
    ) : DaySourceValue {
        init {
            require(lowC.isFinite() && highC.isFinite() && lowC <= highC)
        }
    }
}

internal sealed interface DaySourceState {
    data object Disabled : DaySourceState

    data object Loading : DaySourceState

    sealed interface Complete : DaySourceState

    data object Denied : Complete

    data object Empty : Complete

    data class Unavailable(
        val reason: Reason,
    ) : Complete

    data class Ready(
        val value: DaySourceValue,
    ) : Complete

    enum class Reason { UNSUPPORTED, FAILED, INVALID_RESPONSE, HISTORY_UNAVAILABLE }
}

internal data class DaySourceRequest(
    val day: DayRequest,
    val source: DaySource,
    val generation: Long,
)

internal fun interface DaySourceProvider {
    suspend fun read(request: DaySourceRequest): DaySourceState.Complete
}

internal fun normalizeDaySource(
    ticket: DaySourceRequest,
    state: DaySourceState.Complete,
): DaySourceState.Complete {
    if (state !is DaySourceState.Ready) return state
    return when (val value = state.value) {
        is DaySourceValue.Steps -> {
            state.takeIf { ticket.source == DaySource.STEPS }
        }

        is DaySourceValue.Weather -> {
            state.takeIf { ticket.source == DaySource.WEATHER }
        }

        is DaySourceValue.Rows -> {
            if (
                ticket.source != DaySource.STEPS && ticket.source != DaySource.WEATHER &&
                value.rows.all { it.id.source == ticket.source }
            ) {
                val rows =
                    value.rows
                        .asSequence()
                        .filter { it.includes(ticket.day.window) }
                        .distinctBy(DaySourceRow::id)
                        .toList()
                if (rows.isEmpty()) DaySourceState.Empty else DaySourceState.Ready(DaySourceValue.Rows(rows))
            } else {
                null
            }
        }
    } ?: DaySourceState.Unavailable(DaySourceState.Reason.INVALID_RESPONSE)
}
