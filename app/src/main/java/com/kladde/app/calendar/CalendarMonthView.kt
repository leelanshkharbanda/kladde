package com.kladde.app.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.MoodPeriod
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MoodRing
import com.kladde.app.design.moodLabelRes
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.MoodRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.text.NumberFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale

private val CalendarWeekdayHeight = 27.dp
private val CalendarDayHeight = 48.dp

internal sealed interface MonthLoad {
    data object Waiting : MonthLoad

    data object Failed : MonthLoad

    data class Ready(
        val calendar: CalendarMonth,
    ) : MonthLoad
}

@Immutable
private data class CalendarMonthLabels(
    val moodNone: String,
    val moodNames: List<String>,
    val todayLabel: String,
    val todaySelected: String,
    val daySelected: String,
    val openLabel: String,
) {
    fun moodName(score: Int?): String = if (score != null && score in 1..5) moodNames[score - 1] else moodNone
}

@Composable
private fun rememberCalendarLabels(): CalendarMonthLabels {
    val moodNone = stringResource(moodLabelRes(null))
    val m1 = stringResource(moodLabelRes(1))
    val m2 = stringResource(moodLabelRes(2))
    val m3 = stringResource(moodLabelRes(3))
    val m4 = stringResource(moodLabelRes(4))
    val m5 = stringResource(moodLabelRes(5))
    val todayLabel = stringResource(R.string.label_today)
    val todaySelected = stringResource(R.string.calendar_today_selected)
    val daySelected = stringResource(R.string.calendar_day_selected)
    val openLabel = stringResource(R.string.calendar_open_day)
    return remember(moodNone, m1, m2, m3, m4, m5, todayLabel, todaySelected, daySelected, openLabel) {
        CalendarMonthLabels(moodNone, listOf(m1, m2, m3, m4, m5), todayLabel, todaySelected, daySelected, openLabel)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CalendarMonthView(
    month: YearMonth,
    moods: MoodRepository,
    filters: CalendarFilterProjection?,
    today: LocalDate,
    selectedDay: LocalDate?,
    showList: Boolean,
    reveal: CalendarDayReveal?,
    preloaded: MonthLoad? = null,
    onRetryPreloaded: (() -> Unit)? = null,
    onDay: (LocalDate) -> Unit,
) {
    var revision by remember { mutableIntStateOf(0) }
    val result: MonthLoad =
        if (preloaded != null) {
            preloaded
        } else {
            val source =
                remember(month, moods, filters, revision) {
                    val dates = filters?.observeMonth?.invoke(month) ?: moods.observeRange(month.atDay(1), month.atEndOfMonth())
                    dates
                        .map<Map<LocalDate, DailyMood>, MonthLoad> { MonthLoad.Ready(CalendarMonth(month, it)) }
                        .catch { emit(MonthLoad.Failed) }
                }
            key(source) { source.collectAsState(initial = MonthLoad.Waiting).value }
        }
    val locale = LocalConfiguration.current.locales[0]
    val colors = KladdeTheme.colors
    val grid =
        if (showList) {
            null
        } else {
            remember(month, locale) {
                monthGrid(month, WeekFields.of(locale).firstDayOfWeek)
            }
        }
    val name = month.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
    val readyCount = (result as? MonthLoad.Ready)?.calendar?.postCount
    val headingModifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 5.dp)
    Column(Modifier.fillMaxWidth().padding(top = 17.dp, bottom = 14.dp)) {
        if (grid == null) {
            FlowRow(
                headingModifier,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    name,
                    Modifier.semantics { heading() },
                    KladdeTheme.typography.section.copy(color = colors.mainText),
                )
                if (readyCount != null) {
                    Text(
                        postCount(readyCount),
                        style = KladdeTheme.typography.secondary,
                        color = colors.secondaryText,
                    )
                }
            }
        } else {
            // Grid headers stay one line as the real count arrives. List mode can still wrap.
            Row(
                headingModifier,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    name,
                    Modifier.semantics { heading() },
                    KladdeTheme.typography.section.copy(color = colors.mainText),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (readyCount != null) {
                    Text(
                        postCount(readyCount),
                        Modifier.weight(1f, fill = false),
                        style = KladdeTheme.typography.secondary,
                        color = colors.secondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val fullDateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale) }
        val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale).apply { isGroupingUsed = false } }
        val labels = rememberCalendarLabels()
        when (val current = result) {
            MonthLoad.Waiting -> {
                if (grid == null) {
                    Text(
                        stringResource(R.string.calendar_loading),
                        Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                        color = colors.secondaryText,
                        style = KladdeTheme.typography.secondary,
                    )
                } else {
                    Box(Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Spacer(Modifier.height(CalendarWeekdayHeight))
                            repeat(grid.weeks.size) { Spacer(Modifier.height(CalendarDayHeight)) }
                        }
                        Text(
                            stringResource(R.string.calendar_loading),
                            Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                            color = colors.secondaryText,
                            style = KladdeTheme.typography.secondary,
                        )
                    }
                }
            }

            MonthLoad.Failed -> {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                    Text(stringResource(R.string.calendar_not_loaded), color = colors.secondaryText)
                    KladdeSecondaryButton(stringResource(R.string.action_retry), { onRetryPreloaded?.invoke() ?: revision++ })
                }
            }

            is MonthLoad.Ready -> {
                if (grid == null) {
                    for (day in month.lengthOfMonth() downTo 1) {
                        val date = month.atDay(day)
                        CalendarDay(
                            date,
                            current.calendar,
                            today,
                            selectedDay,
                            fullDateFormatter,
                            numbers,
                            labels,
                            list = true,
                            onDay = onDay,
                            modifier = calendarRevealModifier(date, reveal),
                        )
                    }
                } else {
                    Row(Modifier.fillMaxWidth()) {
                        grid.weekdays.forEach { weekday ->
                            val fullName = weekday.getDisplayName(TextStyle.FULL, locale)
                            Box(Modifier.weight(1f).height(CalendarWeekdayHeight), contentAlignment = Alignment.Center) {
                                BasicText(
                                    weekday.getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                                    Modifier.clearAndSetSemantics { contentDescription = fullName },
                                    style = KladdeTheme.typography.chip.copy(color = colors.secondaryText),
                                )
                            }
                        }
                    }
                    grid.weeks.forEach { week ->
                        Row(Modifier.fillMaxWidth()) {
                            week.forEach { date ->
                                if (date == null) {
                                    Spacer(Modifier.weight(1f).height(CalendarDayHeight))
                                } else {
                                    CalendarDay(
                                        date,
                                        current.calendar,
                                        today,
                                        selectedDay,
                                        fullDateFormatter,
                                        numbers,
                                        labels,
                                        list = false,
                                        onDay = onDay,
                                        modifier = Modifier.weight(1f).height(CalendarDayHeight).then(calendarRevealModifier(date, reveal)),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun calendarRevealModifier(
    date: LocalDate,
    reveal: CalendarDayReveal?,
): Modifier {
    if (reveal == null || reveal.day != date) return Modifier
    val requester = remember(reveal) { BringIntoViewRequester() }
    val placed = remember(reveal) { CompletableDeferred<Unit>() }
    LaunchedEffect(reveal) {
        placed.await()
        requester.bringIntoView()
        reveal.complete(reveal)
    }
    return Modifier.bringIntoViewRequester(requester).onGloballyPositioned { placed.complete(Unit) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CalendarDay(
    date: LocalDate,
    calendar: CalendarMonth,
    today: LocalDate,
    selectedDay: LocalDate?,
    fullDateFormatter: DateTimeFormatter,
    numbers: NumberFormat,
    labels: CalendarMonthLabels,
    list: Boolean,
    onDay: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val day = calendar[date]
    val count = day?.postCount ?: 0
    val isToday = date == today
    val chosen = date == selectedDay
    val enabled = !date.isAfter(today) || count > 0
    val namedDate = remember(date, fullDateFormatter) { date.format(fullDateFormatter) }
    val morning = day?.periods?.get(MoodPeriod.MORNING)?.score
    val midday = day?.periods?.get(MoodPeriod.MIDDAY)?.score
    val evening = day?.periods?.get(MoodPeriod.EVENING)?.score
    val morningName = labels.moodName(morning)
    val middayName = labels.moodName(midday)
    val eveningName = labels.moodName(evening)
    val countText = postCount(count)
    val spokenDay = stringResource(R.string.calendar_day_summary, namedDate, countText, morningName, middayName, eveningName)
    val todayLabel = labels.todayLabel
    val spokenState =
        when {
            isToday && chosen -> labels.todaySelected
            isToday -> todayLabel
            chosen -> labels.daySelected
            else -> null
        }
    val openLabel = labels.openLabel
    val press =
        modifier
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = openLabel) { onDay(date) }
            .clearAndSetSemantics {
                contentDescription = spokenDay
                role = Role.Button
                selected = chosen
                if (spokenState != null) stateDescription = spokenState
                if (enabled) {
                    onClick(label = openLabel) {
                        onDay(date)
                        true
                    }
                } else {
                    disabled()
                }
            }
    val ink = if (enabled) colors.mainText else colors.secondaryText.copy(alpha = .57f)
    if (list) {
        Column(
            press
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .then(if (chosen) Modifier.background(colors.chipBackground) else Modifier)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            Text(
                namedDate,
                style = type.rowTitle.copy(fontWeight = if (isToday || chosen) FontWeight.SemiBold else FontWeight.Normal),
                color = ink,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(countText, style = type.secondary, color = colors.secondaryText)
                if (isToday) Text(todayLabel, style = type.secondary, color = colors.accent)
                if (count > 0) {
                    Text(stringResource(R.string.calendar_morning, morningName), style = type.secondary, color = colors.secondaryText)
                    Text(stringResource(R.string.calendar_midday, middayName), style = type.secondary, color = colors.secondaryText)
                    Text(stringResource(R.string.calendar_evening, eveningName), style = type.secondary, color = colors.secondaryText)
                }
            }
            HorizontalDivider(Modifier.padding(top = 8.dp), thickness = .5.dp, color = colors.hairline)
        }
    } else {
        Box(press, contentAlignment = Alignment.Center) {
            if (chosen) {
                Box(
                    Modifier
                        .size(46.dp)
                        .background(colors.chipBackground, CircleShape)
                        .border(1.dp, colors.accent, CircleShape),
                )
            }
            if (morning != null || midday != null || evening != null) {
                MoodRing(morning, midday, evening, size = 40.dp, strokeWidth = 2.dp, isToday = isToday)
            } else {
                if (isToday) {
                    Box(Modifier.size(38.dp).border(1.dp, colors.secondaryText, CircleShape))
                    Box(Modifier.size(31.dp).border(.5.dp, colors.hairline, CircleShape))
                }
                if (count > 0) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 7.dp)
                            .size(4.dp)
                            .background(colors.accent, CircleShape),
                    )
                }
            }
            val dayLabel = remember(date.dayOfMonth, numbers) { numbers.format(date.dayOfMonth) }
            BasicText(
                dayLabel,
                style =
                    type.chip.copy(
                        color = ink,
                        fontWeight = if (isToday || chosen) FontWeight.Bold else FontWeight.Medium,
                    ),
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun postCount(count: Int) = pluralStringResource(R.plurals.feed_entries_count, count, count)
