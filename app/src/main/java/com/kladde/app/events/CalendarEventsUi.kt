package com.kladde.app.events

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile

/**
 * Counter pill for calendar occurrences matching the UI-21 day overview chips.
 */
@Composable
internal fun CalendarEventCountChip(
    count: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = KladdeTheme.colors
    val label = pluralStringResource(R.plurals.calendar_event_count, count, count)
    val base =
        modifier
            .clip(RoundedCornerShape(999.dp))
            .background(colors.pillEventsBg)
            .let { m ->
                if (onClick != null) {
                    m
                        .heightIn(min = KladdeSpacing.minTouchTarget)
                        .clickable(role = Role.Button, onClick = onClick)
                } else {
                    m
                }
            }.padding(horizontal = 12.dp, vertical = 6.dp)
            .semantics(mergeDescendants = true) { contentDescription = label }

    Row(
        modifier = base,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DesignGlyph(DesignIcon.Calendar, 14.dp, colors.pillEventsFg)
        BasicText(
            text = label,
            style =
                KladdeTheme.typography.chip.copy(
                    color = colors.pillEventsFg,
                    fontFeatureSettings = "tnum",
                ),
        )
    }
}

/**
 * Read-only calendar occurrence row for a single day.
 * Never persists or exposes event titles outside the live session.
 */
@Composable
internal fun CalendarEventRow(
    occurrence: CalendarOccurrence,
    window: CalendarDayWindow,
    is24Hour: Boolean,
    onOpen: (CalendarOccurrenceId) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    val tactile = LocalTactile.current
    val haptic = LocalHapticFeedback.current
    val allDayLabel = stringResource(R.string.calendar_event_all_day)
    val timeLabel = formatOccurrenceTime(occurrence.time, window, is24Hour, allDayLabel)
    val title =
        occurrence.title?.takeIf(String::isNotBlank)
            ?: stringResource(R.string.calendar_event_untitled)
    val openHint = stringResource(R.string.calendar_event_open_readonly)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .clickable(role = Role.Button, onClickLabel = openHint) {
                    if (tactile) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onOpen(occurrence.id)
                }.padding(vertical = 10.dp)
                .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DesignGlyph(DesignIcon.Calendar, 20.dp, colors.accentInk)
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = title,
                style =
                    KladdeTheme.typography.rowTitle.copy(
                        color = colors.mainText,
                        fontWeight = FontWeight.Medium,
                    ),
            )
            BasicText(
                text = timeLabel,
                style =
                    KladdeTheme.typography.secondary.copy(
                        color = colors.secondaryText,
                        fontFeatureSettings = "tnum",
                    ),
            )
        }
    }
}

/**
 * Renders calendar occurrences or the isolated source state.
 * When disabled, emits nothing so journal posts remain visible without stale event rows.
 */
@Composable
internal fun CalendarEventsSection(
    result: CalendarResult<List<CalendarOccurrence>>,
    window: CalendarDayWindow,
    is24Hour: Boolean,
    onOpen: (CalendarOccurrenceId) -> Unit,
    onRetry: () -> Unit,
    onManageAccess: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = KladdeTheme.colors
    when (result) {
        CalendarResult.Disabled, CalendarResult.Requesting -> {
            Unit
        }

        CalendarResult.Revoked -> {
            Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = stringResource(R.string.calendar_events_revoked),
                    style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                )
                KladdeSecondaryButton(
                    label = stringResource(R.string.calendar_events_manage_access),
                    onClick = onManageAccess,
                )
            }
        }

        CalendarResult.Unavailable -> {
            Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                BasicText(
                    text = stringResource(R.string.calendar_events_unavailable),
                    style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
                )
                KladdeSecondaryButton(
                    label = stringResource(R.string.calendar_events_retry),
                    onClick = onRetry,
                )
            }
        }

        is CalendarResult.Available -> {
            if (result.value.isEmpty()) return
            Column(modifier = modifier.fillMaxWidth()) {
                result.value.forEachIndexed { index, occurrence ->
                    CalendarEventRow(
                        occurrence = occurrence,
                        window = window,
                        is24Hour = is24Hour,
                        onOpen = onOpen,
                    )
                    if (index < result.value.lastIndex) KladdeHairline()
                }
            }
        }
    }
}
