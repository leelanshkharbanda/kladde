package com.kladde.app.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kladde.app.R
import com.kladde.app.entries.EntryMoment
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryEditDayDialog(
    moment: EntryMoment,
    onCancel: () -> Unit,
    onApply: (EntryMoment) -> Unit,
) {
    val day = LocalDate.parse(moment.localDay)
    val state =
        rememberDatePickerState(
            initialSelectedDateMillis = day.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            yearRange = minOf(day.year, 1900)..maxOf(day.year, 2100),
            initialDisplayMode = if (LocalDensity.current.fontScale > 1.3f) DisplayMode.Input else DisplayMode.Picker,
        )
    val selection = state.selectedDateMillis?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate() }
    var chosenOffset by remember(selection) { mutableStateOf<ZoneOffset?>(null) }
    val choices = selection?.takeIf { it != day }?.let { moment.editOffsetsOn(it) }.orEmpty()
    val updated = selection?.let { moment.editOnDay(it, chosenOffset) }

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 12.dp, vertical = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(Modifier.heightIn(max = 680.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                    DatePicker(state = state)
                    if (choices.size > 1) {
                        Text(stringResource(R.string.detail_choose_edit_offset), Modifier.padding(horizontal = 16.dp))
                        FlowRow(
                            Modifier.padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            choices.forEach { offset ->
                                FilterChip(
                                    selected = chosenOffset == offset,
                                    onClick = { chosenOffset = offset },
                                    label = { Text(if (offset == ZoneOffset.UTC) "UTC" else "UTC${offset.id}") },
                                )
                            }
                        }
                    } else if (selection != null && updated == null) {
                        Text(stringResource(R.string.detail_date_invalid), Modifier.padding(horizontal = 16.dp))
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                    TextButton(onClick = { updated?.let(onApply) }, enabled = updated != null) {
                        Text(stringResource(R.string.composer_apply))
                    }
                }
            }
        }
    }
}

internal fun EntryMoment.editOnDay(
    day: LocalDate,
    chosenOffset: ZoneOffset? = null,
): EntryMoment? = if (day.toString() == localDay) this else EntryMoment.fromLocal(day, savedWallTime(), ZoneId.of(zoneId), chosenOffset)

private fun EntryMoment.editOffsetsOn(day: LocalDate) = ZoneId.of(zoneId).rules.getValidOffsets(day.atTime(savedWallTime()))

private fun EntryMoment.savedWallTime() = Instant.ofEpochMilli(occurredMs).atOffset(ZoneOffset.ofTotalSeconds(offsetSec)).toLocalTime()
