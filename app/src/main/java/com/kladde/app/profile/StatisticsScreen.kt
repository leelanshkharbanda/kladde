package com.kladde.app.profile

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.moodLabelRes
import com.kladde.app.search.SearchFilters
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal class StatisticsPosition {
    var month by mutableStateOf<YearMonth?>(null)
    val scroll = LazyListState()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatisticsScreen(
    month: YearMonth,
    result: Result<ProfileMonth>?,
    position: StatisticsPosition,
    onMonth: (YearMonth) -> Unit,
    onDay: (LocalDate) -> Unit,
    onGroup: (SearchFilters) -> Unit,
    onOpenMap: ((YearMonth) -> Unit)? = null,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val monthLabel = remember(locale) { DateTimeFormatter.ofPattern("LLLL uuuu", locale) }
    val dayLabel = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val previous = month.minusMonths(1)
    val next = month.plusMonths(1)
    val data = result?.getOrNull()?.takeIf { it.month == month }
    Column(Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding()) {
        SheetHeader(stringResource(R.string.profile_statistics), onBack, closeLabel = stringResource(R.string.action_back))
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            state = position.scroll,
            contentPadding = PaddingValues(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item("month") {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingIconButton(
                        { onMonth(previous) },
                        stringResource(R.string.profile_stats_previous),
                        enabled = previous.year >= 1,
                    ) { DesignGlyph(DesignIcon.Back) }
                    BasicText(
                        monthLabel.format(month),
                        Modifier.weight(1f).semantics { heading() },
                        KladdeTheme.typography.section.copy(color = colors.mainText, textAlign = TextAlign.Center),
                    )
                    FloatingIconButton(
                        { onMonth(next) },
                        stringResource(R.string.profile_stats_next),
                        enabled = next.year <= 9999,
                    ) { DesignGlyph(DesignIcon.Chevron) }
                }
            }
            if (data == null) {
                item("load") {
                    if (result?.isFailure == true) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatsMessage(R.string.profile_activity_unavailable)
                            KladdeSecondaryButton(stringResource(R.string.action_retry), onRetry)
                        }
                    } else {
                        CircularProgressIndicator(Modifier.padding(8.dp))
                    }
                }
            } else {
                item("summary") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MetadataPill(pluralStringResource(R.plurals.profile_activity_posts, data.postCount, data.postCount))
                        MetadataPill(pluralStringResource(R.plurals.profile_activity_days, data.activeDays, data.activeDays))
                        onOpenMap?.let { open ->
                            MetadataPill(
                                label = stringResource(R.string.day_map),
                                onClick = { open(month) },
                            )
                        }
                    }
                }
                item("frequency") {
                    StatsSection(R.string.profile_stats_frequency)
                    if (data.active.isEmpty()) {
                        StatsMessage(R.string.profile_stats_empty_month)
                    } else {
                        ProfileFrequencyGraph(data.graph(), onDay)
                        StatsMessage(R.string.profile_stats_day_summary)
                    }
                }
                items(data.active, key = { "day-${it.day}" }) { day ->
                    StatsResultRow(dayLabel.format(day.day), day.postCount) { onDay(day.day) }
                }
                item("mood-title") {
                    StatsSection(R.string.profile_stats_mood)
                    if (data.moods.isEmpty()) StatsMessage(R.string.profile_stats_no_moods)
                }
                items(data.moods, key = { "mood-${it.rating}" }) { mood ->
                    StatsResultRow(stringResource(moodLabelRes(mood.rating)), mood.postCount) {
                        onGroup(SearchFilters(moods = setOf(mood.rating)))
                    }
                }
                item("people-title") {
                    StatsSection(R.string.people_title)
                    if (data.people.isEmpty()) StatsMessage(R.string.profile_stats_no_people)
                }
                items(data.people, key = { "person-${it.personId}" }) { person ->
                    StatsResultRow(person.displayName?.takeIf(String::isNotBlank) ?: "@${person.handle}", person.postCount) {
                        onGroup(SearchFilters(personIds = setOf(person.personId)))
                    }
                }
                item("tag-title") {
                    StatsSection(R.string.album_tags_library)
                    if (data.tags.isEmpty()) StatsMessage(R.string.profile_stats_no_tags)
                }
                items(data.tags, key = { "tag-${it.tagId}" }) { tag ->
                    StatsResultRow(listOfNotNull(tag.emoji, tag.name).joinToString(" "), tag.postCount) {
                        onGroup(SearchFilters(tagIds = setOf(tag.tagId)))
                    }
                }
            }
        }
    }
}

@Composable
internal fun ProfileFrequencyGraph(
    values: List<ProfileDayCount>,
    onDay: (LocalDate) -> Unit,
) {
    if (values.isEmpty() || values.none { it.postCount > 0 }) return
    val colors = KladdeTheme.colors
    val maxCount = values.maxOf(ProfileDayCount::postCount)
    Canvas(
        Modifier
            .fillMaxWidth()
            .height(96.dp)
            .pointerInput(values, onDay) {
                detectTapGestures { tap ->
                    val index = (tap.x * values.size / size.width.coerceAtLeast(1)).toInt().coerceIn(values.indices)
                    values[index].takeIf { it.postCount > 0 }?.let { onDay(it.day) }
                }
            }.clearAndSetSemantics {},
    ) {
        val pad = 7.dp.toPx()
        val step = size.width / values.size
        val graph = Path()
        val points =
            values.mapIndexed { index, day ->
                Offset(step * (index + .5f), size.height - pad - (size.height - 2 * pad) * day.postCount / maxCount)
            }
        points.forEachIndexed { index, point ->
            if (index == 0) graph.moveTo(point.x, point.y) else graph.lineTo(point.x, point.y)
        }
        drawPath(graph, colors.accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        points.forEachIndexed { index, point ->
            if (values[index].postCount > 0) {
                drawCircle(colors.accent, 3.5.dp.toPx(), point)
                drawCircle(colors.canvas, 1.8.dp.toPx(), point)
            }
        }
    }
}

@Composable
private fun StatsSection(label: Int) {
    KladdeHairline(Modifier.padding(top = 9.dp, bottom = 6.dp))
    BasicText(
        stringResource(label),
        Modifier.semantics { heading() },
        KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
    )
}

@Composable
private fun StatsMessage(label: Int) {
    BasicText(stringResource(label), style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText))
}

@Composable
private fun StatsResultRow(
    label: String,
    count: Int,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(label, Modifier.weight(1f), KladdeTheme.typography.rowTitle.copy(color = colors.mainText))
        BasicText(
            pluralStringResource(R.plurals.profile_activity_posts, count, count),
            style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
        )
        DesignGlyph(DesignIcon.Chevron, size = 15.dp, color = colors.secondaryText)
    }
}
