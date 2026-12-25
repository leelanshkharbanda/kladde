package com.kladde.app.mooddetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.MoodPeriod
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.MoodRing
import com.kladde.app.design.moodLabelRes
import com.kladde.app.feed.rememberFeedClock
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DailyMoodSheet(
    mood: DailyMood,
    use24Hours: Boolean?,
    onOpenEntry: (String) -> Unit,
    onClose: () -> Unit,
) {
    val clock = rememberFeedClock(use24Hours)
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val periods = mood.periods
    var explaining by remember(mood.day) { mutableStateOf(false) }
    KladdeChooserSheet(stringResource(R.string.mood_detail_daily), onClose) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            MoodRing(
                morningMood = periods.getValue(MoodPeriod.MORNING).score,
                middayMood = periods.getValue(MoodPeriod.MIDDAY).score,
                eveningMood = periods.getValue(MoodPeriod.EVENING).score,
                hasActivityWithoutMood = mood.postCount > 0 && mood.daily.count == 0,
                size = 58.dp,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(clock.date(mood.day.toString()), style = type.section, color = colors.mainText)
                Text(
                    pluralStringResource(R.plurals.mood_detail_posts, mood.postCount, mood.postCount),
                    style = type.secondary,
                    color = colors.secondaryText,
                )
                Text(
                    stringResource(R.string.mood_detail_result, stringResource(moodLabelRes(mood.daily.score))),
                    style = type.rowTitle,
                    color = colors.mainText,
                )
            }
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            for (period in MoodPeriod.entries) {
                val result = periods.getValue(period)
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(stringResource(period.label), style = type.rowTitle, color = colors.mainText)
                    Text(
                        stringResource(
                            R.string.mood_detail_period_result,
                            stringResource(moodLabelRes(result.score)),
                            pluralStringResource(R.plurals.mood_detail_ratings, result.count, result.count),
                        ),
                        style = type.secondary,
                        color = colors.secondaryText,
                    )
                }
            }
        }
        KladdeSecondaryButton(
            stringResource(if (explaining) R.string.mood_detail_hide_math else R.string.mood_detail_show_math),
            onClick = { explaining = !explaining },
        )
        if (explaining) {
            Text(stringResource(R.string.mood_detail_method), style = type.body, color = colors.mainText)
            val score = mood.daily.score
            Text(
                if (score == null) {
                    stringResource(R.string.mood_detail_no_ratings)
                } else {
                    stringResource(R.string.mood_detail_arithmetic, mood.daily.sum, mood.daily.count, score)
                },
                style = type.secondary,
                color = colors.secondaryText,
            )
        }
        if (mood.samples.isNotEmpty()) {
            Text(
                stringResource(R.string.mood_detail_contributors),
                Modifier.semantics { heading() },
                style = type.rowTitle,
                color = colors.mainText,
            )
            val ambiguousTimes =
                remember(mood.samples) {
                    mood.samples
                        .groupBy { it.minute }
                        .filterValues { atMinute -> atMinute.map { it.offsetSec }.distinct().size > 1 }
                        .keys
                }
            for (sample in mood.samples) {
                key(sample.entryId) {
                    val localTime = clock.time(sample.minute)
                    val time =
                        if (sample.minute in ambiguousTimes) {
                            stringResource(R.string.mood_detail_time_with_zone, localTime, sample.offsetSec.utcOffsetLabel())
                        } else {
                            localTime
                        }
                    KladdeSecondaryButton(
                        stringResource(R.string.mood_detail_sample, time, stringResource(moodLabelRes(sample.rating))),
                        onClick = { onOpenEntry(sample.entryId) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RecordedMoodSheet(
    day: LocalDate,
    sample: MoodSample,
    use24Hours: Boolean?,
    onOpenEntry: (String) -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    onClose: () -> Unit,
) {
    val clock = rememberFeedClock(use24Hours)
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    KladdeChooserSheet(stringResource(R.string.mood_detail_recorded), onClose) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            MoodFaceReactive(sample.rating, size = 58.dp, announce = false)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.semantics(mergeDescendants = true) {}) {
                Text(stringResource(moodLabelRes(sample.rating)), style = type.section, color = colors.mainText)
                Text(
                    stringResource(
                        R.string.mood_detail_sample,
                        clock.date(day.toString()),
                        stringResource(
                            R.string.mood_detail_time_with_zone,
                            clock.time(sample.minute),
                            sample.offsetSec.utcOffsetLabel(),
                        ),
                    ),
                    style = type.secondary,
                    color = colors.secondaryText,
                )
            }
        }
        KladdeSecondaryButton(stringResource(R.string.mood_detail_open_entry), onClick = { onOpenEntry(sample.entryId) })
        KladdeSecondaryButton(stringResource(R.string.mood_detail_daily), onClick = { onOpenDay(day) })
    }
}

private val MoodPeriod.label: Int
    get() =
        when (this) {
            MoodPeriod.MORNING -> R.string.mood_detail_morning
            MoodPeriod.MIDDAY -> R.string.mood_detail_midday
            MoodPeriod.EVENING -> R.string.mood_detail_evening
        }

private fun Int.utcOffsetLabel(): String = if (this == 0) "UTC" else "UTC${ZoneOffset.ofTotalSeconds(this).id}"
