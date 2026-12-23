package com.kladde.app.weather

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.day.DayRequest
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.settings.TemperatureUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Explicit opt-in historical weather section for UI-21 (`DayDetail`).
 *
 * - Performs zero requests until the owner enables `JournalSource.WEATHER` AND explicitly taps
 *   **Show weather** (or selects a place when ambiguous).
 * - Guards against double-taps while a fetch is active.
 * - Immediately cancels in-flight work and clears the disposable memory cache on consent
 *   revocation, route exit, or vault lock.
 * - Displays Open-Meteo attribution with any loaded result and preserves the selected place
 *   offline with no fabricated temperature.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayWeather(
    day: DayRequest,
    places: List<WeatherPlace>,
    consent: SourceConsentGate,
    unit: TemperatureUnit,
    routeIsCurrent: () -> Boolean,
    client: WeatherClient? = null,
    sharedSession: WeatherSession? = null,
    modifier: Modifier = Modifier,
) {
    val consentStates by consent.states.collectAsState()
    val weatherAccess = consentStates.getValue(JournalSource.WEATHER)
    if (!weatherAccess.enabled || weatherAccess.access == SourceAccess.DISABLED) return
    if (places.isEmpty()) return

    val ownsSession = sharedSession == null
    val session = sharedSession ?: remember(consent, client) { WeatherSession(consent, client ?: WeatherClient()) }
    val state by session.state.collectAsState()
    val scope = rememberCoroutineScope()
    val currentRoute by rememberUpdatedState(routeIsCurrent)
    var selectedPlaceId by remember(day.date, day.zone, places) { mutableStateOf<String?>(null) }
    var activeJob by remember(day.date, day.zone, places) { mutableStateOf<Job?>(null) }

    DisposableEffect(session, day.date, day.zone, places) {
        onDispose {
            activeJob?.cancel()
            activeJob = null
            if (ownsSession) session.close() else session.resetView()
        }
    }

    val placeSelection =
        remember(places, selectedPlaceId) {
            resolveWeatherPlaces(places, selectedPlaceId)
        }

    fun requestWeather(placeId: String? = selectedPlaceId) {
        if (!currentRoute() || activeJob?.isActive == true) return
        consent.refresh()
        val latest = consent.status(JournalSource.WEATHER)
        if (!latest.enabled || latest.access == SourceAccess.DISABLED) {
            session.clearCacheAndHide()
            return
        }
        val launched =
            scope.launch {
                session.load(day.date, day.zone, places, placeId)
            }
        activeJob = launched
        launched.invokeOnCompletion {
            if (activeJob === launched) activeJob = null
        }
    }

    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (state) {
            WeatherState.Hidden, WeatherState.NoLocation -> {
                when (placeSelection) {
                    WeatherPlaceSelection.NoLocation -> {
                        Unit
                    }

                    is WeatherPlaceSelection.Ambiguous -> {
                        WeatherPill(
                            state = WeatherState.AmbiguousPlace(placeSelection.places),
                            unit = unit,
                            onSelectPlace = { chosen ->
                                selectedPlaceId = chosen.id
                                requestWeather(chosen.id)
                            },
                        )
                    }

                    is WeatherPlaceSelection.Single -> {
                        KladdeSecondaryButton(
                            label = stringResource(R.string.weather_show_action),
                            onClick = { requestWeather(placeSelection.place.id) },
                        )
                    }
                }
            }

            is WeatherState.AmbiguousPlace -> {
                WeatherPill(
                    state = state,
                    unit = unit,
                    onSelectPlace = { chosen ->
                        selectedPlaceId = chosen.id
                        requestWeather(chosen.id)
                    },
                )
            }

            is WeatherState.Loaded -> {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    WeatherPill(state = state, unit = unit)
                    BasicText(
                        text = stringResource(R.string.weather_attribution_short, OPEN_METEO_ATTRIBUTION),
                        style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
                    )
                }
            }

            is WeatherState.Loading,
            is WeatherState.MissingData,
            is WeatherState.Offline,
            is WeatherState.Timeout,
            is WeatherState.Throttled,
            is WeatherState.Unavailable,
            -> {
                WeatherPill(
                    state = state,
                    unit = unit,
                    onSelectPlace = { chosen ->
                        selectedPlaceId = chosen.id
                        requestWeather(chosen.id)
                    },
                    onRetry = { requestWeather(selectedPlaceId) },
                )
            }
        }
    }
}
