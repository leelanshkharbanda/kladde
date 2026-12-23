package com.kladde.app.weather

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import com.kladde.app.settings.TemperatureUnit

/**
 * Day overview weather pill for UI-21 (`DayDetail`), styled to match `01-day-overview.png`
 * and `KladdeTheme` tokens.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeatherPill(
    state: WeatherState,
    unit: TemperatureUnit,
    modifier: Modifier = Modifier,
    onSelectPlace: (WeatherPlace) -> Unit = {},
    onRetry: () -> Unit = {},
) {
    when (state) {
        WeatherState.Hidden, WeatherState.NoLocation -> {
            Unit
        }

        is WeatherState.AmbiguousPlace -> {
            val haptics = LocalHapticFeedback.current
            val tactile = LocalTactile.current
            FlowRow(
                modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicText(
                    text = stringResource(R.string.weather_choose_place),
                    modifier = Modifier.align(Alignment.CenterVertically),
                    style = KladdeTheme.typography.chip.copy(color = KladdeTheme.colors.secondaryText),
                )
                state.places.forEach { place ->
                    val shape = RoundedCornerShape(999.dp)
                    Row(
                        modifier =
                            Modifier
                                .heightIn(min = KladdeSpacing.minTouchTarget)
                                .clip(shape)
                                .background(KladdeTheme.colors.pillWeatherBg, shape)
                                .border(1.dp, KladdeTheme.colors.controlOutline, shape)
                                .clickable(role = Role.Button) {
                                    if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                    onSelectPlace(place)
                                }.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BasicText(
                            text = place.label,
                            style = KladdeTheme.typography.chip.copy(color = KladdeTheme.colors.pillWeatherFg),
                        )
                    }
                }
            }
        }

        is WeatherState.Loading -> {
            StatusPill(
                text = stringResource(R.string.weather_loading_place, state.place.label),
                description = stringResource(R.string.weather_loading_place, state.place.label),
                modifier = modifier,
            )
        }

        is WeatherState.Loaded -> {
            val range = formatWeatherRange(state.weather, unit)
            val condition = stringResource(range.condition.labelRes)
            val pillText =
                stringResource(
                    R.string.weather_range_chip,
                    range.low,
                    range.high,
                    range.unitSymbol,
                )
            val description =
                stringResource(
                    R.string.weather_loaded_cd,
                    state.place.label,
                    condition,
                    range.low,
                    range.high,
                    range.unitSymbol,
                    OPEN_METEO_ATTRIBUTION,
                )
            val shape = RoundedCornerShape(999.dp)
            Row(
                modifier =
                    modifier
                        .heightIn(min = 36.dp)
                        .clip(shape)
                        .background(KladdeTheme.colors.pillWeatherBg, shape)
                        .semantics(mergeDescendants = true) {
                            contentDescription = description
                            liveRegion = LiveRegionMode.Polite
                        }.padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicText(
                    text = condition,
                    style = KladdeTheme.typography.chip.copy(color = KladdeTheme.colors.pillWeatherFg),
                )
                BasicText(
                    text = pillText,
                    style = KladdeTheme.typography.monoMeta.copy(color = KladdeTheme.colors.pillWeatherFg),
                )
            }
        }

        is WeatherState.MissingData -> {
            val text = stringResource(R.string.weather_missing_place, state.place.label)
            StatusPill(text = text, description = text, modifier = modifier)
        }

        is WeatherState.Offline -> {
            val text = stringResource(R.string.weather_offline_place, state.place.label)
            StatusPill(text = text, description = text, modifier = modifier, onRetry = onRetry)
        }

        is WeatherState.Timeout -> {
            val text = stringResource(R.string.weather_timeout_place, state.place.label)
            StatusPill(text = text, description = text, modifier = modifier, onRetry = onRetry)
        }

        is WeatherState.Throttled -> {
            val text = stringResource(R.string.weather_throttled_place, state.place.label)
            StatusPill(text = text, description = text, modifier = modifier)
        }

        is WeatherState.Unavailable -> {
            val text = stringResource(R.string.weather_unavailable_place, state.place.label)
            StatusPill(text = text, description = text, modifier = modifier, onRetry = onRetry)
        }
    }
}

@Composable
private fun StatusPill(
    text: String,
    description: String,
    modifier: Modifier = Modifier,
    onRetry: (() -> Unit)? = null,
) {
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val shape = RoundedCornerShape(999.dp)
    val base =
        modifier
            .heightIn(min = if (onRetry != null) KladdeSpacing.minTouchTarget else 36.dp)
            .clip(shape)
            .background(KladdeTheme.colors.pillWeatherBg, shape)
    val interactive =
        if (onRetry != null) {
            val retryLabel = stringResource(R.string.weather_retry)
            base.clickable(role = Role.Button, onClickLabel = retryLabel) {
                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onRetry()
            }
        } else {
            base
        }
    Row(
        modifier =
            interactive
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    liveRegion = LiveRegionMode.Polite
                }.padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            text = text,
            style = KladdeTheme.typography.chip.copy(color = KladdeTheme.colors.secondaryText),
        )
        if (onRetry != null) {
            BasicText(
                text = stringResource(R.string.weather_retry),
                style = KladdeTheme.typography.chip.copy(color = KladdeTheme.colors.accentInk),
            )
        }
    }
}
