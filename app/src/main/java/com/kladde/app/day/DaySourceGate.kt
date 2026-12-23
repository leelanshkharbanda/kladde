package com.kladde.app.day

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceConsentGate
import kotlinx.coroutines.CancellationException

internal class DaySourceGate(
    private val consent: SourceConsentGate,
) {
    fun onInvalidate(
        source: DaySource,
        discard: () -> Unit,
    ) = consent.onInvalidate(source.preference, discard)

    suspend fun read(
        ticket: DaySourceRequest,
        provider: DaySourceProvider,
        publish: (DaySourceRequest, DaySourceState.Complete) -> Unit,
    ): Boolean =
        consent.read(
            source = ticket.source.preference,
            load = {
                try {
                    provider.read(ticket)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (denied: SecurityException) {
                    throw denied
                } catch (_: Exception) {
                    DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
                }
            },
            publish = { result -> publish(ticket, result) },
        )

    private val DaySource.preference: JournalSource
        get() =
            when (this) {
                DaySource.LIBRARY_PHOTOS -> JournalSource.PHOTOS
                DaySource.CALENDAR -> JournalSource.CALENDAR
                DaySource.STEPS -> JournalSource.HEALTH_STEPS
                DaySource.SLEEP -> JournalSource.HEALTH_SLEEP
                DaySource.WORKOUTS -> JournalSource.HEALTH_WORKOUTS
                DaySource.VISITS -> JournalSource.VISITS
                DaySource.WEATHER -> JournalSource.WEATHER
            }
}
