package com.kladde.app.weather

import com.kladde.app.consent.JournalSource
import com.kladde.app.network.GuardedGetRequest
import com.kladde.app.network.HttpTransportErrorKind
import com.kladde.app.network.KladdeHttpClient
import com.kladde.app.network.KladdeHttpTransport
import com.kladde.app.network.WebUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Historical weather client backed by Open-Meteo (CC BY 4.0, free non-commercial tier within limits).
 *
 * Privacy & retention:
 * - Coordinates are rounded to 0.25° (~28 km at equator) before leaving the device.
 * - Only `start_date`, `end_date`, `daily` series, `timezone=auto`, and `temperature_unit=celsius`
 *   are sent. The journal or device time zone is never transmitted.
 * - HTTP transport is delegated to `:core-network` [KladdeHttpClient].
 */
internal data class WeatherRequest(
    val day: LocalDate,
    val coordinates: CoarseCoordinates,
)

internal sealed interface WeatherFetchResult {
    data class Ready(
        val weather: HistoricalWeatherDay,
    ) : WeatherFetchResult

    data object MissingData : WeatherFetchResult

    data object Offline : WeatherFetchResult

    data object Timeout : WeatherFetchResult

    data object Throttled : WeatherFetchResult

    data object Unavailable : WeatherFetchResult
}

internal enum class WeatherTransportFailure {
    OFFLINE,
    TIMEOUT,
    IO,
}

internal data class WeatherHttpResponse(
    val code: Int,
    val body: String? = null,
    val failure: WeatherTransportFailure? = null,
)

internal fun interface WeatherTransport {
    suspend fun get(url: WebUrl): WeatherHttpResponse
}

internal const val OPEN_METEO_ARCHIVE_HOST = "archive-api.open-meteo.com"
internal const val OPEN_METEO_FORECAST_HOST = "api.open-meteo.com"
internal const val OPEN_METEO_ATTRIBUTION = "Open-Meteo.com"
internal const val OPEN_METEO_TERMS_URL = "https://open-meteo.com/en/terms"
internal val OPEN_METEO_EARLIEST_DATE: LocalDate = LocalDate.of(1940, 1, 1)
private const val RECENT_FORECAST_WINDOW_DAYS = 5L
private const val MAX_RESPONSE_BYTES = 64 * 1024

internal fun buildOpenMeteoUrl(
    request: WeatherRequest,
    today: LocalDate,
): WebUrl? {
    if (request.day.isAfter(today) || request.day.isBefore(OPEN_METEO_EARLIEST_DATE)) return null
    val isRecent = !request.day.isBefore(today.minusDays(RECENT_FORECAST_WINDOW_DAYS))
    val host = if (isRecent) OPEN_METEO_FORECAST_HOST else OPEN_METEO_ARCHIVE_HOST
    val path = if (isRecent) "forecast" else "archive"
    val dayKey = request.day.toString()
    return WebUrl.https(
        host = host,
        pathSegments = listOf("v1", path),
        queryParameters =
            listOf(
                "latitude" to request.coordinates.formatLatitude(),
                "longitude" to request.coordinates.formatLongitude(),
                "start_date" to dayKey,
                "end_date" to dayKey,
                "daily" to "temperature_2m_min,temperature_2m_max,weather_code",
                "timezone" to "auto",
                "temperature_unit" to "celsius",
            ),
    )
}

internal class AndroidWeatherTransport(
    private val http: KladdeHttpTransport = KladdeHttpClient(),
) : WeatherTransport {
    override suspend fun get(url: WebUrl): WeatherHttpResponse {
        val response =
            http.get(
                GuardedGetRequest(
                    source = JournalSource.WEATHER,
                    url = url,
                    headers =
                        mapOf(
                            "Accept" to "application/json",
                            "Accept-Encoding" to "identity",
                            "User-Agent" to "KladdeWeather/1.0",
                        ),
                    maxBytes = MAX_RESPONSE_BYTES,
                    connectTimeoutSec = 4,
                    readTimeoutSec = 4,
                    callTimeoutSec = 6,
                ),
            )
        return when (response.error) {
            HttpTransportErrorKind.TIMEOUT -> {
                WeatherHttpResponse(code = 0, failure = WeatherTransportFailure.TIMEOUT)
            }

            HttpTransportErrorKind.OFFLINE -> {
                WeatherHttpResponse(code = 0, failure = WeatherTransportFailure.OFFLINE)
            }

            HttpTransportErrorKind.IO, HttpTransportErrorKind.POLICY_REJECTED, HttpTransportErrorKind.CANCELLED -> {
                WeatherHttpResponse(code = 0, failure = WeatherTransportFailure.IO)
            }

            null -> {
                WeatherHttpResponse(
                    code = response.code,
                    body = response.bytes?.toString(Charsets.UTF_8),
                )
            }
        }
    }
}

internal class WeatherClient(
    private val transport: WeatherTransport = AndroidWeatherTransport(),
    private val todayProvider: () -> LocalDate = { LocalDate.now(ZoneOffset.UTC) },
    private val timeoutMs: Long = 6_000L,
) {
    suspend fun fetch(request: WeatherRequest): WeatherFetchResult =
        withContext(Dispatchers.IO) {
            val url =
                buildOpenMeteoUrl(request, todayProvider())
                    ?: return@withContext WeatherFetchResult.MissingData
            val response =
                try {
                    withTimeoutOrNull(timeoutMs) { transport.get(url) }
                        ?: return@withContext WeatherFetchResult.Timeout
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withContext WeatherFetchResult.Unavailable
                }
            when {
                response.failure == WeatherTransportFailure.TIMEOUT -> {
                    WeatherFetchResult.Timeout
                }

                response.failure == WeatherTransportFailure.OFFLINE -> {
                    WeatherFetchResult.Offline
                }

                response.failure == WeatherTransportFailure.IO -> {
                    WeatherFetchResult.Offline
                }

                response.code == 429 || response.code == 503 -> {
                    WeatherFetchResult.Throttled
                }

                response.code == 404 -> {
                    WeatherFetchResult.MissingData
                }

                response.code !in 200..299 -> {
                    WeatherFetchResult.Unavailable
                }

                else -> {
                    val raw = response.body ?: return@withContext WeatherFetchResult.MissingData
                    val parsed =
                        parseHistoricalWeatherDay(raw, request.day, expectedZone = null)
                            ?: return@withContext WeatherFetchResult.MissingData
                    WeatherFetchResult.Ready(parsed)
                }
            }
        }
}
