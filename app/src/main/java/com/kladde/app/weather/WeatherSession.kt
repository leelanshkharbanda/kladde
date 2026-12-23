package com.kladde.app.weather

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.time.LocalDate
import java.time.ZoneId

internal sealed interface WeatherState {
    data object Hidden : WeatherState

    data object NoLocation : WeatherState

    data class AmbiguousPlace(
        val places: List<WeatherPlace>,
    ) : WeatherState

    data class Loading(
        val place: WeatherPlace,
    ) : WeatherState

    data class Loaded(
        val place: WeatherPlace,
        val weather: HistoricalWeatherDay,
    ) : WeatherState

    data class MissingData(
        val place: WeatherPlace,
    ) : WeatherState

    data class Offline(
        val place: WeatherPlace,
    ) : WeatherState

    data class Timeout(
        val place: WeatherPlace,
    ) : WeatherState

    data class Throttled(
        val place: WeatherPlace,
    ) : WeatherState

    data class Unavailable(
        val place: WeatherPlace,
    ) : WeatherState
}

private data class WeatherCacheKey(
    val day: LocalDate,
    val coordinates: CoarseCoordinates,
)

/**
 * Consent-gated historical weather session with a disposable in-memory cache.
 *
 * K26 integration:
 * - Construct once per unlocked vault session with `binding.sourceConsent` and register as a
 *   resource on `binding.vault` (or rely on `SourceConsentGate` closing on lock).
 * - Call [load] when displaying a day in UI-21 (`DayDetail`) and render [WeatherPill] with the
 *   owner's `PortablePreferences.resolvedTemperatureUnit()`.
 * - Revoking `JournalSource.WEATHER` cancels in-flight fetches, wipes the in-memory cache, and
 *   resets [state] to [WeatherState.Hidden] without blocking journal writes.
 */
internal class WeatherSession(
    private val consent: SourceConsentGate,
    private val client: WeatherClient = WeatherClient(),
) : Closeable {
    private val cacheLock = Any()
    private val cache = LinkedHashMap<WeatherCacheKey, HistoricalWeatherDay>()
    private val _state = MutableStateFlow<WeatherState>(WeatherState.Hidden)
    val state: StateFlow<WeatherState> = _state.asStateFlow()

    private val invalidation =
        consent.onInvalidate(JournalSource.WEATHER) {
            clearCacheAndHide()
        }

    suspend fun load(
        day: LocalDate,
        zone: ZoneId,
        places: List<WeatherPlace>,
        selectedPlaceId: String? = null,
    ): WeatherState {
        val status = consent.status(JournalSource.WEATHER)
        if (!status.enabled || status.access == SourceAccess.DISABLED) {
            clearCacheAndHide()
            return WeatherState.Hidden
        }

        val place =
            when (val selection = resolveWeatherPlaces(places, selectedPlaceId)) {
                WeatherPlaceSelection.NoLocation -> {
                    _state.value = WeatherState.NoLocation
                    return WeatherState.NoLocation
                }

                is WeatherPlaceSelection.Ambiguous -> {
                    val ambiguous = WeatherState.AmbiguousPlace(selection.places)
                    _state.value = ambiguous
                    return ambiguous
                }

                is WeatherPlaceSelection.Single -> {
                    selection.place
                }
            }

        if (status.access == SourceAccess.UNAVAILABLE || status.access == SourceAccess.REVOKED) {
            val offline = WeatherState.Offline(place)
            _state.value = offline
            return offline
        }

        val key = WeatherCacheKey(day, place.coordinates)
        synchronized(cacheLock) { cache[key] }?.let { cached ->
            val loaded = WeatherState.Loaded(place, cached)
            _state.value = loaded
            return loaded
        }

        _state.value = WeatherState.Loading(place)
        val request = WeatherRequest(day, place.coordinates)
        var outcome: WeatherState = WeatherState.Hidden
        val published =
            consent.read(
                source = JournalSource.WEATHER,
                load = {
                    try {
                        client.fetch(request)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        WeatherFetchResult.Unavailable
                    }
                },
                publish = { result ->
                    outcome =
                        when (result) {
                            is WeatherFetchResult.Ready -> {
                                synchronized(cacheLock) {
                                    if (cache.size >= MAX_CACHE_ENTRIES) {
                                        val oldest = cache.entries.firstOrNull()?.key
                                        if (oldest != null) cache.remove(oldest)
                                    }
                                    cache[key] = result.weather
                                }
                                WeatherState.Loaded(place, result.weather)
                            }

                            WeatherFetchResult.MissingData -> {
                                WeatherState.MissingData(place)
                            }

                            WeatherFetchResult.Offline -> {
                                WeatherState.Offline(place)
                            }

                            WeatherFetchResult.Timeout -> {
                                WeatherState.Timeout(place)
                            }

                            WeatherFetchResult.Throttled -> {
                                WeatherState.Throttled(place)
                            }

                            WeatherFetchResult.Unavailable -> {
                                WeatherState.Unavailable(place)
                            }
                        }
                    _state.value = outcome
                },
            )
        return if (published) {
            outcome
        } else {
            val current = consent.status(JournalSource.WEATHER)
            if (!current.enabled || current.access == SourceAccess.DISABLED) {
                clearCacheAndHide()
                WeatherState.Hidden
            } else {
                val offline = WeatherState.Offline(place)
                _state.value = offline
                offline
            }
        }
    }

    fun resetView() {
        _state.value = WeatherState.Hidden
    }

    fun clearCacheAndHide() {
        synchronized(cacheLock) { cache.clear() }
        _state.value = WeatherState.Hidden
    }

    override fun close() {
        invalidation.close()
        clearCacheAndHide()
    }

    private companion object {
        const val MAX_CACHE_ENTRIES = 64
    }
}
