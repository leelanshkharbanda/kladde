package com.kladde.app.tags

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TagActivityWindowTest {
    @Test
    fun everyDateAppearsOnceAcrossLeapDayAndMonthBoundaries() {
        val range = tagWindow(YearMonth.of(2028, 3))
        val weeks = tagActivityWeeks(range, DayOfWeek.MONDAY)

        assertEquals(LocalDate.of(2028, 1, 1), range.start)
        assertEquals(LocalDate.of(2028, 4, 1), range.endExclusive)
        assertEquals(14, weeks.size)
        assertEquals(7, weeks.first().size)
        assertNull(weeks.first().first())
        assertEquals(LocalDate.of(2028, 1, 1), weeks.first()[5])
        val dates = weeks.flatten().filterNotNull()
        assertEquals((1..91).map { LocalDate.of(2028, 1, 1).plusDays(it - 1L) }, dates)
        assertEquals(LocalDate.of(2028, 2, 29), weeks.first { LocalDate.of(2028, 2, 29) in it }[1])
        assertNull(weeks.last().last())
    }

    @Test
    fun firstWeekUsesLocaleOrderAndDefaultsToMostRelevantMonth() {
        val today = LocalDate.of(2028, 3, 5)
        val range = tagWindow(YearMonth.from(today))
        val sundayWeeks = tagActivityWeeks(range, DayOfWeek.SUNDAY)
        assertEquals(LocalDate.of(2028, 1, 1), sundayWeeks.first()[6])
        assertEquals(LocalDate.of(2028, 1, 2), sundayWeeks[1][0])
        assertEquals(YearMonth.of(2028, 3), initialTagMonth(today, null))
        assertEquals(YearMonth.of(2028, 3), initialTagMonth(today, LocalDate.of(2028, 1, 1)))
        assertEquals(YearMonth.of(2027, 8), initialTagMonth(today, LocalDate.of(2027, 8, 16)))
        assertEquals(YearMonth.of(2028, 5), initialTagMonth(today, LocalDate.of(2028, 5, 1)))
    }
}
