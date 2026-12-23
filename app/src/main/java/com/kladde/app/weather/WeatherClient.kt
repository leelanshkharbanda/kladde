package com.kladde.app.weather

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Historical weather client backed by Open-Meteo (CC BY 4.0, free non-commercial tier within limits).
 *
 * Endpoints:
 * - Archive API (`https://archive-api.open-meteo.com/v1/archive`) for dates older than 5 days
 *   back to 1940-01-01.
 * - Forecast API (`https://api.open-meteo.com/v1/forecast`) for the recent 5-day window through today.
 *
 * Privacy & retention:
 * - Coordinates are rounded to 0.25° (~28 km at equator) before leaving the device.
 * - Only `start_date`, `end_date`, `daily` series, `timezone=auto`, and `temperature_unit=celsius`
 *   are sent. The journal or device time zone is never transmitted; the provider resolves the
 *   place's local day from the rounded coordinates.
 * - No cookies, HTTP cache, redirects, proxy, auth headers, journal text, routes, or exact entry times.
 * - Open-Meteo may keep server logs containing coordinates for up to 90 days.
 * - Local cache is memory-only (max 64 entries) and cleared on revocation or vault lock.
 * - Attribution: "Weather data by Open-Meteo.com". Terms: https://open-meteo.com/en/terms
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
    suspend fun get(url: HttpUrl): WeatherHttpResponse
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
): HttpUrl? {
    if (request.day.isAfter(today) || request.day.isBefore(OPEN_METEO_EARLIEST_DATE)) return null
    val isRecent = !request.day.isBefore(today.minusDays(RECENT_FORECAST_WINDOW_DAYS))
    val host = if (isRecent) OPEN_METEO_FORECAST_HOST else OPEN_METEO_ARCHIVE_HOST
    val path = if (isRecent) "forecast" else "archive"
    val dayKey = request.day.toString()
    return HttpUrl
        .Builder()
        .scheme("https")
        .host(host)
        .addPathSegment("v1")
        .addPathSegment(path)
        .addQueryParameter("latitude", request.coordinates.formatLatitude())
        .addQueryParameter("longitude", request.coordinates.formatLongitude())
        .addQueryParameter("start_date", dayKey)
        .addQueryParameter("end_date", dayKey)
        .addQueryParameter("daily", "temperature_2m_min,temperature_2m_max,weather_code")
        .addQueryParameter("timezone", "auto")
        .addQueryParameter("temperature_unit", "celsius")
        .build()
}

internal class AndroidWeatherTransport(
    private val client: OkHttpClient = defaultWeatherHttpClient(),
) : WeatherTransport {
    override suspend fun get(url: HttpUrl): WeatherHttpResponse =
        suspendCancellableCoroutine { continuation ->
            val request =
                Request
                    .Builder()
                    .url(url)
                    .header("Accept", "application/json")
                    .header("Accept-Encoding", "identity")
                    .header("User-Agent", "KladdeWeather/1.0")
                    .get()
                    .build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(
                object : Callback {
                    override fun onFailure(
                        call: Call,
                        e: IOException,
                    ) {
                        if (!continuation.isActive) return
                        val failure =
                            when (e) {
                                is SocketTimeoutException -> {
                                    WeatherTransportFailure.TIMEOUT
                                }

                                is InterruptedIOException -> {
                                    WeatherTransportFailure.TIMEOUT
                                }

                                is UnknownHostException, is ConnectException, is NoRouteToHostException -> {
                                    WeatherTransportFailure.OFFLINE
                                }

                                else -> {
                                    WeatherTransportFailure.IO
                                }
                            }
                        continuation.resume(WeatherHttpResponse(code = 0, failure = failure))
                    }

                    override fun onResponse(
                        call: Call,
                        response: Response,
                    ) {
                        if (!continuation.isActive) {
                            response.close()
                            return
                        }
                        val result =
                            try {
                                response.use { incoming ->
                                    if (!incoming.isSuccessful) {
                                        WeatherHttpResponse(code = incoming.code)
                                    } else {
                                        val body = incoming.body ?: return@use WeatherHttpResponse(code = incoming.code)
                                        if (body.contentLength() > MAX_RESPONSE_BYTES) {
                                            return@use WeatherHttpResponse(code = incoming.code)
                                        }
                                        val bytes = body.byteStream().readNBytes(MAX_RESPONSE_BYTES + 1)
                                        if (bytes.isEmpty() || bytes.size > MAX_RESPONSE_BYTES) {
                                            WeatherHttpResponse(code = incoming.code)
                                        } else {
                                            WeatherHttpResponse(
                                                code = incoming.code,
                                                body = bytes.toString(Charsets.UTF_8),
                                            )
                                        }
                                    }
                                }
                            } catch (e: SocketTimeoutException) {
                                WeatherHttpResponse(code = 0, failure = WeatherTransportFailure.TIMEOUT)
                            } catch (_: IOException) {
                                WeatherHttpResponse(code = 0, failure = WeatherTransportFailure.IO)
                            }
                        continuation.resume(result)
                    }
                },
            )
        }

    companion object {
        fun defaultWeatherHttpClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                .proxy(Proxy.NO_PROXY)
                .cookieJar(CookieJar.NO_COOKIES)
                .cache(null)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(4, TimeUnit.SECONDS)
                .callTimeout(6, TimeUnit.SECONDS)
                .build()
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
