package com.kladde.app.events

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun CalendarSelectionSheet(
    controller: CalendarController,
    selections: CalendarSelections,
    isCurrent: () -> Boolean,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(isCurrent)
    val found by produceState<CalendarResult<List<VisibleCalendar>>?>(null, controller) {
        controller.visibleCalendars { value = it }
    }
    KladdeChooserSheet(stringResource(R.string.calendar_select_title), onCancel = onClose) {
        BasicText(stringResource(R.string.calendar_select_explanation), style = KladdeTheme.typography.body)
        when (val result = found) {
            null -> {
                BasicText(stringResource(R.string.calendar_select_loading), style = KladdeTheme.typography.body)
            }

            is CalendarResult.Available -> {
                val calendars = result.value
                var staged by remember(calendars, selections) {
                    mutableStateOf(
                        selections.selected.value
                            .visibleAmong(calendars)
                            .ids,
                    )
                }
                var saving by remember { mutableStateOf(false) }
                var failed by remember { mutableStateOf(false) }
                if (calendars.isEmpty()) {
                    BasicText(stringResource(R.string.calendar_select_empty), style = KladdeTheme.typography.body)
                }
                for ((index, calendar) in calendars.withIndex()) {
                    val checked = calendar.id in staged
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .toggleable(checked, enabled = !saving, role = Role.Checkbox) { enabled ->
                                staged = if (enabled) staged + calendar.id else staged - calendar.id
                                failed = false
                            },
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            calendar.name?.takeIf(String::isNotBlank)
                                ?: stringResource(R.string.calendar_select_unnamed, index + 1),
                            Modifier.weight(1f),
                            style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText),
                        )
                        Checkbox(checked, onCheckedChange = null, enabled = !saving)
                    }
                }
                if (failed) {
                    BasicText(stringResource(R.string.calendar_select_failed), style = KladdeTheme.typography.body)
                }
                KladdePrimaryButton(stringResource(R.string.action_done), enabled = !saving, onClick = {
                    if (!current() || saving) return@KladdePrimaryButton
                    val confirmed = CalendarSelection(staged)
                    saving = true
                    failed = false
                    scope.launch {
                        try {
                            var visible: List<VisibleCalendar>? = null
                            controller.visibleCalendars { latest -> visible = (latest as? CalendarResult.Available)?.value }
                            val stillVisible = visible?.let { confirmed.visibleAmong(it) == confirmed } == true
                            if (stillVisible && selections.replace(confirmed, current)) {
                                if (current()) onClose()
                            } else {
                                failed = true
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                })
            }

            else -> {
                BasicText(stringResource(R.string.calendar_select_unavailable), style = KladdeTheme.typography.body)
            }
        }
    }
}
