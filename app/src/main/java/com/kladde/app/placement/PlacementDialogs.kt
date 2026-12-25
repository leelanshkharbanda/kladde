package com.kladde.app.placement

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kladde.app.R
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.maps.MapTileSession
import com.kladde.app.maps.PlaceMapPickerDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.DecimalFormatSymbols
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class DateTimeStep { DATE, TIME }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateTimePickerDialog(
    moment: EntryMoment,
    use24Hours: Boolean?,
    onCancel: () -> Unit,
    onApply: (EntryMoment) -> Unit,
) {
    // The staged date and time may be private; only the vault saves the confirmed choice.
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        DateTimePickerContent(moment, use24Hours, onCancel, onApply)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateTimePickerContent(
    moment: EntryMoment,
    use24Hours: Boolean?,
    onCancel: () -> Unit,
    onApply: (EntryMoment) -> Unit,
) {
    val clock = rememberFeedClock(use24Hours)
    val largeText = LocalDensity.current.fontScale > 1.3f
    val largeTwelveHour = largeText && !clock.is24Hour
    val placement =
        remember(moment) {
            TimePlacement(
                JournalDraft(
                    DraftStamp(DraftId("picker-preview"), 0, emptyList()),
                    DraftPayload(moment),
                ),
            )
        }
    var step by remember(moment) { mutableStateOf(DateTimeStep.DATE) }
    val dateState =
        rememberDatePickerState(
            initialSelectedDateMillis =
                placement.day
                    .atStartOfDay(ZoneOffset.UTC)
                    .toInstant()
                    .toEpochMilli(),
            yearRange = minOf(placement.day.year, 1900)..maxOf(placement.day.year, 2100),
            initialDisplayMode = if (largeText) DisplayMode.Input else DisplayMode.Picker,
        )
    val timeState =
        rememberTimePickerState(
            initialHour = placement.time.hour,
            initialMinute = placement.time.minute,
            is24Hour = clock.is24Hour,
        )
    var twelveHourInput by remember(moment) { mutableStateOf(TwelveHourInput.from(placement.time)) }
    val selectedDate =
        dateState.selectedDateMillis?.let {
            Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()
        }
    val selectedTime =
        if (largeTwelveHour) {
            twelveHourInput.toTimeOrNull()
        } else {
            LocalTime.of(timeState.hour, timeState.minute)
        }
    var chosenOffset by remember(selectedDate, selectedTime) {
        mutableStateOf<ZoneOffset?>(null)
    }
    val choice =
        if (selectedDate != null && selectedTime != null) {
            placement.select(selectedDate, selectedTime, chosenOffset)
        } else {
            null
        }
    val readyMoment = (choice as? TimeChoice.Ready)?.change?.moment

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(
                Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (step) {
                    DateTimeStep.DATE -> {
                        DatePicker(state = dateState)
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.End,
                        ) {
                            TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                            TextButton(
                                onClick = { step = DateTimeStep.TIME },
                                enabled = selectedDate != null,
                            ) {
                                Text(stringResource(R.string.placement_date_step_next))
                            }
                        }
                    }

                    DateTimeStep.TIME -> {
                        Text(
                            stringResource(R.string.composer_date),
                            Modifier.padding(horizontal = 20.dp).semantics { heading() },
                            style = KladdeTheme.typography.section,
                        )
                        selectedDate?.let { day ->
                            val dateText = day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(clock.locale))
                            Text(
                                dateText,
                                Modifier.padding(horizontal = 20.dp),
                                style = KladdeTheme.typography.secondary,
                                color = KladdeTheme.colors.secondaryText,
                            )
                        }
                        if (largeTwelveHour) {
                            LargeTwelveHourInput(twelveHourInput, onChange = { twelveHourInput = it })
                        } else {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                if (largeText) TimeInput(state = timeState) else TimePicker(state = timeState)
                            }
                        }
                        when (choice) {
                            is TimeChoice.Gap -> {
                                val next = choice.next
                                val adjustedLabel = clock.time(next.hour * 60 + next.minute)
                                Column(
                                    Modifier.padding(horizontal = 20.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.placement_dst_gap, placement.zone.id, adjustedLabel),
                                        style = KladdeTheme.typography.secondary,
                                    )
                                    TextButton(
                                        onClick = {
                                            val adjusted = placement.select(next.toLocalDate(), next.toLocalTime())
                                            if (adjusted is TimeChoice.Ready) onApply(adjusted.change.moment)
                                        },
                                    ) {
                                        Text(stringResource(R.string.placement_dst_use_adjusted, adjustedLabel))
                                    }
                                }
                            }

                            is TimeChoice.Overlap -> {
                                Column(
                                    Modifier.padding(horizontal = 20.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        stringResource(R.string.detail_choose_edit_offset),
                                        style = KladdeTheme.typography.secondary,
                                    )
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        choice.offsets.forEach { offset ->
                                            FilterChip(
                                                selected = chosenOffset == offset,
                                                onClick = { chosenOffset = offset },
                                                label = { Text(if (offset == ZoneOffset.UTC) "UTC" else "UTC${offset.id}") },
                                            )
                                        }
                                    }
                                }
                            }

                            TimeChoice.InvalidDate -> {
                                Text(
                                    stringResource(R.string.detail_date_invalid),
                                    Modifier.padding(horizontal = 20.dp),
                                    style = KladdeTheme.typography.secondary,
                                )
                            }

                            is TimeChoice.Ready, null -> {
                                Unit
                            }
                        }
                        FlowRow(
                            Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            TextButton(onClick = { step = DateTimeStep.DATE }) {
                                Text(stringResource(R.string.placement_time_step_back))
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) }
                                TextButton(
                                    onClick = { readyMoment?.let(onApply) },
                                    enabled = readyMoment != null,
                                ) {
                                    Text(stringResource(R.string.composer_apply))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlacePickerDialog(
    currentPlace: DraftPlace?,
    rememberLocationOnPost: Boolean,
    onRememberLocationChange: ((Boolean) -> Unit)? = null,
    onRequestCurrentLocation: (suspend () -> CurrentLocationResult)? = null,
    mapTiles: MapTileSession? = null,
    initialNotice: Int? = null,
    onCancel: () -> Unit,
    onApply: (DraftPlace?) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    val decimalSeparator = remember(locale) { DecimalFormatSymbols.getInstance(locale).decimalSeparator }
    var label by remember(currentPlace) { mutableStateOf(currentPlace?.label.orEmpty()) }
    var latitude by remember(currentPlace) {
        mutableStateOf(currentPlace?.latE7?.let(::formatCoordinateE7).orEmpty())
    }
    var longitude by remember(currentPlace) {
        mutableStateOf(currentPlace?.lonE7?.let(::formatCoordinateE7).orEmpty())
    }
    var coordinatesVisible by remember(currentPlace) {
        mutableStateOf(currentPlace?.latE7 != null || currentPlace?.lonE7 != null)
    }
    var validationError by remember { mutableStateOf<Int?>(null) }
    var locating by remember { mutableStateOf(false) }
    var locationNotice by remember(initialNotice) { mutableStateOf(initialNotice) }
    var pickingOnMap by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 12.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
        ) {
            Column(
                Modifier.heightIn(max = 600.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    stringResource(R.string.placement_place_title),
                    Modifier.semantics { heading() },
                    style = KladdeTheme.typography.section,
                )
                currentPlace?.let { existing ->
                    placeDisplayText(existing)?.let { summary ->
                        val text =
                            if (isApproximatePlace(existing)) {
                                stringResource(R.string.placement_location_with_approximate, summary)
                            } else {
                                summary
                            }
                        Text(
                            stringResource(R.string.placement_current_place_summary, text),
                            style = KladdeTheme.typography.secondary,
                            color = KladdeTheme.colors.secondaryText,
                        )
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (onRequestCurrentLocation != null) {
                        TextButton(
                            enabled = !locating,
                            onClick = {
                                locating = true
                                locationNotice = null
                                validationError = null
                                scope.launch {
                                    try {
                                        when (val result = onRequestCurrentLocation()) {
                                            is CurrentLocationResult.Found -> {
                                                onApply(result.place)
                                            }

                                            CurrentLocationResult.PermissionRequested -> {
                                                Unit
                                            }

                                            CurrentLocationResult.PermissionDenied -> {
                                                locationNotice = R.string.placement_location_denied
                                            }

                                            CurrentLocationResult.ProviderUnavailable,
                                            CurrentLocationResult.Failed,
                                            -> {
                                                locationNotice = R.string.placement_location_unavailable
                                            }
                                        }
                                    } catch (cancelled: CancellationException) {
                                        throw cancelled
                                    } finally {
                                        locating = false
                                    }
                                }
                            },
                        ) {
                            if (locating) {
                                CircularProgressIndicator(Modifier.size(16.dp).padding(end = 6.dp), strokeWidth = 2.dp)
                            }
                            Text(
                                stringResource(
                                    if (locating) {
                                        R.string.placement_finding_location
                                    } else {
                                        R.string.placement_current_location
                                    },
                                ),
                            )
                        }
                    }
                    TextButton(
                        enabled = !locating,
                        onClick = { pickingOnMap = true },
                    ) {
                        Text(stringResource(R.string.placement_select_on_map))
                    }
                }
                locationNotice?.let {
                    Text(
                        stringResource(it),
                        style = KladdeTheme.typography.secondary,
                        color = KladdeTheme.colors.secondaryText,
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = {
                        label = it
                        validationError = null
                    },
                    label = { Text(stringResource(R.string.placement_label_field)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (!coordinatesVisible) {
                    TextButton(
                        onClick = { coordinatesVisible = true },
                        modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
                    ) { Text(stringResource(R.string.recall_enter_coordinates)) }
                } else {
                    val density = LocalDensity.current
                    val windowWidth =
                        with(density) {
                            LocalWindowInfo.current.containerSize.width
                                .toDp()
                        }
                    val stack = density.fontScale > 1.3f || windowWidth < 360.dp
                    val latitudeField: @Composable (Modifier) -> Unit = { field ->
                        OutlinedTextField(
                            value = latitude,
                            onValueChange = {
                                latitude = it
                                validationError = null
                            },
                            label = { Text(stringResource(R.string.placement_latitude_field)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = field,
                        )
                    }
                    val longitudeField: @Composable (Modifier) -> Unit = { field ->
                        OutlinedTextField(
                            value = longitude,
                            onValueChange = {
                                longitude = it
                                validationError = null
                            },
                            label = { Text(stringResource(R.string.placement_longitude_field)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            singleLine = true,
                            modifier = field,
                        )
                    }
                    if (stack) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            latitudeField(Modifier.fillMaxWidth())
                            longitudeField(Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            latitudeField(Modifier.weight(1f))
                            longitudeField(Modifier.weight(1f))
                        }
                    }
                }
                validationError?.let {
                    Text(
                        stringResource(it),
                        style = KladdeTheme.typography.secondary,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (onRememberLocationChange != null) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = KladdeSpacing.minTouchTarget)
                            .toggleable(rememberLocationOnPost, role = Role.Switch, onValueChange = onRememberLocationChange),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            stringResource(R.string.placement_remember_location),
                            Modifier.weight(1f),
                            style = KladdeTheme.typography.secondary,
                        )
                        Switch(checked = rememberLocationOnPost, onCheckedChange = null)
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (currentPlace != null || label.isNotBlank() || latitude.isNotBlank() || longitude.isNotBlank()) {
                        TextButton(enabled = !locating, onClick = { onApply(null) }) {
                            Text(stringResource(R.string.placement_remove_location))
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = onCancel) {
                            Text(stringResource(R.string.action_cancel))
                        }
                        TextButton(
                            enabled = !locating,
                            onClick = {
                                when (val resolved = ManualPlace.resolve(label, latitude, longitude, decimalSeparator)) {
                                    is ManualPlace.Ready -> onApply(resolved.place)
                                    ManualPlace.Empty -> validationError = R.string.placement_error_empty
                                    ManualPlace.MissingCoordinate -> validationError = R.string.placement_error_missing_coordinate
                                    ManualPlace.InvalidLatitude -> validationError = R.string.placement_error_invalid_latitude
                                    ManualPlace.InvalidLongitude -> validationError = R.string.placement_error_invalid_longitude
                                }
                            },
                        ) {
                            Text(stringResource(R.string.composer_apply))
                        }
                    }
                }
            }
        }
    }
    if (pickingOnMap) {
        val currentResolved = ManualPlace.resolve(label, latitude, longitude, decimalSeparator) as? ManualPlace.Ready
        PlaceMapPickerDialog(
            initialLatE7 = currentResolved?.place?.latE7 ?: currentPlace?.latE7,
            initialLonE7 = currentResolved?.place?.lonE7 ?: currentPlace?.lonE7,
            tileSession = mapTiles,
            onCancel = { pickingOnMap = false },
            onSelect = { latE7, lonE7 ->
                latitude = formatCoordinateE7(latE7).replace('.', decimalSeparator)
                longitude = formatCoordinateE7(lonE7).replace('.', decimalSeparator)
                coordinatesVisible = true
                validationError = null
                pickingOnMap = false
            },
        )
    }
}
