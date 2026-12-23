package com.kladde.app.placement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeSpacing
import java.time.LocalTime

internal data class TwelveHourInput(
    val hour: String,
    val minute: String,
    val pm: Boolean,
) {
    fun toTimeOrNull(): LocalTime? {
        val hours = hour.toIntOrNull()?.takeIf { it in 1..12 } ?: return null
        val minutes = minute.toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        return LocalTime.of(hours % 12 + if (pm) 12 else 0, minutes)
    }

    companion object {
        fun from(time: LocalTime): TwelveHourInput =
            TwelveHourInput(
                (if (time.hour % 12 == 0) 12 else time.hour % 12).toString(),
                time.minute.toString().padStart(2, '0'),
                time.hour >= 12,
            )
    }
}

@Composable
internal fun LargeTwelveHourInput(
    input: TwelveHourInput,
    onChange: (TwelveHourInput) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input.hour,
                onValueChange = { if (it.isClockDigits()) onChange(input.copy(hour = it)) },
                label = { Text(stringResource(R.string.placement_time_hour)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
            OutlinedTextField(
                value = input.minute,
                onValueChange = { if (it.isClockDigits()) onChange(input.copy(minute = it)) },
                label = { Text(stringResource(R.string.placement_time_minute)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
            )
        }
        if (input.toTimeOrNull() == null) {
            Text(stringResource(R.string.placement_time_out_of_range), color = MaterialTheme.colorScheme.error)
        }
        Column(Modifier.selectableGroup()) {
            PeriodChoice(R.string.placement_time_am, selected = !input.pm) { onChange(input.copy(pm = false)) }
            PeriodChoice(R.string.placement_time_pm, selected = input.pm) { onChange(input.copy(pm = true)) }
        }
    }
}

@Composable
private fun PeriodChoice(
    label: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(stringResource(label), Modifier.weight(1f).padding(vertical = 4.dp))
    }
}

private fun String.isClockDigits() = length <= 2 && all { it.isDigit() }
