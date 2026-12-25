package com.kladde.app.calendar

import com.kladde.app.database.MoodPeriod
import com.kladde.app.search.SearchDates
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchInputError
import com.kladde.app.search.SearchMatch
import com.kladde.app.search.SearchMedia
import com.kladde.app.search.SearchRequest
import com.kladde.app.search.SearchResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth

class CalendarSearchBridgeTest {
    @Test
    fun monthBoundsIntersectSearchDatesWithoutReplacingOtherFacetsOrQuery() {
        val leapingFebruary = YearMonth.of(2024, 2)
        val request =
            SearchRequest(
                "Tea",
                SearchFilters(
                    dates = SearchDates(LocalDate.of(2024, 1, 29), LocalDate.of(2024, 2, 12)),
                    personIds = setOf("ana"),
                    tagIds = setOf("lake"),
                    moods = setOf(4),
                    bookmarkedOnly = true,
                    media = setOf(SearchMedia.AUDIO),
                ),
            )
        assertEquals(
            request.copy(filters = request.filters.copy(dates = SearchDates(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 12)))),
            request.inCalendarMonth(leapingFebruary),
        )
        assertEquals(
            SearchDates(leapingFebruary.atDay(1), leapingFebruary.atDay(29)),
            SearchRequest().inCalendarMonth(leapingFebruary)?.filters?.dates,
        )
        assertNull(request.inCalendarMonth(YearMonth.of(2024, 3)))
    }

    @Test
    fun filteredCountAndRingUseTheSameStoredLocalRowsIncludingUnratedActivity() {
        val storedDay = LocalDate.of(2024, 2, 29)
        val rows =
            listOf(
                SearchMatch("morning", storedDay, 1, 19800, 60, 3),
                SearchMatch("midday", storedDay, 2, -18000, 900, 5),
                SearchMatch("unrated", storedDay, 3, 0, 1190, null),
            )
        val projection = SearchResult.Filtered(rows, hasEntries = true, activeCount = 2).toCalendarDays()
        val day = projection.getValue(storedDay)
        assertEquals(3, CalendarMonth(YearMonth.from(storedDay), projection).postCount)
        assertEquals(3, day.postCount)
        assertEquals(3, day.periods[MoodPeriod.MORNING]?.score)
        assertEquals(5, day.periods[MoodPeriod.MIDDAY]?.score)
        assertNull(day.periods[MoodPeriod.EVENING]?.score)
        assertEquals(setOf("morning", "midday"), day.samples.mapTo(mutableSetOf()) { it.entryId })
    }

    @Test
    fun rejectedSearchCannotSilentlyBecomeUnfilteredCalendarData() {
        val rejected = SearchResult.InvalidQuery(SearchInputError.NO_SEARCHABLE_TEXT, hasEntries = true)
        assertTrue(runCatching { rejected.toCalendarDays() }.isFailure)
        assertTrue(SearchResult.Filtered(emptyList(), hasEntries = true, activeCount = 1).toCalendarDays().isEmpty())
    }

    @Test
    fun openEndedDateBoundsMeetInclusivelyOnLeapDay() {
        val leap = LocalDate.of(2024, 2, 29)
        val february = YearMonth.from(leap)
        val march = february.plusMonths(1)
        val after = SearchRequest("Tea", SearchFilters(personIds = setOf("ana"), dates = SearchDates(from = leap)))
        val before = after.copy(filters = after.filters.copy(dates = SearchDates(through = leap)))

        assertEquals(
            after.copy(filters = after.filters.copy(dates = SearchDates(leap, leap))),
            after.inCalendarMonth(february),
        )
        assertNull(after.inCalendarMonth(february.minusMonths(1)))
        assertEquals(SearchDates(march.atDay(1), march.atEndOfMonth()), after.inCalendarMonth(march)?.filters?.dates)
        assertEquals(SearchDates(february.atDay(1), leap), before.inCalendarMonth(february)?.filters?.dates)
        assertNull(before.inCalendarMonth(march))
    }

    @Test
    fun rowsCrossingUtcMonthInOppositeDirectionsUseTheirSavedCalendarMonth() {
        val leap = LocalDate.of(2024, 2, 29)
        val march = leap.plusDays(1)
        val leapInNewYork =
            SearchMatch(
                "leap-rated",
                leap,
                Instant.parse("2024-03-01T02:30:00Z").toEpochMilli(),
                -18_000,
                1_290,
                4,
            )
        val leapUnrated = leapInNewYork.copy(entryId = "leap-unrated", mood = null)
        val marchInKolkata =
            SearchMatch(
                "march-rated",
                march,
                Instant.parse("2024-02-29T19:00:00Z").toEpochMilli(),
                19_800,
                30,
                5,
            )
        val days =
            SearchResult
                .Filtered(
                    listOf(marchInKolkata, leapUnrated, leapInNewYork),
                    hasEntries = true,
                    activeCount = 1,
                ).toCalendarDays()
        val februaryProjection = CalendarMonth(YearMonth.from(leap), days)

        assertEquals(2, februaryProjection.postCount)
        assertEquals(2, februaryProjection[leap]?.postCount)
        assertEquals(listOf("leap-rated"), februaryProjection[leap]?.samples?.map { it.entryId })
        assertNull(februaryProjection[march])
        assertEquals(1, CalendarMonth(YearMonth.from(march), days).postCount)
    }
}
