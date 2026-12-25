package com.kladde.app.people

import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale

internal data class ActivityGridCell(
    val date: LocalDate,
    val entryCount: Int,
    val inRange: Boolean,
)

internal data class ActivityGridWeek(
    val start: LocalDate,
    val days: List<ActivityGridCell>,
)

internal data class ActivityMonthLabel(
    val weekIndex: Int,
    val label: String,
)

internal data class PersonActivityGrid(
    val weeks: List<ActivityGridWeek>,
    val monthLabels: List<ActivityMonthLabel>,
    val activeDays: List<PersonActivity>,
)

internal fun buildPersonActivityGrid(
    activity: List<PersonActivity>,
    today: LocalDate,
    weekCount: Int = 16,
    locale: Locale = Locale.getDefault(),
): PersonActivityGrid {
    require(weekCount > 0) { "weekCount must be positive" }
    val firstDayOfWeek = WeekFields.of(locale).firstDayOfWeek
    val lastWeekStart = today.with(TemporalAdjusters.previousOrSame(firstDayOfWeek))
    val firstWeekStart = lastWeekStart.minusWeeks((weekCount - 1).toLong())
    val counts =
        activity
            .filter { it.entryCount > 0 }
            .mapNotNull { item -> runCatching { LocalDate.parse(item.day) to item.entryCount }.getOrNull() }
            .toMap()

    val weeks =
        List(weekCount) { weekIndex ->
            val start = firstWeekStart.plusWeeks(weekIndex.toLong())
            val days =
                List(7) { offset ->
                    val date = start.plusDays(offset.toLong())
                    val inRange = !date.isBefore(firstWeekStart) && !date.isAfter(today)
                    ActivityGridCell(
                        date = date,
                        entryCount = if (inRange) counts[date] ?: 0 else 0,
                        inRange = inRange,
                    )
                }
            ActivityGridWeek(start, days)
        }

    val monthLabels =
        buildList {
            var lastMonthKey: Pair<Int, Int>? = null
            weeks.forEachIndexed { index, week ->
                val firstInRange = week.days.firstOrNull { it.inRange }?.date ?: return@forEachIndexed
                val boundary =
                    if (index == 0) {
                        firstInRange
                    } else {
                        week.days.firstOrNull { it.inRange && it.date.dayOfMonth == 1 }?.date ?: firstInRange
                    }
                val monthKey = boundary.year to boundary.monthValue
                if (monthKey != lastMonthKey) {
                    add(ActivityMonthLabel(index, boundary.month.getDisplayName(TextStyle.SHORT, locale)))
                    lastMonthKey = monthKey
                }
            }
        }

    val activeDays =
        activity
            .filter { it.entryCount > 0 }
            .sortedByDescending { it.day }

    return PersonActivityGrid(weeks, monthLabels, activeDays)
}
