package com.kladde.app.tags

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.tagging.TagOption
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields

@Composable
internal fun TagAlbumHero(tag: TagOption) {
    val colors = KladdeTheme.colors
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier.matchParentSize().clearAndSetSemantics {}.drawWithCache {
                val center = Offset(size.width * .54f, size.height * .28f)
                val washBrush =
                    Brush.radialGradient(
                        listOf(colors.wash, colors.wash.copy(alpha = .48f), Color.Transparent),
                        center,
                        radius = size.width * .56f,
                    )
                val dashColor = colors.accent.copy(alpha = if (colors.isDark) .27f else .22f)
                val dashEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()))
                val dashStroke = 1.dp.toPx()
                val dashY = size.height * .67f
                onDrawBehind {
                    drawRect(washBrush)
                    drawLine(
                        dashColor,
                        Offset(size.width * .16f, dashY),
                        Offset(size.width * .26f, dashY),
                        strokeWidth = dashStroke,
                        pathEffect = dashEffect,
                    )
                }
            },
        )
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TagBadge(tag.emoji, 96.dp)
            BasicText(
                tag.name,
                Modifier.semantics { heading() },
                style = KladdeTheme.typography.hero.copy(color = colors.mainText, textAlign = TextAlign.Center),
            )
        }
    }
}

@Composable
internal fun TagBadge(
    emoji: String?,
    diameter: Dp,
) {
    val colors = KladdeTheme.colors
    val large = diameter >= 48.dp
    Box(
        Modifier
            .size(diameter)
            .background(if (large) colors.raisedPanel else colors.wash, CircleShape)
            .border(1.dp, colors.hairline, CircleShape)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (emoji != null) {
            BasicText(emoji, style = TextStyle(fontSize = if (large) 42.sp else 16.sp), maxLines = 1)
        } else {
            val accent = colors.accent
            Box(
                Modifier.size(diameter * .52f).drawWithCache {
                    val unit = size.minDimension
                    val outline =
                        Path().apply {
                            moveTo(unit * .10f, unit * .48f)
                            lineTo(unit * .52f, unit * .10f)
                            lineTo(unit * .90f, unit * .10f)
                            lineTo(unit * .90f, unit * .49f)
                            lineTo(unit * .49f, unit * .89f)
                            close()
                        }
                    val stroke = Stroke(unit * .085f, join = StrokeJoin.Round)
                    val dotRadius = unit * .062f
                    val dotCenter = Offset(unit * .70f, unit * .30f)
                    onDrawBehind {
                        drawPath(outline, accent, style = stroke)
                        drawCircle(accent, dotRadius, dotCenter)
                    }
                },
            )
        }
    }
}

@Composable
internal fun TagActivityStrip(
    month: YearMonth,
    range: TagActivityRange,
    activeDays: List<TagActivityDay>,
    selected: LocalDate?,
    focus: FocusRequester,
    onMonth: (YearMonth) -> Unit,
    onChooseDay: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val config = LocalConfiguration.current
    val locale = config.locales[0]
    val monthLabel = remember(locale) { DateTimeFormatter.ofPattern("LLL uuuu", locale) }
    val shortMonth = remember(locale) { DateTimeFormatter.ofPattern("LLL", locale) }
    val firstDay = remember(locale) { WeekFields.of(locale).firstDayOfWeek }
    val weeks = remember(range, firstDay) { tagActivityWeeks(range, firstDay) }
    val usedDays = remember(activeDays) { activeDays.mapTo(hashSetOf(), TagActivityDay::date) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        KladdeHairline()
        TagText(
            stringResource(R.string.album_tags_activity),
            Modifier.semantics { heading() },
            KladdeTheme.typography.section,
        )
        TagText(
            stringResource(
                R.string.album_tags_period,
                monthLabel.format(YearMonth.from(range.start)),
                monthLabel.format(YearMonth.from(range.endExclusive.minusDays(1))),
            ),
            Modifier.tagAnnouncement(),
            style = KladdeTheme.typography.secondary,
            muted = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FloatingIconButton({ onMonth(month.minusMonths(1)) }, stringResource(R.string.album_tags_prev_month)) {
                DesignGlyph(DesignIcon.Back)
            }
            FloatingIconButton({ onMonth(month.plusMonths(1)) }, stringResource(R.string.album_tags_next_month)) {
                DesignGlyph(DesignIcon.Chevron)
            }
        }
        val maxRows = remember(weeks) { weeks.maxOfOrNull { it.size } ?: 7 }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(top = 3.dp, bottom = 2.dp)
                .height((maxRows * 12 + (maxRows - 1).coerceAtLeast(0) * 4).dp)
                .clearAndSetSemantics {}
                .drawWithCache {
                    val cell = 12.dp.toPx()
                    val gap = 4.dp.toPx()
                    val corner = CornerRadius(3.dp.toPx())
                    val borderStroke = Stroke(1.dp.toPx())
                    val colWidth = if (weeks.isEmpty()) 0f else size.width / weeks.size
                    val glyphUnit = 8.dp.toPx()
                    val glyphInset = (cell - glyphUnit) * 0.5f
                    val glyphPath =
                        Path().apply {
                            moveTo(glyphUnit * .10f, glyphUnit * .48f)
                            lineTo(glyphUnit * .52f, glyphUnit * .10f)
                            lineTo(glyphUnit * .90f, glyphUnit * .10f)
                            lineTo(glyphUnit * .90f, glyphUnit * .49f)
                            lineTo(glyphUnit * .49f, glyphUnit * .89f)
                            close()
                        }
                    val glyphStroke = Stroke(glyphUnit * .085f, join = StrokeJoin.Round, cap = StrokeCap.Round)
                    val glyphDotRadius = glyphUnit * .062f
                    val glyphDotCenter = Offset(glyphUnit * .70f, glyphUnit * .30f)
                    val cellSize = Size(cell, cell)
                    onDrawBehind {
                        if (weeks.isEmpty()) return@onDrawBehind
                        weeks.forEachIndexed { col, week ->
                            val x = col * colWidth + (colWidth - cell) * 0.5f
                            week.forEachIndexed { row, day ->
                                if (day == null) return@forEachIndexed
                                val y = row * (cell + gap)
                                val topLeft = Offset(x, y)
                                val active = day in usedDays
                                val picked = day == selected
                                drawRoundRect(
                                    if (active) colors.wash else colors.chipBackground,
                                    topLeft = topLeft,
                                    size = cellSize,
                                    cornerRadius = corner,
                                )
                                if (picked) {
                                    drawRoundRect(
                                        colors.accent,
                                        topLeft = topLeft,
                                        size = cellSize,
                                        cornerRadius = corner,
                                        style = borderStroke,
                                    )
                                }
                                if (active) {
                                    withTransform({ translate(x + glyphInset, y + glyphInset) }) {
                                        drawPath(glyphPath, colors.accent, style = glyphStroke)
                                        drawCircle(colors.accent, glyphDotRadius, glyphDotCenter)
                                    }
                                }
                            }
                        }
                    }
                },
        )
        if (config.fontScale < 1.5f) {
            FlowRow(
                Modifier.fillMaxWidth().clearAndSetSemantics {},
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                repeat(3) { index ->
                    TagText(shortMonth.format(month.minusMonths(2L - index)), style = KladdeTheme.typography.chip, muted = true)
                }
            }
        }
        TagText(
            pluralStringResource(R.plurals.album_tags_days, activeDays.size, activeDays.size),
            style = KladdeTheme.typography.secondary,
            muted = true,
        )
        if (activeDays.isNotEmpty()) {
            KladdeSecondaryButton(
                stringResource(R.string.album_tags_choose_day),
                onChooseDay,
                Modifier.focusRequester(focus),
            )
        }
    }
}

@Composable
internal fun TagDatePicker(
    days: List<TagActivityDay>,
    selected: LocalDate?,
    format: DateTimeFormatter,
    onSelect: (LocalDate?) -> Unit,
    onClose: () -> Unit,
) {
    TagDialog(stringResource(R.string.album_tags_choose_day), onClose) {
        LazyColumn(Modifier.fillMaxWidth().sizeIn(maxHeight = 280.dp).selectableGroup()) {
            item { TagDateRow(stringResource(R.string.album_tags_all_posts), null, selected == null) { onSelect(null) } }
            items(days, key = { it.date }) { day ->
                TagDateRow(format.format(day.date), day.postCount, selected == day.date) { onSelect(day.date) }
            }
        }
        KladdeSecondaryButton(stringResource(R.string.album_tags_cancel), onClose)
    }
}

@Composable
private fun TagDateRow(
    label: String,
    count: Int?,
    selected: Boolean,
    onSelect: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .background(if (selected) KladdeTheme.colors.wash else Color.Transparent, RoundedCornerShape(12.dp))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        TagText(label, style = KladdeTheme.typography.rowTitle)
        count?.let { TagText(tagPostCount(it), style = KladdeTheme.typography.secondary, muted = true) }
    }
}
