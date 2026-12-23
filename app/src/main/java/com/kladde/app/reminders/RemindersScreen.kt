package com.kladde.app.reminders

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeDottedRule
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalSheetDepth
import com.kladde.app.design.LocalSheetFraction
import com.kladde.app.design.LocalTactile
import com.kladde.app.design.SheetHeader
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.design.pressScale
import com.kladde.app.design.sheetBackdropDepth
import com.kladde.app.design.staggeredEntrance
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

internal data class RemindersScreenState(
    val schedules: List<ReminderSchedule> = emptyList(),
    val notificationsAllowed: Boolean = true,
    val busy: Boolean = false,
    val error: Int? = null,
    val inlineCaptureAvailable: Boolean = ReminderRules.INLINE_CAPTURE_AVAILABLE,
    val inlineCaptureEnabled: Boolean = false,
    val pendingInlineCount: Int? = null,
    val failedInlineCount: Int = 0,
    val now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
)

@Composable
internal fun RemindersScreen(
    state: RemindersScreenState,
    onSave: (id: String?, minute: Int, weekdays: Int, enabled: Boolean) -> Unit,
    onToggleEnabled: (id: String, enabled: Boolean) -> Unit,
    onDelete: (id: String) -> Unit,
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: () -> Unit,
    onToggleInlineCapture: (Boolean) -> Unit = {},
) {
    val sheetDepth = remember { mutableStateOf(false) }
    val sheetFraction = remember { mutableFloatStateOf(Float.NaN) }
    var editing by remember { mutableStateOf<ReminderDraft?>(null) }
    var pendingDelete by remember { mutableStateOf<ReminderSchedule?>(null) }

    CompositionLocalProvider(
        LocalSheetDepth provides sheetDepth,
        LocalSheetFraction provides sheetFraction,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .sheetBackdropDepth(sheetDepth.value, sheetFraction)
                .background(KladdeTheme.colors.canvas)
                .notebookDotGrid()
                .safeDrawingPadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
                SheetHeader(stringResource(R.string.reminder_title), onClose)
                Column(
                    Modifier
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (!state.notificationsAllowed) {
                        BlockedBanner(
                            onRequestPermission = onRequestPermission,
                            onOpenSettings = onOpenSettings,
                        )
                    }

                    BasicText(
                        stringResource(R.string.reminder_inexact_note),
                        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                    )

                    if (!state.inlineCaptureAvailable) {
                        FloatingPanel(
                            modifier = Modifier.fillMaxWidth().staggeredEntrance(0),
                            shape = RoundedCornerShape(18.dp),
                            elevation = 1.dp,
                        ) {
                            BasicText(
                                stringResource(R.string.reminder_inline_unavailable),
                                Modifier.padding(16.dp),
                                style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                            )
                        }
                    } else {
                        InlineCapturePanel(
                            enabled = state.inlineCaptureEnabled,
                            interactive = !state.busy,
                            pendingCount = state.pendingInlineCount,
                            failedCount = state.failedInlineCount,
                            onToggle = onToggleInlineCapture,
                        )
                    }

                    state.error?.let { message ->
                        BasicText(
                            stringResource(message),
                            style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.destructiveInk),
                        )
                    }

                    KladdePrimaryButton(
                        label = stringResource(R.string.reminder_add),
                        onClick = {
                            if (!state.busy && editing == null) {
                                editing =
                                    ReminderDraft(
                                        id = null,
                                        minute = DEFAULT_REMINDER_MINUTE,
                                        weekdays = ReminderRules.ALL_WEEKDAYS,
                                        enabled = true,
                                    )
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.busy,
                    )

                    if (state.schedules.isEmpty()) {
                        FloatingPanel(
                            modifier = Modifier.fillMaxWidth().staggeredEntrance(1),
                            shape = RoundedCornerShape(22.dp),
                            elevation = 2.dp,
                        ) {
                            BasicText(
                                stringResource(R.string.reminder_empty),
                                Modifier.padding(18.dp),
                                style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.secondaryText),
                            )
                        }
                    } else {
                        BasicText(
                            stringResource(R.string.reminder_list_heading).uppercase(),
                            Modifier.padding(start = 6.dp).semantics { heading() },
                            style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.secondaryText),
                        )
                        FloatingPanel(
                            modifier = Modifier.fillMaxWidth().staggeredEntrance(1),
                            shape = RoundedCornerShape(22.dp),
                            elevation = 2.dp,
                        ) {
                            Column(Modifier.fillMaxWidth()) {
                                state.schedules.forEachIndexed { index, schedule ->
                                    if (index > 0) {
                                        KladdeDottedRule(Modifier.padding(horizontal = 16.dp))
                                    }
                                    ReminderRow(
                                        schedule = schedule,
                                        enabled = !state.busy,
                                        onToggle = { onToggleEnabled(schedule.id, it) },
                                        onEdit = {
                                            if (!state.busy && editing == null) {
                                                editing =
                                                    ReminderDraft(
                                                        id = schedule.id,
                                                        minute = schedule.minute,
                                                        weekdays = schedule.weekdays,
                                                        enabled = schedule.enabled,
                                                    )
                                            }
                                        },
                                        onDelete = {
                                            if (!state.busy && pendingDelete == null) {
                                                pendingDelete = schedule
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        editing?.let { draft ->
            ReminderEditorSheet(
                draft = draft,
                now = state.now,
                enabled = !state.busy,
                onSave = { minute, weekdays ->
                    editing = null
                    onSave(draft.id, minute, weekdays, draft.enabled)
                },
                onCancel = { editing = null },
            )
        }

        pendingDelete?.let { target ->
            KladdeChooserSheet(
                title = stringResource(R.string.reminder_delete_title),
                onCancel = { pendingDelete = null },
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    BasicText(
                        stringResource(
                            R.string.reminder_delete_body,
                            ReminderRules.formatLocalTime(target.minute),
                        ),
                        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                    )
                    KladdePrimaryButton(
                        label = stringResource(R.string.reminder_delete),
                        onClick = {
                            pendingDelete = null
                            onDelete(target.id)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        destructive = true,
                    )
                    KladdeSecondaryButton(
                        label = stringResource(android.R.string.cancel),
                        onClick = { pendingDelete = null },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private data class ReminderDraft(
    val id: String?,
    val minute: Int,
    val weekdays: Int,
    val enabled: Boolean,
)

@Composable
private fun InlineCapturePanel(
    enabled: Boolean,
    interactive: Boolean,
    pendingCount: Int?,
    failedCount: Int,
    onToggle: (Boolean) -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val titleText = stringResource(R.string.reminder_inline_title)
    val statusText =
        stringResource(
            if (enabled) R.string.reminder_enabled else R.string.reminder_disabled,
        )
    FloatingPanel(
        modifier = Modifier.fillMaxWidth().staggeredEntrance(0),
        shape = RoundedCornerShape(18.dp),
        elevation = 1.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = KladdeSpacing.minTouchTarget),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                BasicText(
                    titleText,
                    Modifier.weight(1f).padding(end = 12.dp).semantics { heading() },
                    style = KladdeTheme.typography.rowTitle.copy(color = KladdeTheme.colors.mainText),
                )
                Switch(
                    checked = enabled,
                    onCheckedChange = { checked ->
                        if (interactive) {
                            if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                            onToggle(checked)
                        }
                    },
                    enabled = interactive,
                    modifier =
                        Modifier.semantics {
                            contentDescription = titleText
                            stateDescription = statusText
                        },
                )
            }
            BasicText(
                stringResource(R.string.reminder_inline_body),
                style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
            )
            if (pendingCount != null && pendingCount > 0) {
                BasicText(
                    stringResource(R.string.reminder_inline_pending_count, pendingCount),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.secondaryText),
                )
            }
            if (failedCount > 0) {
                BasicText(
                    stringResource(R.string.reminder_inline_failed_count, failedCount),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.destructiveInk),
                )
            }
        }
    }
}

@Composable
private fun BlockedBanner(
    onRequestPermission: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    FloatingPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        elevation = 2.dp,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BasicText(
                stringResource(R.string.reminder_blocked_title),
                Modifier.semantics { heading() },
                style = KladdeTheme.typography.rowTitle.copy(color = KladdeTheme.colors.destructiveInk),
            )
            BasicText(
                stringResource(R.string.reminder_blocked_body),
                style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
            )
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                KladdeSecondaryButton(
                    label = stringResource(R.string.reminder_allow_notifications),
                    onClick = onRequestPermission,
                    modifier = Modifier.weight(1f),
                )
                KladdeSecondaryButton(
                    label = stringResource(R.string.source_settings),
                    onClick = onOpenSettings,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderRow(
    schedule: ReminderSchedule,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val timeText = ReminderRules.formatLocalTime(schedule.minute)
    val daySummary = weekdaySummaryLabel(schedule.weekdays)
    val statusText =
        stringResource(
            if (schedule.enabled) R.string.reminder_enabled else R.string.reminder_disabled,
        )

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = KladdeSpacing.minTouchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                BasicText(
                    timeText,
                    style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
                )
                BasicText(
                    daySummary,
                    style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                )
            }
            Switch(
                checked = schedule.enabled,
                onCheckedChange = { checked ->
                    if (enabled) {
                        if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onToggle(checked)
                    }
                },
                enabled = enabled,
                modifier =
                    Modifier.semantics {
                        contentDescription = "$timeText, $daySummary"
                        stateDescription = statusText
                    },
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            KladdeSecondaryButton(
                label = stringResource(R.string.reminder_edit),
                onClick = onEdit,
                enabled = enabled,
            )
            KladdeSecondaryButton(
                label = stringResource(R.string.reminder_delete),
                onClick = onDelete,
                enabled = enabled,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReminderEditorSheet(
    draft: ReminderDraft,
    now: ZonedDateTime,
    enabled: Boolean,
    onSave: (minute: Int, weekdays: Int) -> Unit,
    onCancel: () -> Unit,
) {
    var hour by remember(draft) { mutableIntStateOf(draft.minute / 60) }
    var minute by remember(draft) { mutableIntStateOf(draft.minute % 60) }
    var weekdays by remember(draft) { mutableIntStateOf(draft.weekdays) }

    val totalMinute = hour * 60 + minute
    val valid = ReminderRules.isValidMinute(totalMinute) && ReminderRules.isValidWeekdays(weekdays)
    val nextOccurrence =
        remember(totalMinute, weekdays, now) {
            ReminderSchedulerLogic.nextTriggerInstant(now, totalMinute, weekdays)
        }
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current

    KladdeChooserSheet(
        title = stringResource(if (draft.id == null) R.string.reminder_add else R.string.reminder_edit),
        onCancel = onCancel,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                BasicText(
                    ReminderRules.formatLocalTime(totalMinute),
                    style = KladdeTheme.typography.section.copy(color = KladdeTheme.colors.mainText),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    StepChip(
                        stringResource(R.string.reminder_hour_minus),
                        stringResource(R.string.reminder_hour_minus_desc),
                    ) { hour = (hour + 23) % 24 }
                    StepChip(
                        stringResource(R.string.reminder_hour_plus),
                        stringResource(R.string.reminder_hour_plus_desc),
                    ) { hour = (hour + 1) % 24 }
                    StepChip(
                        stringResource(R.string.reminder_min_minus),
                        stringResource(R.string.reminder_min_minus_desc),
                    ) { minute = (minute + 55) % 60 }
                    StepChip(
                        stringResource(R.string.reminder_min_plus),
                        stringResource(R.string.reminder_min_plus_desc),
                    ) { minute = (minute + 5) % 60 }
                }
            }

            BasicText(
                stringResource(R.string.reminder_days_heading),
                style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.secondaryText),
            )

            val dayLabels = dayChipLabels()
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                dayLabels.forEachIndexed { index, label ->
                    val selected = (weekdays and (1 shl index)) != 0
                    val interaction = remember(index) { MutableInteractionSource() }
                    Box(
                        Modifier
                            .pressScale(interaction)
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) KladdeTheme.colors.accent.copy(alpha = 0.14f) else KladdeTheme.colors.chipBackground,
                            ).toggleable(
                                value = selected,
                                interactionSource = interaction,
                                indication = null,
                                role = Role.Checkbox,
                            ) {
                                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                weekdays = ReminderRules.toggleDay(weekdays, index)
                            }.padding(horizontal = 14.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        BasicText(
                            label,
                            style =
                                KladdeTheme.typography.rowTitle.copy(
                                    color = if (selected) KladdeTheme.colors.accentInk else KladdeTheme.colors.mainText,
                                ),
                        )
                    }
                }
            }

            if (!valid) {
                BasicText(
                    stringResource(R.string.reminder_days_required),
                    style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.destructiveInk),
                )
            } else if (nextOccurrence != null) {
                val formatted =
                    remember(nextOccurrence) {
                        nextOccurrence.format(
                            DateTimeFormatter
                                .ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
                                .withLocale(Locale.getDefault()),
                        )
                    }
                BasicText(
                    stringResource(R.string.reminder_preview, formatted),
                    style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                )
            }

            BasicText(
                stringResource(R.string.reminder_inexact_note),
                style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
            )

            KladdePrimaryButton(
                label = stringResource(R.string.reminder_save),
                onClick = { if (valid && enabled) onSave(totalMinute, weekdays) },
                modifier = Modifier.fillMaxWidth(),
                enabled = valid && enabled,
            )
        }
    }
}

@Composable
private fun StepChip(
    label: String,
    description: String,
    onClick: () -> Unit,
) {
    val source = remember(label) { MutableInteractionSource() }
    Box(
        Modifier
            .pressScale(source)
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clip(RoundedCornerShape(12.dp))
            .background(KladdeTheme.colors.chipBackground)
            .semantics { contentDescription = description }
            .clickable(interactionSource = source, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(
            label,
            style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.mainText),
        )
    }
}

@Composable
private fun dayChipLabels(): List<String> =
    listOf(
        stringResource(R.string.reminder_day_mon),
        stringResource(R.string.reminder_day_tue),
        stringResource(R.string.reminder_day_wed),
        stringResource(R.string.reminder_day_thu),
        stringResource(R.string.reminder_day_fri),
        stringResource(R.string.reminder_day_sat),
        stringResource(R.string.reminder_day_sun),
    )

@Composable
private fun weekdaySummaryLabel(weekdays: Int): String {
    if (weekdays == ReminderRules.ALL_WEEKDAYS) return stringResource(R.string.reminder_every_day)
    val labels = dayChipLabels()
    return ReminderRules.selectedDayIndices(weekdays).joinToString(", ") { labels[it] }
}

private const val DEFAULT_REMINDER_MINUTE = 20 * 60
