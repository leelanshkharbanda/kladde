package com.kladde.app.calendar

import com.kladde.app.database.MoodPeriod
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.MoodPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.WeekFields
import java.util.Locale

class CalendarContractTest {
    @Test
    fun februaryLeapDayAndLocalSundayAndMondayStayInTheirOwnColumns() {
        val month = YearMonth.of(2024, 2)
        val unitedStates = monthGrid(month, WeekFields.of(Locale.US).firstDayOfWeek)
        val germany = monthGrid(month, WeekFields.of(Locale.GERMANY).firstDayOfWeek)
        assertEquals(DayOfWeek.SUNDAY, unitedStates.weekdays.first())
        assertEquals(DayOfWeek.MONDAY, germany.weekdays.first())
        assertEquals(month.atDay(1), unitedStates.weeks[0][4])
        assertEquals(month.atDay(1), germany.weeks[0][3])
        assertEquals(month.atDay(29), unitedStates.weeks[4][4])
        assertEquals(month.atDay(29), germany.weeks[4][3])
        assertNull(unitedStates.weeks[0][3])
        assertNull(germany.weeks[4][4])
    }

    @Test
    fun sixWeekMonthContainsEveryDateOnceAndNeverAWidthDependentWrap() {
        val month = YearMonth.of(2020, 8)
        val grid = monthGrid(month, DayOfWeek.MONDAY)
        assertEquals(6, grid.weeks.size)
        assertTrue(grid.weeks.all { it.size == 7 })
        assertEquals((1..31).map(month::atDay), grid.weeks.flatten().filterNotNull())
        assertEquals(month.atDay(31), grid.weeks.last().first())
    }

    @Test
    fun currentYearStartsAtRealTodayMonthWhilePastYearsStartInDecember() {
        val today = LocalDate.of(2027, 1, 1)
        assertEquals(listOf(YearMonth.of(2027, 1)), calendarMonths(2027, today))
        assertEquals((12 downTo 1).map { YearMonth.of(2026, it) }, calendarMonths(2026, today))
    }

    @Test
    fun modeChangeTargetsTheSavedDayAfterTheDisplayedMonthMoves() {
        val chosen = LocalDate.of(2024, 2, 29)
        val newMonths = calendarMonths(2024, chosen.plusDays(1))
        val anchor = calendarModeAnchor(newMonths, "2024-03", chosen)
        assertEquals(YearMonth.of(2024, 2), newMonths[anchor.monthIndex])
        assertEquals(LocalDate.of(2024, 2, 29), anchor.day)
    }

    @Test
    fun modeChangeKeepsTheBrowsedMonthWhenSelectionIsFromAnotherYear() {
        val months = calendarMonths(2023, LocalDate.of(2024, 3, 1))
        val anchor = calendarModeAnchor(months, "2023-07", LocalDate.of(2024, 2, 29))
        assertEquals(YearMonth.of(2023, 7), months[anchor.monthIndex])
        assertNull(anchor.day)
    }

    @Test
    fun monthCountAndCellRetainTheSameStoredLocalSubsetAndMissingMoods() {
        val day = LocalDate.of(2024, 2, 29)
        val outside = day.plusDays(1)
        val posts =
            listOf(
                MoodPost(day.toString(), "morning", 1L, -18_000, 11 * 60, 2),
                MoodPost(day.toString(), "midday", 2L, -18_000, 12 * 60, 5),
                MoodPost(day.toString(), "other", 3L, -18_000, 19 * 60, null),
            )
        val outsideMood = DailyMood.fromPosts(outside, listOf(posts.first().copy(day = outside.toString(), entryId = "outside")))
        val data = CalendarMonth(YearMonth.from(day), mapOf(day to DailyMood.fromPosts(day, posts), outside to outsideMood))
        assertEquals(3, data.postCount)
        assertEquals(3, data[day]?.postCount)
        assertEquals(2, data[day]?.periods?.get(MoodPeriod.MORNING)?.score)
        assertEquals(5, data[day]?.periods?.get(MoodPeriod.MIDDAY)?.score)
        assertNull(data[day]?.periods?.get(MoodPeriod.EVENING)?.score)
        assertNull(data[outside])
    }
}
