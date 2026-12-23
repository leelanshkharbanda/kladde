package com.kladde.app.weather

import android.content.Intent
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
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.settings.TemperatureUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/**
 * Synthetic API 37 acceptance tests for K33 [DayWeather].
 * Uses in-memory consent and fake [WeatherTransport]; never touches real journal data or network.
 */
@RunWith(AndroidJUnit4::class)
class DayWeatherAcceptanceTest {
    @get:Rule
    val compose = createComposeRule()

    private val berlin = WeatherPlace("berlin", "Berlin", checkNotNull(CoarseCoordinates.of(52.52, 13.40)))
    private val munich = WeatherPlace("munich", "Munich", checkNotNull(CoarseCoordinates.of(48.14, 11.58)))
    private val kiritimati = WeatherPlace("kiritimati", "Kiritimati", checkNotNull(CoarseCoordinates.of(1.87, -157.36)))
    private val day: LocalDate = LocalDate.of(2026, 11, 1)
    private val today: LocalDate = LocalDate.of(2026, 12, 21)

    @Test
    fun lane1_and_perf_explicitOptInShowsConsistentUnitsAndFeedbackWithin500ms() {
        val requests = AtomicInteger(0)
        val capturedUrls = mutableListOf<String>()
        val unit = mutableStateOf(TemperatureUnit.CELSIUS)
        val gate = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request = DayRequest(day, ZoneId.of("America/New_York"), DayOwnerToken(), 0)
        val client =
            WeatherClient(
                transport = { url ->
                    requests.incrementAndGet()
                    capturedUrls.add(url.toString())
                    WeatherHttpResponse(
                        200,
                        body =
                            """
                            {"timezone":"Europe/Berlin","daily":{
                                "time":["$day"],
                                "temperature_2m_min":[-9.5],
                                "temperature_2m_max":[-1.5],
                                "weather_code":[71]
                            }}
                            """.trimIndent(),
                    )
                },
                todayProvider = { today },
            )

        try {
            compose.setContent {
                KladdeTheme(darkTheme = false) {
                    DayWeather(
                        day = request,
                        places = listOf(berlin),
                        consent = gate,
                        unit = unit.value,
                        routeIsCurrent = { true },
                        client = client,
                    )
                }
            }

            // No speculative request before explicit action.
            assertEquals(0, requests.get())
            val startNs = System.nanoTime()
            compose.onNodeWithText("Show weather").performClick()
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("L -10°C / H -2°C").assertIsDisplayed() }.isSuccess
            }
            val resultMs = (System.nanoTime() - startNs) / 1_000_000L
            assertTrue("Expected feedback/result within 500ms, got ${resultMs}ms", resultMs <= 500L)
            assertEquals(1, requests.get())
            // Unrelated home zone (America/New_York) must never leave the device.
            val url = capturedUrls.single()
            assertTrue("Expected timezone=auto in $url", url.contains("timezone=auto"))
            assertFalse("Home zone leaked in $url", url.contains("New_York"))
            assertTrue("Expected 0.25-deg latitude in $url", url.contains("latitude=52.50"))
            assertTrue("Expected 0.25-deg longitude in $url", url.contains("longitude=13.50"))

            compose.onNodeWithText("Data by Open-Meteo.com").assertIsDisplayed()
            compose.onNodeWithContentDescription("Open-Meteo.com", substring = true).assertIsDisplayed()

            // Unit preference change converts in place without re-fetching.
            compose.runOnUiThread { unit.value = TemperatureUnit.FAHRENHEIT }
            compose.onNodeWithText("L 15°F / H 29°F").assertIsDisplayed()
            assertEquals(1, requests.get())
        } finally {
            gate.close()
        }
    }

    @Test
    fun lane2_negativeTempsDateLineAndInvalidResponseDateHandledThenRecovers() {
        val call = AtomicInteger(0)
        val capturedUrls = mutableListOf<String>()
        val gate = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request = DayRequest(day, ZoneId.of("Pacific/Honolulu"), DayOwnerToken(), 0)
        val client =
            WeatherClient(
                transport = { url ->
                    capturedUrls.add(url.toString())
                    when (call.incrementAndGet()) {
                        // Mismatched response date must be treated as MissingData (never fabricated).
                        1 -> {
                            WeatherHttpResponse(
                                200,
                                body =
                                    """
                                    {"timezone":"Pacific/Kiritimati","daily":{
                                        "time":["2026-11-02"],
                                        "temperature_2m_min":[-12.5],
                                        "temperature_2m_max":[-0.4],
                                        "weather_code":[71]
                                    }}
                                    """.trimIndent(),
                            )
                        }

                        // Next valid call succeeds with date-line zone and negative temps.
                        else -> {
                            WeatherHttpResponse(
                                200,
                                body =
                                    """
                                    {"timezone":"Pacific/Kiritimati","daily":{
                                        "time":["$day"],
                                        "temperature_2m_min":[-12.5],
                                        "temperature_2m_max":[-0.4],
                                        "weather_code":[71]
                                    }}
                                    """.trimIndent(),
                            )
                        }
                    }
                },
                todayProvider = { today },
            )

        try {
            compose.setContent {
                KladdeTheme(darkTheme = false) {
                    DayWeather(
                        day = request,
                        places = listOf(kiritimati),
                        consent = gate,
                        unit = TemperatureUnit.CELSIUS,
                        routeIsCurrent = { true },
                        client = client,
                    )
                }
            }

            compose.onNodeWithText("Show weather").performClick()
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("No weather data for Kiritimati").assertIsDisplayed() }.isSuccess
            }
            assertTrue(capturedUrls.first().contains("timezone=auto"))
            assertFalse(capturedUrls.first().contains("Honolulu"))
            assertFalse(capturedUrls.first().contains("Kiritimati"))
        } finally {
            gate.close()
        }

        // Verify next valid operation succeeds cleanly on a fresh gate/view.
        val gate2 = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request2 = DayRequest(day, ZoneId.of("Pacific/Honolulu"), DayOwnerToken(), 1)
        try {
            compose.waitForIdle()
            val validClient =
                WeatherClient(
                    transport = {
                        WeatherHttpResponse(
                            200,
                            body =
                                """
                                {"timezone":"Pacific/Kiritimati","daily":{
                                    "time":["$day"],
                                    "temperature_2m_min":[-12.5],
                                    "temperature_2m_max":[-0.4],
                                    "weather_code":[71]
                                }}
                                """.trimIndent(),
                        )
                    },
                    todayProvider = { today },
                )
            // Directly confirm WeatherSession recovers with HALF_UP rounding (-12.5 -> -13, -0.4 -> 0).
            val session = WeatherSession(gate2, validClient)
            try {
                val result = runBlocking { session.load(day, request2.zone, listOf(kiritimati)) }
                val loaded = result as WeatherState.Loaded
                val formatted = formatWeatherRange(loaded.weather, TemperatureUnit.CELSIUS)
                assertEquals(-13, formatted.low)
                assertEquals(0, formatted.high)
            } finally {
                session.close()
            }
        } finally {
            gate2.close()
        }
    }

    @Test
    fun lane3_revokeConsentMidFetchClearsUiAndPreventsStalePublish() {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val gate = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request = DayRequest(day, ZoneId.of("Europe/Berlin"), DayOwnerToken(), 0)
        val client =
            WeatherClient(
                transport = {
                    started.complete(Unit)
                    release.await()
                    WeatherHttpResponse(
                        200,
                        body =
                            """
                            {"timezone":"Europe/Berlin","daily":{
                                "time":["$day"],
                                "temperature_2m_min":[2.0],
                                "temperature_2m_max":[8.0],
                                "weather_code":[0]
                            }}
                            """.trimIndent(),
                    )
                },
                todayProvider = { today },
            )

        try {
            compose.setContent {
                KladdeTheme(darkTheme = false) {
                    DayWeather(
                        day = request,
                        places = listOf(berlin),
                        consent = gate,
                        unit = TemperatureUnit.CELSIUS,
                        routeIsCurrent = { true },
                        client = client,
                    )
                }
            }

            compose.onNodeWithText("Show weather").performClick()
            runBlocking {
                started.await()
                gate.setEnabled(JournalSource.WEATHER, false)
                release.complete(Unit)
            }
            compose.waitForIdle()
            compose.onNodeWithText("L 2°C / H 8°C").assertDoesNotExist()
            compose.onNodeWithText("Show weather").assertDoesNotExist()
        } finally {
            gate.close()
        }
    }

    @Test
    fun lane4_lane5_darkModeLargeTextAndTalkBackDescription() {
        val gate = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request = DayRequest(day, ZoneId.of("Europe/Berlin"), DayOwnerToken(), 0)
        val client =
            WeatherClient(
                transport = {
                    WeatherHttpResponse(
                        200,
                        body =
                            """
                            {"timezone":"Europe/Berlin","daily":{
                                "time":["$day"],
                                "temperature_2m_min":[4.0],
                                "temperature_2m_max":[11.0],
                                "weather_code":[3]
                            }}
                            """.trimIndent(),
                    )
                },
                todayProvider = { today },
            )
        try {
            compose.setContent {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.6f)) {
                    KladdeTheme(darkTheme = true) {
                        DayWeather(
                            day = request,
                            places = listOf(berlin),
                            consent = gate,
                            unit = TemperatureUnit.CELSIUS,
                            routeIsCurrent = { true },
                            client = client,
                        )
                    }
                }
            }
            compose.onNodeWithText("Show weather").performClick()
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("L 4°C / H 11°C").assertIsDisplayed() }.isSuccess
            }
            compose
                .onNodeWithContentDescription(
                    "Weather for Berlin: Cloudy, low 4°C, high 11°C. Data by Open-Meteo.com.",
                ).assertIsDisplayed()
        } finally {
            gate.close()
        }
    }

    @Test
    fun lane6_homeInterruptionAndForegroundReturnClearsThenRestoresConsent() {
        val gate = openGate(setOf(JournalSource.WEATHER)) { SourceAccess.READY }
        val request = DayRequest(day, ZoneId.of("Europe/Berlin"), DayOwnerToken(), 0)
        val client =
            WeatherClient(
                transport = {
                    WeatherHttpResponse(
                        200,
                        body =
                            """
                            {"timezone":"Europe/Berlin","daily":{
                                "time":["$day"],
                                "temperature_2m_min":[5.0],
                                "temperature_2m_max":[12.0],
                                "weather_code":[0]
                            }}
                            """.trimIndent(),
                    )
                },
                todayProvider = { today },
            )
        try {
            compose.setContent {
                KladdeTheme {
                    DayWeather(
                        day = request,
                        places = listOf(berlin),
                        consent = gate,
                        unit = TemperatureUnit.CELSIUS,
                        routeIsCurrent = { true },
                        client = client,
                    )
                }
            }
            compose.onNodeWithText("Show weather").performClick()
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("L 5°C / H 12°C").assertIsDisplayed() }.isSuccess
            }

            // Simulate Home / backgrounding: gate leaves foreground, weather hides immediately.
            gate.setForeground(false)
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.context.startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            // Bring the Compose test activity back to foreground before asserting resumed state.
            instrumentation.uiAutomation
                .executeShellCommand(
                    "am start -a android.intent.action.MAIN -n ${instrumentation.targetContext.packageName}/androidx.activity.ComponentActivity --activity-reorder-to-front",
                ).close()
            gate.setForeground(true)
            compose.waitUntil(timeoutMillis = 3_000) {
                runCatching { compose.onNodeWithText("Show weather").assertIsDisplayed() }.isSuccess
            }
            compose.onNodeWithText("L 5°C / H 12°C").assertDoesNotExist()
        } finally {
            gate.close()
        }
    }

    @Test
    fun lane7_lane8_lane9_disabledOfflineAmbiguousPlacesAndDoubleTapGuard() {
        val requests = AtomicInteger(0)
        var online = false
        val gate =
            openGate(emptySet()) {
                if (online) SourceAccess.READY else SourceAccess.UNAVAILABLE
            }
        val request = DayRequest(day, ZoneId.of("Europe/Berlin"), DayOwnerToken(), 0)
        val hold = CompletableDeferred<Unit>()
        val client =
            WeatherClient(
                transport = {
                    requests.incrementAndGet()
                    hold.await()
                    WeatherHttpResponse(429)
                },
                todayProvider = { today },
            )

        try {
            compose.setContent {
                val base = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 1.5f)) {
                    KladdeTheme(darkTheme = true) {
                        DayWeather(
                            day = request,
                            places = listOf(berlin, munich),
                            consent = gate,
                            unit = TemperatureUnit.CELSIUS,
                            routeIsCurrent = { true },
                            client = client,
                        )
                    }
                }
            }

            // Lane 8: Disabled and offline => hidden, zero requests.
            compose.onNodeWithText("Show weather").assertDoesNotExist()
            compose.onNodeWithText("Choose place for weather").assertDoesNotExist()
            assertEquals(0, requests.get())

            // Lane 9: Enable while offline with two places; owner picks Munich, stays visible with no temp/call.
            runBlocking { gate.setEnabled(JournalSource.WEATHER, true) }
            compose.waitForIdle()
            compose.onNodeWithText("Choose place for weather").assertIsDisplayed()
            compose.onNodeWithText("Munich").performClick()
            compose.onNodeWithText("Offline · Munich").assertIsDisplayed()
            assertEquals(0, requests.get())

            // Lane 7: Come online (invalidation clears stale Offline state, preserving selected Munich)
            // and invoke Show weather twice before recomposition; only one request is dispatched.
            online = true
            gate.refresh()
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("Show weather").assertIsDisplayed() }.isSuccess
            }
            val startAction =
                compose
                    .onNodeWithText("Show weather")
                    .fetchSemanticsNode()
                    .config[androidx.compose.ui.semantics.SemanticsActions.OnClick]
                    .action!!
            compose.runOnUiThread {
                startAction()
                startAction()
            }
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("Loading weather for Munich").assertIsDisplayed() }.isSuccess
            }
            assertEquals(1, requests.get())
            hold.complete(Unit)
            compose.waitUntil(timeoutMillis = 2_000) {
                runCatching { compose.onNodeWithText("Weather temporarily limited · Munich").assertIsDisplayed() }.isSuccess
            }
        } finally {
            gate.close()
        }
    }

    private fun openGate(
        initial: Set<JournalSource>,
        access: (JournalSource) -> SourceAccess,
    ): SourceConsentGate =
        runBlocking {
            SourceConsentGate.open(MemoryConsentStore(initial), access).also { it.setForeground(true) }
        }

    private class MemoryConsentStore(
        initial: Set<JournalSource>,
    ) : SourceConsentStore {
        private val enabled = initial.toMutableSet()

        override suspend fun enabled(): Set<JournalSource> = enabled.toSet()

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) {
            if (enabled) this.enabled.add(source) else this.enabled.remove(source)
        }
    }
}
