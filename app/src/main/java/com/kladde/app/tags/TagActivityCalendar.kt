package com.kladde.app.tags

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters.previousOrSame

internal data class TagActivityRange(
    val start: LocalDate,
    val endExclusive: LocalDate,
) {
    init {
        require(endExclusive > start) { "Tag activity range must include at least one day" }
    }

    companion object {
        fun month(month: YearMonth) = TagActivityRange(month.atDay(1), month.plusMonths(1).atDay(1))
    }
}

internal fun tagWindow(month: YearMonth) = TagActivityRange(month.minusMonths(2).atDay(1), month.plusMonths(1).atDay(1))

internal fun initialTagMonth(
    today: LocalDate,
    latest: LocalDate?,
): YearMonth {
    val current = YearMonth.from(today)
    return if (latest != null && (latest < tagWindow(current).start || latest > today)) YearMonth.from(latest) else current
}

internal fun tagActivityWeeks(
    range: TagActivityRange,
    firstDay: DayOfWeek,
): List<List<LocalDate?>> =
    generateSequence(range.start.with(previousOrSame(firstDay))) { it.plusWeeks(1) }
        .takeWhile { it < range.endExclusive }
        .map { week ->
            List(7) { index ->
                week.plusDays(index.toLong()).takeIf { it >= range.start && it < range.endExclusive }
            }
        }.toList()
