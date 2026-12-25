package com.kladde.app.weather

import com.kladde.app.R
import com.kladde.app.settings.TemperatureUnit
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

internal data class HistoricalWeatherDay(
    val lowC: Double,
    val highC: Double,
    val conditionCode: Int?,
)

/**
 * Coarse coordinates rounded to the nearest 0.25° grid (~28 km at the equator), matching
 * Open-Meteo's ERA5 historical archive resolution.
 * Requests never send exact entry coordinates, routes, timestamps, journal text, or people.
 */
@ConsistentCopyVisibility
internal data class CoarseCoordinates private constructor(
    val latitude: Double,
    val longitude: Double,
) {
    fun formatLatitude(): String = String.format(Locale.US, "%.2f", latitude)

    fun formatLongitude(): String = String.format(Locale.US, "%.2f", longitude)

    companion object {
        fun of(
            latitude: Double,
            longitude: Double,
        ): CoarseCoordinates? {
            if (!latitude.isFinite() || !longitude.isFinite()) return null
            if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
            val coarseLat = roundQuarterDegree(latitude, 90.0)
            val coarseLon = roundQuarterDegree(longitude, 180.0)
            return CoarseCoordinates(coarseLat, coarseLon)
        }

        fun fromE7(
            latE7: Int?,
            lonE7: Int?,
        ): CoarseCoordinates? {
            if (latE7 == null || lonE7 == null) return null
            return of(latE7 / 1e7, lonE7 / 1e7)
        }

        private fun roundQuarterDegree(
            value: Double,
            limit: Double,
        ): Double {
            val steps =
                BigDecimal
                    .valueOf(value)
                    .multiply(BigDecimal.valueOf(4))
                    .setScale(0, RoundingMode.HALF_UP)
                    .toDouble()
            val rounded = (steps / 4.0).coerceIn(-limit, limit)
            return if (rounded == 0.0) 0.0 else rounded
        }
    }
}

internal fun weatherPlaceFromEntity(
    entryId: String,
    label: String?,
    latE7: Int?,
    lonE7: Int?,
): WeatherPlace? {
    val coords = CoarseCoordinates.fromE7(latE7, lonE7) ?: return null
    val display =
        label?.trim()?.takeIf(String::isNotEmpty)
            ?: "${coords.formatLatitude()}, ${coords.formatLongitude()}"
    return WeatherPlace(id = entryId, label = display, coordinates = coords)
}

internal data class WeatherPlace(
    val id: String,
    val label: String,
    val coordinates: CoarseCoordinates,
)

internal sealed interface WeatherPlaceSelection {
    data object NoLocation : WeatherPlaceSelection

    data class Single(
        val place: WeatherPlace,
    ) : WeatherPlaceSelection

    data class Ambiguous(
        val places: List<WeatherPlace>,
    ) : WeatherPlaceSelection
}

internal fun resolveWeatherPlaces(
    candidates: List<WeatherPlace>,
    selectedPlaceId: String? = null,
): WeatherPlaceSelection {
    if (candidates.isEmpty()) return WeatherPlaceSelection.NoLocation
    val unique = candidates.distinctBy { it.coordinates }
    if (selectedPlaceId != null) {
        unique.firstOrNull { it.id == selectedPlaceId }?.let { return WeatherPlaceSelection.Single(it) }
    }
    return if (unique.size == 1) {
        WeatherPlaceSelection.Single(unique.first())
    } else {
        WeatherPlaceSelection.Ambiguous(unique)
    }
}

internal enum class WeatherCondition(
    val labelRes: Int,
) {
    CLEAR(R.string.weather_condition_clear),
    PARTLY_CLOUDY(R.string.weather_condition_partly_cloudy),
    CLOUDY(R.string.weather_condition_cloudy),
    FOG(R.string.weather_condition_fog),
    DRIZZLE(R.string.weather_condition_drizzle),
    RAIN(R.string.weather_condition_rain),
    SHOWERS(R.string.weather_condition_showers),
    SNOW(R.string.weather_condition_snow),
    THUNDERSTORM(R.string.weather_condition_thunderstorm),
    UNKNOWN(R.string.weather_condition_unknown),
}

internal fun weatherConditionForCode(code: Int?): WeatherCondition =
    when (code) {
        0 -> WeatherCondition.CLEAR
        1, 2 -> WeatherCondition.PARTLY_CLOUDY
        3 -> WeatherCondition.CLOUDY
        45, 48 -> WeatherCondition.FOG
        51, 53, 55, 56, 57 -> WeatherCondition.DRIZZLE
        61, 63, 65, 66, 67 -> WeatherCondition.RAIN
        71, 73, 75, 77, 85, 86 -> WeatherCondition.SNOW
        80, 81, 82 -> WeatherCondition.SHOWERS
        95, 96, 99 -> WeatherCondition.THUNDERSTORM
        else -> WeatherCondition.UNKNOWN
    }

internal data class FormattedWeatherRange(
    val low: Int,
    val high: Int,
    val unitSymbol: String,
    val condition: WeatherCondition,
)

internal fun celsiusToFahrenheit(tempC: Double): Double = tempC * 9.0 / 5.0 + 32.0

internal fun roundTemperature(
    tempC: Double,
    unit: TemperatureUnit,
): Int {
    val converted =
        when (unit) {
            TemperatureUnit.CELSIUS -> tempC
            TemperatureUnit.FAHRENHEIT -> celsiusToFahrenheit(tempC)
        }
    val rounded = BigDecimal.valueOf(converted).setScale(0, RoundingMode.HALF_UP).intValueExact()
    return if (rounded == 0) 0 else rounded
}

internal fun formatWeatherRange(
    day: HistoricalWeatherDay,
    unit: TemperatureUnit,
): FormattedWeatherRange {
    val symbol =
        when (unit) {
            TemperatureUnit.CELSIUS -> "°C"
            TemperatureUnit.FAHRENHEIT -> "°F"
        }
    return FormattedWeatherRange(
        low = roundTemperature(day.lowC, unit),
        high = roundTemperature(day.highC, unit),
        unitSymbol = symbol,
        condition = weatherConditionForCode(day.conditionCode),
    )
}

internal fun parseHistoricalWeatherDay(
    raw: String,
    requestedDay: LocalDate,
    expectedZone: ZoneId? = null,
): HistoricalWeatherDay? {
    val response =
        try {
            archiveJson.decodeFromString<ArchiveWeatherEnvelope>(raw)
        } catch (_: SerializationException) {
            return null
        }
    val responseZone =
        try {
            ZoneId.of(response.timezone ?: return null)
        } catch (_: DateTimeException) {
            return null
        }
    if (expectedZone != null && responseZone.normalized() != expectedZone.normalized()) return null
    val daily = response.daily ?: return null
    val key = requestedDay.toString()
    val index = daily.time.indexOf(key)
    if (index < 0 || index != daily.time.lastIndexOf(key)) return null
    val low = daily.lows.getOrNull(index) ?: return null
    val high = daily.highs.getOrNull(index) ?: return null
    if (!low.isFinite() || !high.isFinite() || low > high) return null
    return HistoricalWeatherDay(low, high, daily.codes.getOrNull(index))
}

@Serializable
private data class ArchiveWeatherEnvelope(
    val timezone: String? = null,
    val daily: ArchiveWeatherSeries? = null,
)

@Serializable
private data class ArchiveWeatherSeries(
    val time: List<String> = emptyList(),
    @SerialName("temperature_2m_min") val lows: List<Double?> = emptyList(),
    @SerialName("temperature_2m_max") val highs: List<Double?> = emptyList(),
    @SerialName("weather_code") val codes: List<Int?> = emptyList(),
)

private val archiveJson = Json { ignoreUnknownKeys = true }
