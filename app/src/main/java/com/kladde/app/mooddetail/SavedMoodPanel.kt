package com.kladde.app.mooddetail

import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import kotlinx.coroutines.CancellationException
import java.time.LocalDate

internal sealed interface SavedMoodPanel {
    val day: LocalDate

    data class Recorded(
        override val day: LocalDate,
        val entryId: String,
    ) : SavedMoodPanel

    data class Day(
        override val day: LocalDate,
        val backTo: Recorded? = null,
    ) : SavedMoodPanel
}

@Composable
internal fun SavedMoodPanelSheet(
    panel: SavedMoodPanel,
    moods: MoodRepository,
    use24Hours: Boolean?,
    onOpenEntry: (String) -> Unit,
    onOpenDay: (LocalDate) -> Unit,
    onClose: () -> Unit,
) {
    val result by key(moods, panel.day) {
        produceState<Result<DailyMood>?>(null) {
            try {
                moods.observeDay(panel.day).collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }
    }
    val title = if (panel is SavedMoodPanel.Recorded) R.string.mood_detail_recorded else R.string.mood_detail_daily
    val day = result?.getOrNull()
    if (day == null) {
        KladdeChooserSheet(stringResource(title), onClose) {
            if (result == null) {
                CircularProgressIndicator()
            } else {
                Text(stringResource(R.string.mood_detail_load_failed))
            }
        }
        return
    }
    when (panel) {
        is SavedMoodPanel.Recorded -> {
            val sample = day.samples.firstOrNull { it.entryId == panel.entryId }
            if (sample == null) {
                KladdeChooserSheet(stringResource(title), onClose) {
                    Text(stringResource(R.string.mood_detail_record_unavailable))
                }
            } else {
                RecordedMoodSheet(day.day, sample, use24Hours, onOpenEntry, onOpenDay, onClose)
            }
        }

        is SavedMoodPanel.Day -> {
            DailyMoodSheet(day, use24Hours, onOpenEntry, onClose)
        }
    }
}
