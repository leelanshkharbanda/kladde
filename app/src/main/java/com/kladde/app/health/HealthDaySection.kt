package com.kladde.app.health

import android.health.connect.datatypes.ExerciseSessionType
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceRow
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import java.text.NumberFormat
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private sealed interface HealthTimelineEntry {
    val sortInstant: Instant

    data class Wake(
        val summary: SleepSummary,
    ) : HealthTimelineEntry {
        override val sortInstant: Instant get() = summary.wakeTime
    }

    data class Workout(
        val record: WorkoutRecord,
    ) : HealthTimelineEntry {
        override val sortInstant: Instant get() = record.time.start
    }
}

@Composable
internal fun HealthDaySection(
    snapshot: HealthDaySnapshot,
    zone: ZoneId,
    use24Hours: Boolean? = null,
    onOpenHealthSettings: ((JournalSource) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HealthSummaryChips(snapshot)
        HealthTimelineRows(snapshot, zone, use24Hours)
        HealthAvailabilityNotices(snapshot, onOpenHealthSettings)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HealthSummaryChips(
    snapshot: HealthDaySnapshot,
    modifier: Modifier = Modifier,
) {
    val steps = (snapshot.steps as? HealthResult.Ready)?.value as? HealthValue.Steps
    val workouts =
        ((snapshot.workouts as? HealthResult.Ready)?.value as? HealthValue.Workouts)
            ?.sessions
            ?.takeIf { it.isNotEmpty() }
    if (steps == null && workouts == null) return

    val colors = KladdeTheme.colors
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (steps != null) {
            val formatted = NumberFormat.getIntegerInstance(locale).format(steps.count)
            HealthStatChip(
                text =
                    pluralStringResource(
                        R.plurals.health_steps_chip,
                        steps.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
                        formatted,
                    ),
                background = colors.pillStepsBg,
                foreground = colors.pillStepsFg,
            )
        }
        if (workouts != null) {
            HealthStatChip(
                text = pluralStringResource(R.plurals.health_workouts_chip, workouts.size, workouts.size),
                background = colors.pillWorkoutBg,
                foreground = colors.pillWorkoutFg,
            )
        }
    }
}

@Composable
private fun HealthStatChip(
    text: String,
    background: Color,
    foreground: Color,
) {
    Box(
        modifier =
            Modifier
                .background(background, RoundedCornerShape(999.dp))
                .padding(horizontal = 12.dp, vertical = 6.dp)
                .semantics(mergeDescendants = true) {},
    ) {
        BasicText(
            text = text,
            style = KladdeTheme.typography.chip.copy(color = foreground),
        )
    }
}

@Composable
internal fun HealthTimelineRows(
    snapshot: HealthDaySnapshot,
    zone: ZoneId,
    use24Hours: Boolean? = null,
    modifier: Modifier = Modifier,
) {
    val sleepRows =
        ((snapshot.sleep as? HealthResult.Ready)?.value as? HealthValue.Sleep)
            ?.sessions
            .orEmpty()
            .map(HealthTimelineEntry::Wake)
    val workoutRows =
        ((snapshot.workouts as? HealthResult.Ready)?.value as? HealthValue.Workouts)
            ?.sessions
            .orEmpty()
            .map(HealthTimelineEntry::Workout)
    val entries = (sleepRows + workoutRows).sortedBy { it.sortInstant }
    if (entries.isEmpty()) return

    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val use24 = use24Hours ?: DateFormat.is24HourFormat(context)
    val timeFormatter = DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm a", locale)

    Column(modifier = modifier.fillMaxWidth()) {
        entries.forEachIndexed { index, entry ->
            when (entry) {
                is HealthTimelineEntry.Wake -> SleepTimelineRow(entry.summary, zone, timeFormatter)
                is HealthTimelineEntry.Workout -> WorkoutTimelineRow(entry.record, zone, timeFormatter)
            }
            if (index < entries.lastIndex) {
                KladdeHairline()
            }
        }
    }
}

@Composable
internal fun DayHealthRow(
    row: DaySourceRow,
    snapshot: HealthDaySnapshot,
    zone: ZoneId,
    use24Hours: Boolean? = null,
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val use24 = use24Hours ?: DateFormat.is24HourFormat(context)
    val timeFormatter = DateTimeFormatter.ofPattern(if (use24) "HH:mm" else "h:mm a", locale)
    when (row.id.source) {
        DaySource.SLEEP -> {
            val summary =
                ((snapshot.sleep as? HealthResult.Ready)?.value as? HealthValue.Sleep)
                    ?.sessions
                    ?.firstOrNull { it.id == row.id.item } ?: return
            SleepTimelineRow(summary, zone, timeFormatter)
            KladdeHairline()
        }

        DaySource.WORKOUTS -> {
            val record =
                ((snapshot.workouts as? HealthResult.Ready)?.value as? HealthValue.Workouts)
                    ?.sessions
                    ?.firstOrNull { it.id == row.id.item } ?: return
            WorkoutTimelineRow(record, zone, timeFormatter)
            KladdeHairline()
        }

        else -> {
            Unit
        }
    }
}

@Composable
private fun SleepTimelineRow(
    summary: SleepSummary,
    zone: ZoneId,
    timeFormatter: DateTimeFormatter,
) {
    val colors = KladdeTheme.colors
    val wakeLabel = timeFormatter.format(summary.wakeTime.atZone(zone))
    val detail = sleepDurationDetail(summary)
    val sourceLabel = stringResource(R.string.health_source_label)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .background(colors.pillWeatherBg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = stringResource(R.string.health_sleep_badge),
                style = KladdeTheme.typography.monoMeta.copy(color = colors.pillWeatherFg),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = stringResource(R.string.health_woke_up),
                style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
            )
            BasicText(
                text = detail,
                style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
            )
            BasicText(
                text = sourceLabel,
                style = KladdeTheme.typography.monoMeta.copy(color = colors.tertiaryText),
            )
        }
        BasicText(
            text = wakeLabel,
            style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
        )
    }
}

@Composable
private fun WorkoutTimelineRow(
    record: WorkoutRecord,
    zone: ZoneId,
    timeFormatter: DateTimeFormatter,
) {
    val colors = KladdeTheme.colors
    val title = stringResource(workoutTypeLabel(record.exerciseType))
    val startLabel = timeFormatter.format(record.time.start.atZone(zone))
    val endLabel = timeFormatter.format(record.time.end.atZone(zone))
    val span = stringResource(R.string.health_time_span, startLabel, endLabel)
    val duration = formatHealthDuration(record.time.duration)
    val sourceLabel = stringResource(R.string.health_source_label)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
                Modifier
                    .size(32.dp)
                    .background(colors.pillWorkoutBg, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(
                text = stringResource(R.string.health_workout_badge),
                style = KladdeTheme.typography.monoMeta.copy(color = colors.pillWorkoutFg),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(
                text = title,
                style = KladdeTheme.typography.rowTitle.copy(color = colors.mainText),
            )
            BasicText(
                text = stringResource(R.string.health_workout_detail, span, duration),
                style = KladdeTheme.typography.secondary.copy(color = colors.secondaryText),
            )
            BasicText(
                text = sourceLabel,
                style = KladdeTheme.typography.monoMeta.copy(color = colors.tertiaryText),
            )
        }
        BasicText(
            text = startLabel,
            style = KladdeTheme.typography.monoMeta.copy(color = colors.secondaryText),
        )
    }
}

@Composable
internal fun HealthAvailabilityNotices(
    snapshot: HealthDaySnapshot,
    onOpenHealthSettings: ((JournalSource) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val unavailable =
        listOf(
            HealthKind.STEPS to snapshot.steps,
            HealthKind.SLEEP to snapshot.sleep,
            HealthKind.WORKOUTS to snapshot.workouts,
        ).mapNotNull { (kind, result) ->
            (result as? HealthResult.Unavailable)?.let { kind to it.problem }
        }
    if (unavailable.isEmpty()) return

    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val colors = KladdeTheme.colors

    val unsupportedShown = unavailable.any { it.second == HealthProblem.UNSUPPORTED }
    val historyShown = unavailable.any { it.second == HealthProblem.HISTORY_UNAVAILABLE }
    val specific =
        unavailable.filter {
            it.second != HealthProblem.UNSUPPORTED && it.second != HealthProblem.HISTORY_UNAVAILABLE
        }

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (unsupportedShown) {
            NoticeCard(
                message = stringResource(R.string.health_provider_unavailable),
                actionLabel = null,
                onAction = null,
                background = colors.chipBackground,
                textColor = colors.secondaryText,
            )
        }
        if (historyShown) {
            NoticeCard(
                message = stringResource(R.string.health_history_restricted),
                actionLabel = onOpenHealthSettings?.let { stringResource(R.string.health_open_settings) },
                onAction =
                    onOpenHealthSettings?.let { open ->
                        {
                            if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            open(JournalSource.HEALTH_HISTORY)
                        }
                    },
                background = colors.chipBackground,
                textColor = colors.secondaryText,
            )
        }
        specific.forEach { (kind, problem) ->
            val message =
                when (problem) {
                    HealthProblem.DENIED -> {
                        when (kind) {
                            HealthKind.STEPS -> stringResource(R.string.health_steps_denied)
                            HealthKind.SLEEP -> stringResource(R.string.health_sleep_denied)
                            HealthKind.WORKOUTS -> stringResource(R.string.health_workouts_denied)
                        }
                    }

                    HealthProblem.SERVICE_UNAVAILABLE, HealthProblem.INVALID_RESPONSE -> {
                        when (kind) {
                            HealthKind.STEPS -> stringResource(R.string.health_steps_unavailable)
                            HealthKind.SLEEP -> stringResource(R.string.health_sleep_unavailable)
                            HealthKind.WORKOUTS -> stringResource(R.string.health_workouts_unavailable)
                        }
                    }

                    HealthProblem.UNSUPPORTED, HealthProblem.HISTORY_UNAVAILABLE -> {
                        return@forEach
                    }
                }
            val allowSettings = problem == HealthProblem.DENIED && onOpenHealthSettings != null
            NoticeCard(
                message = message,
                actionLabel = if (allowSettings) stringResource(R.string.health_open_settings) else null,
                onAction =
                    if (allowSettings) {
                        {
                            if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onOpenHealthSettings(kind.source)
                        }
                    } else {
                        null
                    },
                background = colors.chipBackground,
                textColor = colors.secondaryText,
            )
        }
    }
}

@Composable
private fun NoticeCard(
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    background: Color,
    textColor: Color,
) {
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .background(background, RoundedCornerShape(14.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(
            text = message,
            style = KladdeTheme.typography.secondary.copy(color = textColor),
        )
        if (actionLabel != null && onAction != null) {
            KladdeSecondaryButton(label = actionLabel, onClick = onAction)
        }
    }
}

@Composable
private fun sleepDurationDetail(summary: SleepSummary): String {
    val total = summary.totalAsleep
    if (total != null) {
        return stringResource(R.string.health_slept_duration, formatHealthDuration(total))
    }
    val recorded = summary.recordedAsleep
    if (recorded.isZero) {
        return stringResource(R.string.health_sleep_unknown)
    }
    return stringResource(
        R.string.health_sleep_partial,
        formatHealthDuration(recorded),
        formatHealthDuration(summary.unknownDuration),
    )
}

@Composable
internal fun formatHealthDuration(duration: Duration): String {
    val totalMinutes = duration.toMinutes().coerceAtLeast(0L)
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> stringResource(R.string.health_duration_hours_minutes, hours, minutes)
        hours > 0L -> stringResource(R.string.health_duration_hours, hours)
        else -> stringResource(R.string.health_duration_minutes, minutes)
    }
}

internal fun workoutTypeLabel(exerciseType: Int): Int =
    when (exerciseType) {
        ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING,
        ExerciseSessionType.EXERCISE_SESSION_TYPE_RUNNING_TREADMILL,
        -> R.string.health_workout_running

        ExerciseSessionType.EXERCISE_SESSION_TYPE_WALKING -> R.string.health_workout_walking

        ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING,
        ExerciseSessionType.EXERCISE_SESSION_TYPE_BIKING_STATIONARY,
        -> R.string.health_workout_cycling

        ExerciseSessionType.EXERCISE_SESSION_TYPE_HIKING -> R.string.health_workout_hiking

        ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_OPEN_WATER,
        ExerciseSessionType.EXERCISE_SESSION_TYPE_SWIMMING_POOL,
        -> R.string.health_workout_swimming

        ExerciseSessionType.EXERCISE_SESSION_TYPE_STRENGTH_TRAINING,
        ExerciseSessionType.EXERCISE_SESSION_TYPE_WEIGHTLIFTING,
        -> R.string.health_workout_strength

        ExerciseSessionType.EXERCISE_SESSION_TYPE_YOGA -> R.string.health_workout_yoga

        else -> R.string.health_workout_generic
    }
