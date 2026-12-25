package com.kladde.app.weather

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.network.WebUrl
import com.kladde.app.settings.TemperatureUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
class WeatherContractTest {
    private val berlinCoords = checkNotNull(CoarseCoordinates.of(52.520008, 13.404954))
    private val munichCoords = checkNotNull(CoarseCoordinates.of(48.135125, 11.581981))
    private val berlinPlace = WeatherPlace("berlin", "Berlin", berlinCoords)
    private val munichPlace = WeatherPlace("munich", "Munich", munichCoords)

    @Test
    fun matchesTheSavedCivilDayAndZoneWithoutInventingMissingWeather() {
        val zone = ZoneId.of("America/Los_Angeles")
        val day = LocalDate.of(2026, 11, 1)
        val archive =
            """
            {"timezone":"America/Los_Angeles","daily":{
                "time":["2026-10-31","2026-11-01","2026-11-02"],
                "temperature_2m_min":[-9.5,0,1],"temperature_2m_max":[-1,0,6],"weather_code":[71,null,0]
            }}
            """.trimIndent()
        assertEquals(HistoricalWeatherDay(0.0, 0.0, null), parseHistoricalWeatherDay(archive, day, zone))
        assertEquals(HistoricalWeatherDay(-9.5, -1.0, 71), parseHistoricalWeatherDay(archive, day.minusDays(1), zone))
        assertEquals(HistoricalWeatherDay(1.0, 6.0, 0), parseHistoricalWeatherDay(archive, day.plusDays(1), zone))
        assertNull(parseHistoricalWeatherDay(archive, day.plusDays(2), zone))
        assertNull(parseHistoricalWeatherDay(archive, day, ZoneOffset.UTC))
        assertNull(parseHistoricalWeatherDay(archive.replace("\"timezone\":\"America/Los_Angeles\",", ""), day, null))
        assertNull(parseHistoricalWeatherDay(archive.replace("America/Los_Angeles", "Not/A_Zone"), day, null))
        assertNull(parseHistoricalWeatherDay(archive.replace("[-9.5,0,1]", "[-9.5,null,1]"), day, zone))
        assertNull(parseHistoricalWeatherDay(archive.replace("2026-11-02", "2026-11-01"), day, zone))
        assertNull(parseHistoricalWeatherDay("not-json", day, zone))
        assertNull(parseHistoricalWeatherDay(archive.replace("[-9.5,0,1]", "[10,0,1]"), day.minusDays(1), zone))

        // Provider-resolved local zone (timezone=auto) accepts valid IANA zones including UTC and date line.
        assertEquals(HistoricalWeatherDay(0.0, 0.0, null), parseHistoricalWeatherDay(archive, day))
        val utcArchive = archive.replace("America/Los_Angeles", "UTC")
        assertEquals(HistoricalWeatherDay(0.0, 0.0, null), parseHistoricalWeatherDay(utcArchive, day))
        val kiritimatiArchive = archive.replace("America/Los_Angeles", "Pacific/Kiritimati")
        assertEquals(HistoricalWeatherDay(0.0, 0.0, null), parseHistoricalWeatherDay(kiritimatiArchive, day))
        val honoluluArchive = archive.replace("America/Los_Angeles", "Pacific/Honolulu")
        assertEquals(HistoricalWeatherDay(0.0, 0.0, null), parseHistoricalWeatherDay(honoluluArchive, day))
    }

    @Test
    fun roundsNegativeTemperaturesAndConvertsUnitsConsistently() {
        assertEquals(-1, roundTemperature(-0.5, TemperatureUnit.CELSIUS))
        assertEquals(0, roundTemperature(-0.4, TemperatureUnit.CELSIUS))
        assertEquals(0, roundTemperature(-0.0, TemperatureUnit.CELSIUS))
        assertEquals(-40, roundTemperature(-40.0, TemperatureUnit.FAHRENHEIT))
        assertEquals(32, roundTemperature(0.0, TemperatureUnit.FAHRENHEIT))
        assertEquals(15, roundTemperature(-9.5, TemperatureUnit.FAHRENHEIT))

        val day = HistoricalWeatherDay(lowC = -9.5, highC = -1.5, conditionCode = 71)
        assertEquals(
            FormattedWeatherRange(low = -10, high = -2, unitSymbol = "°C", condition = WeatherCondition.SNOW),
            formatWeatherRange(day, TemperatureUnit.CELSIUS),
        )
        assertEquals(
            FormattedWeatherRange(low = 15, high = 29, unitSymbol = "°F", condition = WeatherCondition.SNOW),
            formatWeatherRange(day, TemperatureUnit.FAHRENHEIT),
        )
    }

    @Test
    fun roundsCoordinatesToQuarterDegreeAndNormalizesNegativeZero() {
        val nearZero = checkNotNull(CoarseCoordinates.of(-0.04, 0.04))
        assertEquals("0.00", nearZero.formatLatitude())
        assertEquals("0.00", nearZero.formatLongitude())
        assertEquals("52.50", berlinCoords.formatLatitude())
        assertEquals("13.50", berlinCoords.formatLongitude())
        assertEquals("48.25", munichCoords.formatLatitude())
        assertEquals("11.50", munichCoords.formatLongitude())
        assertNull(CoarseCoordinates.of(90.1, 0.0))
        assertNull(CoarseCoordinates.of(0.0, -180.1))
        assertNull(CoarseCoordinates.of(Double.NaN, 13.0))

        val place = checkNotNull(weatherPlaceFromEntity("entry-1", "  Home  ", 525200080, 134049540))
        assertEquals("entry-1", place.id)
        assertEquals("Home", place.label)
        assertEquals(berlinCoords, place.coordinates)
        assertNull(weatherPlaceFromEntity("entry-2", "No coords", null, 134049540))
    }

    @Test
    fun resolvesSingleAndAmbiguousPlacesWithoutFabricatingSelection() {
        assertEquals(WeatherPlaceSelection.NoLocation, resolveWeatherPlaces(emptyList()))
        assertEquals(WeatherPlaceSelection.Single(berlinPlace), resolveWeatherPlaces(listOf(berlinPlace)))

        val duplicate = WeatherPlace("berlin-2", "Mitte", berlinCoords)
        assertEquals(
            WeatherPlaceSelection.Single(berlinPlace),
            resolveWeatherPlaces(listOf(berlinPlace, duplicate)),
        )
        assertEquals(
            WeatherPlaceSelection.Ambiguous(listOf(berlinPlace, munichPlace)),
            resolveWeatherPlaces(listOf(berlinPlace, munichPlace)),
        )
        assertEquals(
            WeatherPlaceSelection.Single(munichPlace),
            resolveWeatherPlaces(listOf(berlinPlace, munichPlace), selectedPlaceId = "munich"),
        )
    }

    @Test
    fun buildsMinimalHttpsUrlsWithTimezoneAutoAndRejectsOutOfRangeDates() {
        val today = LocalDate.of(2026, 12, 21)

        assertNull(buildOpenMeteoUrl(WeatherRequest(today.plusDays(1), berlinCoords), today))
        assertNull(buildOpenMeteoUrl(WeatherRequest(OPEN_METEO_EARLIEST_DATE.minusDays(1), berlinCoords), today))

        val recentUrl =
            checkNotNull(
                buildOpenMeteoUrl(WeatherRequest(today.minusDays(2), berlinCoords), today),
            )
        assertEquals("https", recentUrl.scheme)
        assertEquals(OPEN_METEO_FORECAST_HOST, recentUrl.host)
        assertEquals("/v1/forecast", recentUrl.encodedPath)
        assertEquals("52.50", recentUrl.queryParameter("latitude"))
        assertEquals("13.50", recentUrl.queryParameter("longitude"))
        assertEquals(today.minusDays(2).toString(), recentUrl.queryParameter("start_date"))
        assertEquals(today.minusDays(2).toString(), recentUrl.queryParameter("end_date"))
        assertEquals("auto", recentUrl.queryParameter("timezone"))
        assertEquals("celsius", recentUrl.queryParameter("temperature_unit"))
        assertEquals(
            setOf("latitude", "longitude", "start_date", "end_date", "daily", "timezone", "temperature_unit"),
            recentUrl.queryParameterNames,
        )

        val archiveUrl =
            checkNotNull(
                buildOpenMeteoUrl(WeatherRequest(today.minusDays(10), berlinCoords), today),
            )
        assertEquals(OPEN_METEO_ARCHIVE_HOST, archiveUrl.host)
        assertEquals("/v1/archive", archiveUrl.encodedPath)
        assertEquals("auto", archiveUrl.queryParameter("timezone"))
    }

    @Test
    fun neverTransmitsUnrelatedHomeZoneOrUtcAndResolvesDateLineResponses() =
        runTest {
            val today = LocalDate.of(2026, 12, 21)
            val day = today.minusDays(14)
            val captured = mutableListOf<WebUrl>()
            val kiritimati = checkNotNull(CoarseCoordinates.of(1.87, -157.36))
            val client =
                WeatherClient(
                    transport = { url ->
                        captured.add(url)
                        val zoneName =
                            when (captured.size) {
                                1 -> "Europe/Berlin"
                                2 -> "UTC"
                                else -> "Pacific/Kiritimati"
                            }
                        WeatherHttpResponse(
                            200,
                            body =
                                """
                                {"timezone":"$zoneName","daily":{
                                    "time":["$day"],
                                    "temperature_2m_min":[3.0],
                                    "temperature_2m_max":[9.0],
                                    "weather_code":[1]
                                }}
                                """.trimIndent(),
                        )
                    },
                    todayProvider = { today },
                )

            // Caller's home zone is unrelated (America/New_York); outgoing query uses timezone=auto only.
            val store = MemoryConsentStore()
            val gate = SourceConsentGate.open(store) { SourceAccess.READY }
            gate.setForeground(true)
            assertTrue(gate.setEnabled(JournalSource.WEATHER, true))
            val session = WeatherSession(gate, client)
            try {
                val loadedBerlin = session.load(day, ZoneId.of("America/New_York"), listOf(berlinPlace))
                assertEquals(WeatherState.Loaded(berlinPlace, HistoricalWeatherDay(3.0, 9.0, 1)), loadedBerlin)
                assertEquals("auto", captured[0].queryParameter("timezone"))
                assertTrue(!captured[0].toString().contains("New_York"))
                assertTrue(!captured[0].toString().contains("Berlin"))

                // UTC-resolved place succeeds with timezone=auto.
                val utcPlace = WeatherPlace("utc-cell", "Atlantic", checkNotNull(CoarseCoordinates.of(0.0, 0.0)))
                val loadedUtc = session.load(day, ZoneOffset.UTC, listOf(utcPlace))
                assertEquals(WeatherState.Loaded(utcPlace, HistoricalWeatherDay(3.0, 9.0, 1)), loadedUtc)
                assertEquals("auto", captured[1].queryParameter("timezone"))

                // International date-line place (Pacific/Kiritimati, UTC+14) viewed from Honolulu (UTC-10).
                val linePlace = WeatherPlace("kiritimati", "Kiritimati", kiritimati)
                val loadedLine = session.load(day, ZoneId.of("Pacific/Honolulu"), listOf(linePlace))
                assertEquals(WeatherState.Loaded(linePlace, HistoricalWeatherDay(3.0, 9.0, 1)), loadedLine)
                assertEquals("auto", captured[2].queryParameter("timezone"))
                assertTrue(!captured[2].toString().contains("Honolulu"))
                assertTrue(!captured[2].toString().contains("Kiritimati"))
            } finally {
                session.close()
                gate.close()
            }
        }

    @Test
    fun classifiesOfflineTimeoutThrottledAndMissingDataSeparately() =
        runTest {
            val today = LocalDate.of(2026, 12, 21)
            val request = WeatherRequest(today.minusDays(10), berlinCoords)

            val offline =
                WeatherClient(
                    transport = { WeatherHttpResponse(0, failure = WeatherTransportFailure.OFFLINE) },
                    todayProvider = { today },
                )
            assertEquals(WeatherFetchResult.Offline, offline.fetch(request))

            val timeout =
                WeatherClient(
                    transport = {
                        delay(500)
                        WeatherHttpResponse(200, body = "{}")
                    },
                    todayProvider = { today },
                    timeoutMs = 20,
                )
            assertEquals(WeatherFetchResult.Timeout, timeout.fetch(request))

            val throttled =
                WeatherClient(
                    transport = { WeatherHttpResponse(429) },
                    todayProvider = { today },
                )
            assertEquals(WeatherFetchResult.Throttled, throttled.fetch(request))

            val missing =
                WeatherClient(
                    transport = { WeatherHttpResponse(404) },
                    todayProvider = { today },
                )
            assertEquals(WeatherFetchResult.MissingData, missing.fetch(request))

            val unavailable =
                WeatherClient(
                    transport = { WeatherHttpResponse(500) },
                    todayProvider = { today },
                )
            assertEquals(WeatherFetchResult.Unavailable, unavailable.fetch(request))
        }

    @Test
    fun enforcesConsentAndLocationBeforeRequestAndClearsCacheOnMidFetchRevocation() =
        runTest {
            val store = MemoryConsentStore()
            var access = SourceAccess.READY
            val gate =
                SourceConsentGate.open(store) { source ->
                    if (source == JournalSource.WEATHER) access else SourceAccess.UNAVAILABLE
                }
            gate.setForeground(true)

            val requestedUrls = mutableListOf<WebUrl>()
            val zone = ZoneId.of("Europe/Berlin")
            val today = LocalDate.of(2026, 12, 21)
            val day = today.minusDays(10)
            val body =
                """
                {"timezone":"Europe/Berlin","daily":{
                    "time":["$day"],
                    "temperature_2m_min":[-2.5],
                    "temperature_2m_max":[4.5],
                    "weather_code":[3]
                }}
                """.trimIndent()

            var hold: CompletableDeferred<Unit>? = null
            val started = CompletableDeferred<Unit>()
            val client =
                WeatherClient(
                    transport = { url ->
                        requestedUrls.add(url)
                        hold?.let { deferred ->
                            started.complete(Unit)
                            deferred.await()
                        }
                        WeatherHttpResponse(200, body = body)
                    },
                    todayProvider = { today },
                )

            val session = WeatherSession(gate, client)
            try {
                // Disabled: no request occurs.
                assertEquals(WeatherState.Hidden, session.load(day, zone, listOf(berlinPlace)))
                assertTrue(requestedUrls.isEmpty())

                // Enable weather consent.
                assertTrue(gate.setEnabled(JournalSource.WEATHER, true))

                // No location: no request occurs.
                assertEquals(WeatherState.NoLocation, session.load(day, zone, emptyList()))
                assertTrue(requestedUrls.isEmpty())

                // Ambiguous place: no request occurs until owner picks one.
                assertEquals(
                    WeatherState.AmbiguousPlace(listOf(berlinPlace, munichPlace)),
                    session.load(day, zone, listOf(berlinPlace, munichPlace)),
                )
                assertTrue(requestedUrls.isEmpty())

                // Offline access: selected place stays visible, no request occurs.
                access = SourceAccess.UNAVAILABLE
                assertEquals(WeatherState.Offline(berlinPlace), session.load(day, zone, listOf(berlinPlace)))
                assertTrue(requestedUrls.isEmpty())

                // Online authorized fetch succeeds and is cached.
                access = SourceAccess.READY
                gate.refresh()
                val expected = WeatherState.Loaded(berlinPlace, HistoricalWeatherDay(-2.5, 4.5, 3))
                assertEquals(expected, session.load(day, zone, listOf(berlinPlace)))
                assertEquals(expected, session.load(day, zone, listOf(berlinPlace)))
                assertEquals(1, requestedUrls.size)

                // Revoke consent mid-fetch: cache cleared, no stale weather published.
                val midFetchGate = CompletableDeferred<Unit>()
                hold = midFetchGate
                val nextDay = day.minusDays(1)
                val fetchJob = async { session.load(nextDay, zone, listOf(berlinPlace)) }
                started.await()
                assertTrue(gate.setEnabled(JournalSource.WEATHER, false))
                midFetchGate.complete(Unit)
                assertEquals(WeatherState.Hidden, fetchJob.await())
                assertEquals(WeatherState.Hidden, session.state.value)
            } finally {
                session.close()
                gate.close()
            }
        }

    private class MemoryConsentStore : SourceConsentStore {
        private val enabled = mutableSetOf<JournalSource>()

        override suspend fun enabled(): Set<JournalSource> = enabled.toSet()

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) {
            if (enabled) this.enabled.add(source) else this.enabled.remove(source)
        }
    }
}
