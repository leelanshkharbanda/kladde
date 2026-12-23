package com.kladde.app.calendar

import androidx.compose.runtime.Immutable
import com.kladde.app.mooddetail.DailyMood
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

@Immutable
internal data class MonthGrid(
    val weekdays: List<DayOfWeek>,
    val weeks: List<List<LocalDate?>>,
)

internal fun monthGrid(
    month: YearMonth,
    firstWeekday: DayOfWeek,
): MonthGrid {
    val weekdays = List(7) { firstWeekday.plus(it.toLong()) }
    val offset = weekdays.indexOf(month.atDay(1).dayOfWeek)
    val cellCount = ((offset + month.lengthOfMonth() + 6) / 7) * 7
    val cells =
        List(cellCount) { index ->
            val day = index - offset + 1
            if (day in 1..month.lengthOfMonth()) month.atDay(day) else null
        }
    return MonthGrid(weekdays, cells.chunked(7))
}

@Immutable
internal class CalendarMonth(
    val month: YearMonth,
    days: Map<LocalDate, DailyMood>,
) {
    private val entries = days.filterKeys { YearMonth.from(it) == month }
    val postCount = entries.values.sumOf(DailyMood::postCount)

    operator fun get(day: LocalDate): DailyMood? = entries[day]
}

internal fun calendarMonths(
    year: Int,
    today: LocalDate,
): List<YearMonth> {
    require(year in 1..today.year)
    val newest = if (year == today.year) today.monthValue else 12
    return (newest downTo 1).map { YearMonth.of(year, it) }
}

internal data class CalendarModeAnchor(
    val monthIndex: Int,
    val day: LocalDate?,
)

internal fun calendarModeAnchor(
    months: List<YearMonth>,
    visibleMonthKey: Any?,
    selectedDay: LocalDate?,
): CalendarModeAnchor {
    if (selectedDay != null) {
        val selectedIndex = months.indexOf(YearMonth.from(selectedDay))
        if (selectedIndex >= 0) return CalendarModeAnchor(selectedIndex, selectedDay)
    }
    val visibleIndex = months.indexOfFirst { it.toString() == visibleMonthKey }
    return CalendarModeAnchor(visibleIndex.coerceAtLeast(0), null)
}
