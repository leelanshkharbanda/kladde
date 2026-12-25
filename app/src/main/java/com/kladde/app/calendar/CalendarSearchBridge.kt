package com.kladde.app.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.MoodPost
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.search.SearchDates
import com.kladde.app.search.SearchFilterSheet
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.search.SearchResult
import com.kladde.app.search.SearchUiState
import com.kladde.app.search.searchDirectoryState
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.time.LocalDate
import java.time.YearMonth

internal fun SearchRequest.inCalendarMonth(month: YearMonth): SearchRequest? {
    val first = month.atDay(1)
    val last = month.atEndOfMonth()
    val start = maxOf(first, filters.dates?.from ?: first)
    val end = minOf(last, filters.dates?.through ?: last)
    if (start > end) return null
    return copy(filters = filters.copy(dates = SearchDates(start, end)))
}

internal fun SearchRequest.inCalendarYear(year: Int): SearchRequest? {
    val first = LocalDate.of(year, 1, 1)
    val last = LocalDate.of(year, 12, 31)
    val start = maxOf(first, filters.dates?.from ?: first)
    val end = minOf(last, filters.dates?.through ?: last)
    if (start > end) return null
    return copy(filters = filters.copy(dates = SearchDates(start, end)))
}

internal fun SearchResult.toCalendarDays(): Map<LocalDate, DailyMood> {
    require(this !is SearchResult.InvalidQuery) { "A rejected request is not a calendar projection" }
    return matches.groupBy { it.day }.mapValues { (day, matches) ->
        DailyMood.fromPosts(
            day,
            matches.map {
                MoodPost(it.day.toString(), it.entryId, it.occurredMs, it.offsetSec, it.minute, it.mood)
            },
        )
    }
}

@Composable
internal fun SearchFilteredCalendar(
    moods: MoodRepository,
    search: SearchRepository,
    filterState: SearchUiState,
    cursor: CalendarCursor,
    today: LocalDate,
    onOpenDay: (LocalDate) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unlocked by filterState.unlocked.collectAsState()
    if (!unlocked) return
    val request by filterState.requests.collectAsState()
    var filterOpen by remember { mutableStateOf(false) }
    val active = request.filters.activeCount + if (request.query.isNotBlank()) 1 else 0
    val projection =
        remember(moods, search, request, active) {
            CalendarFilterProjection(
                activeCount = active,
                onOpen = { filterOpen = true },
                observeYear = { year ->
                    if (active == 0) {
                        moods.observeRange(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31))
                    } else {
                        val limited = request.inCalendarYear(year)
                        if (limited == null) flowOf(emptyMap()) else search.observe(limited).map { it.toCalendarDays() }
                    }
                },
                observeMonth = { month ->
                    if (active == 0) {
                        moods.observeRange(month.atDay(1), month.atEndOfMonth())
                    } else {
                        val limited = request.inCalendarMonth(month)
                        if (limited == null) flowOf(emptyMap()) else search.observe(limited).map { it.toCalendarDays() }
                    }
                },
            )
        }

    CalendarScreen(moods, cursor, today, onOpenDay, onClose, filters = projection, modifier = modifier)
    if (filterOpen) {
        SearchFilterSheet(
            request.filters,
            searchDirectoryState(search),
            onApply = {
                filterState.filters(it)
                filterOpen = false
            },
            onClose = { filterOpen = false },
        )
    }
}
