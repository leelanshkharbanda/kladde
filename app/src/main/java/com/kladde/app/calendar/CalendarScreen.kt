package com.kladde.app.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.MoodRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth

@Stable
internal class CalendarCursor(
    today: LocalDate,
) {
    val list = LazyListState()
    var year by mutableIntStateOf(today.year)
        private set
    var selected by mutableStateOf<LocalDate?>(null)
        private set
    var listMode by mutableStateOf(false)
        private set

    fun showYear(
        year: Int,
        today: LocalDate,
    ) {
        if (year in 1..today.year) this.year = year
    }

    fun select(day: LocalDate) {
        selected = day
    }

    fun toggleMode() {
        listMode = !listMode
    }

    fun clear(today: LocalDate) {
        selected = null
        year = today.year
        listMode = false
    }
}

internal class CalendarDayReveal(
    val day: LocalDate,
    val complete: (CalendarDayReveal) -> Unit,
)

internal data class CalendarFilterProjection(
    val activeCount: Int,
    val onOpen: () -> Unit,
    val observeYear: ((Int) -> Flow<Map<LocalDate, DailyMood>>)? = null,
    val observeMonth: (YearMonth) -> Flow<Map<LocalDate, DailyMood>>,
) {
    init {
        require(activeCount >= 0)
    }
}

private sealed interface YearLoad {
    data object Waiting : YearLoad

    data object Failed : YearLoad

    data class Ready(
        val months: Map<YearMonth, CalendarMonth>,
    ) : YearLoad
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarScreen(
    moods: MoodRepository,
    cursor: CalendarCursor,
    today: LocalDate,
    onOpenDay: (LocalDate) -> Unit,
    onClose: () -> Unit,
    filters: CalendarFilterProjection? = null,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false } }
    val displayYear = cursor.year.coerceAtMost(today.year)
    val months = remember(displayYear, today) { calendarMonths(displayYear, today) }
    val useYearQuery = filters == null || filters.observeYear != null
    var yearRevision by remember(displayYear, moods, filters) { mutableIntStateOf(0) }
    val yearSource =
        remember(useYearQuery, displayYear, moods, filters, yearRevision) {
            if (!useYearQuery) {
                null
            } else {
                val flow =
                    filters?.observeYear?.invoke(displayYear)
                        ?: moods.observeRange(LocalDate.of(displayYear, 1, 1), LocalDate.of(displayYear, 12, 31))
                flow
                    .map<Map<LocalDate, DailyMood>, YearLoad> { allDays ->
                        val byMonth =
                            allDays.entries
                                .groupBy { YearMonth.from(it.key) }
                                .mapValues { (ym, list) -> CalendarMonth(ym, list.associate { it.key to it.value }) }
                        YearLoad.Ready(byMonth)
                    }.catch { emit(YearLoad.Failed) }
            }
        }
    val yearLoad: YearLoad? =
        if (yearSource == null) {
            null
        } else {
            key(yearSource) {
                yearSource.collectAsState(initial = YearLoad.Waiting).value
            }
        }
    var editingYear by remember { mutableStateOf(false) }
    var pendingAnchor by remember { mutableStateOf<CalendarModeAnchor?>(null) }
    var pendingDay by remember { mutableStateOf<CalendarDayReveal?>(null) }
    val list = cursor.list
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val initialWidthPx =
        with(density) {
            LocalConfiguration.current.screenWidthDp.dp
                .roundToPx()
        }
    var viewportWidthPx by remember(initialWidthPx) { mutableIntStateOf(initialWidthPx) }
    val lockedToList = with(density) { viewportWidthPx.toDp() } < (7 * 48 + 16).dp || density.fontScale > 1.35f
    val showList = lockedToList || cursor.listMode
    val currentMode = stringResource(if (showList) R.string.calendar_list_mode else R.string.calendar_grid_mode)
    Box(
        modifier
            .fillMaxSize()
            .background(colors.canvas)
            .safeDrawingPadding()
            .onSizeChanged { viewportWidthPx = it.width },
        contentAlignment = Alignment.TopCenter,
    ) {
        LaunchedEffect(pendingAnchor, showList) {
            val anchor = pendingAnchor ?: return@LaunchedEffect
            list.scrollToItem(anchor.monthIndex)
            pendingAnchor = null
            pendingDay =
                anchor.day?.let { date ->
                    CalendarDayReveal(date) { if (pendingDay === it) pendingDay = null }
                }
        }
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.calendar_title),
                    Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                    style = KladdeTheme.typography.rowTitle,
                    color = colors.mainText,
                )
                val close = stringResource(R.string.action_close)
                IconButton(onClose, Modifier.size(48.dp).semantics { contentDescription = close }) {
                    DesignGlyph(DesignIcon.Close, size = 19.dp, color = colors.secondaryText)
                }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                KladdeSecondaryButton(
                    stringResource(R.string.calendar_year, numbers.format(displayYear)),
                    { editingYear = true },
                )
                CalendarToolbarAction(stringResource(R.string.label_today), {
                    pendingAnchor = null
                    pendingDay = null
                    cursor.showYear(today.year, today)
                    cursor.select(today)
                    scope.launch { list.scrollToItem(0) }
                })
                CalendarToolbarAction(
                    stringResource(if (showList) R.string.calendar_show_grid else R.string.calendar_show_list),
                    {
                        pendingAnchor =
                            calendarModeAnchor(
                                months,
                                list.layoutInfo.visibleItemsInfo
                                    .firstOrNull()
                                    ?.key,
                                cursor.selected,
                            )
                        pendingDay = null
                        cursor.toggleMode()
                    },
                    modifier = Modifier.semantics { stateDescription = currentMode },
                    enabled = !lockedToList,
                )
                val filterLabel =
                    when {
                        filters == null -> stringResource(R.string.calendar_filters_unavailable)
                        filters.activeCount == 0 -> stringResource(R.string.calendar_filters)
                        else -> stringResource(R.string.calendar_active_filters, numbers.format(filters.activeCount))
                    }
                CalendarToolbarAction(
                    filterLabel,
                    { filters?.onOpen?.invoke() },
                    enabled = filters != null,
                    active = (filters?.activeCount ?: 0) > 0,
                )
            }
            if (lockedToList) {
                Text(
                    stringResource(R.string.calendar_larger_text_list),
                    Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                )
            } else if (!showList) {
                Text(
                    stringResource(R.string.calendar_ring_legend),
                    Modifier.padding(horizontal = 16.dp, vertical = 5.dp),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                )
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 24.dp),
            ) {
                items(months, key = YearMonth::toString, contentType = { "month" }) { month ->
                    val reveal = pendingDay?.takeIf { YearMonth.from(it.day) == month }
                    val monthSelected = cursor.selected?.takeIf { YearMonth.from(it) == month }
                    val preloaded =
                        when (val loaded = yearLoad) {
                            null -> null
                            YearLoad.Waiting -> MonthLoad.Waiting
                            YearLoad.Failed -> MonthLoad.Failed
                            is YearLoad.Ready -> MonthLoad.Ready(loaded.months[month] ?: CalendarMonth(month, emptyMap()))
                        }
                    CalendarMonthView(
                        month = month,
                        moods = moods,
                        filters = filters,
                        today = today,
                        selectedDay = monthSelected,
                        showList = showList,
                        reveal = reveal,
                        preloaded = preloaded,
                        onRetryPreloaded = if (useYearQuery) ({ yearRevision++ }) else null,
                    ) { day ->
                        pendingAnchor = null
                        pendingDay = null
                        cursor.select(day)
                        onOpenDay(day)
                    }
                }
            }
        }
    }

    if (editingYear) {
        CalendarYearDialog(displayYear, today.year, { editingYear = false }) { chosen ->
            pendingAnchor = null
            pendingDay = null
            cursor.showYear(chosen, today)
            editingYear = false
            scope.launch { list.scrollToItem(0) }
        }
    }
}

@Composable
private fun CalendarToolbarAction(
    label: String,
    select: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
) {
    val colors = KladdeTheme.colors
    TextButton(select, modifier.heightIn(min = 48.dp), enabled = enabled) {
        Text(
            label,
            style = KladdeTheme.typography.chip,
            color =
                if (active) {
                    colors.accentInk
                } else if (enabled) {
                    colors.mainText
                } else {
                    colors.secondaryText
                },
        )
    }
}

@Composable
private fun CalendarYearDialog(
    year: Int,
    latest: Int,
    onClose: () -> Unit,
    onYear: (Int) -> Unit,
) {
    var input by remember(year) { mutableStateOf(year.toString()) }
    val chosen = input.mapNotNull { it.digitToIntOrNull() }.joinToString("").toIntOrNull()
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.calendar_pick_year)) },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { if (it.length <= 4 && it.all { c -> c.digitToIntOrNull() != null }) input = it },
                label = { Text(stringResource(R.string.calendar_year_field)) },
                supportingText = { Text(stringResource(R.string.calendar_year_range, latest)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
            )
        },
        confirmButton = {
            KladdeSecondaryButton(
                stringResource(R.string.action_done),
                { chosen?.let(onYear) },
                enabled = chosen != null && chosen in 1..latest,
            )
        },
        dismissButton = { KladdeSecondaryButton(stringResource(R.string.action_cancel), onClose) },
    )
}
