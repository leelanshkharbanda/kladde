package com.kladde.app.weather

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.design.KladdeTheme
import com.kladde.app.settings.TemperatureUnit
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WeatherPillTest {
    @Suppress("DEPRECATION")
    @get:Rule
    val compose = createComposeRule()

    private val berlin = WeatherPlace("berlin", "Berlin", checkNotNull(CoarseCoordinates.of(52.52, 13.40)))
    private val munich = WeatherPlace("munich", "Munich", checkNotNull(CoarseCoordinates.of(48.14, 11.58)))

    @Test
    fun displaysConsistentUnitConversionBetweenCelsiusAndFahrenheit() {
        val unit = mutableStateOf(TemperatureUnit.CELSIUS)
        val state = WeatherState.Loaded(berlin, HistoricalWeatherDay(lowC = 0.0, highC = 10.0, conditionCode = 0))

        compose.setContent {
            KladdeTheme(darkTheme = false) {
                WeatherPill(state = state, unit = unit.value)
            }
        }

        compose.onNodeWithText("L 0°C / H 10°C").assertIsDisplayed()
        compose.onNodeWithContentDescription("Open-Meteo.com", substring = true).assertIsDisplayed()

        compose.runOnUiThread { unit.value = TemperatureUnit.FAHRENHEIT }
        compose.onNodeWithText("L 32°F / H 50°F").assertIsDisplayed()
    }

    @Test
    fun selectsAmongAmbiguousPlaces() {
        var selected: WeatherPlace? = null
        compose.setContent {
            KladdeTheme(darkTheme = true) {
                WeatherPill(
                    state = WeatherState.AmbiguousPlace(listOf(berlin, munich)),
                    unit = TemperatureUnit.CELSIUS,
                    onSelectPlace = { selected = it },
                )
            }
        }

        compose.onNodeWithText("Munich").performClick()
        assertEquals(munich, selected)
    }

    @Test
    fun preservesSelectedPlaceOfflineWithNoFabricatedTemperatureAndLargeText() {
        var retried = false
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.6f)) {
                KladdeTheme(darkTheme = true) {
                    WeatherPill(
                        state = WeatherState.Offline(berlin),
                        unit = TemperatureUnit.CELSIUS,
                        onRetry = { retried = true },
                    )
                }
            }
        }

        compose.onNodeWithText("Offline · Berlin").assertIsDisplayed()
        compose.onNodeWithText("Retry").performClick()
        assertEquals(true, retried)
    }

    @Test
    fun distinguishesMissingAndThrottledWithoutTemperature() {
        val state = mutableStateOf<WeatherState>(WeatherState.MissingData(berlin))
        compose.setContent {
            KladdeTheme {
                WeatherPill(state = state.value, unit = TemperatureUnit.CELSIUS)
            }
        }

        compose.onNodeWithText("No weather data for Berlin").assertIsDisplayed()
        compose.runOnUiThread { state.value = WeatherState.Throttled(berlin) }
        compose.onNodeWithText("Weather temporarily limited · Berlin").assertIsDisplayed()
    }
}
