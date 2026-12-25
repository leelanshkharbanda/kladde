package com.kladde.app.visits

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceProvider
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class RetainVisitDayLaneTest {
    @Test fun readyVisitRowsRemainRevocableAndCannotClearAReplacementTicket() =
        runBlocking {
            val consent = SourceConsentGate.open(SelectedVisits()) { SourceAccess.READY }
            consent.setForeground(true)
            val gate = DaySourceGate(consent)
            val day = DayRequest(LocalDate.of(2026, 12, 18), ZoneOffset.UTC, DayOwnerToken(), 0)
            val original = DaySourceRequest(day, DaySource.VISITS, 1)
            val replacement = DaySourceRequest(day, DaySource.VISITS, 2)
            val exposed = CompletableDeferred<Unit>()
            var shown: Pair<DaySourceRequest, DaySourceState.Complete>? = null
            val job =
                launch {
                    retainVisitDayLane(
                        gate,
                        original,
                        DaySourceProvider { DaySourceState.Empty },
                        publish = { id, state ->
                            shown = id to state
                            exposed.complete(Unit)
                        },
                        invalidate = { id -> if (shown?.first == id) shown = null },
                    )
                }
            exposed.await()
            assertEquals(original to DaySourceState.Empty, shown)
            consent.setEnabled(JournalSource.VISITS, false)
            assertNull(shown)
            shown = replacement to DaySourceState.Empty
            job.cancelAndJoin()
            assertEquals(replacement to DaySourceState.Empty, shown)
            consent.close()
        }

    @Test fun visitTableSignalRefreshesOnlyAnAdmittedExactVisitTicket() =
        runBlocking {
            val consent = SourceConsentGate.open(SelectedVisits()) { SourceAccess.READY }
            consent.setForeground(true)
            val day = DayRequest(LocalDate.of(2026, 12, 18), ZoneOffset.UTC, DayOwnerToken(), 0)
            val tableChanged = Channel<Unit>(Channel.CONFLATED).apply { trySend(Unit) }
            val first = CompletableDeferred<DaySourceRequest>()
            val second = CompletableDeferred<DaySourceRequest>()
            var shown: DaySourceRequest? = null
            var reads = 0L
            val job =
                launch {
                    observeVisitDayLane(
                        consent,
                        { tableChanged.receiveAsFlow() },
                        SavedVisits { _, _ -> emptyList() },
                        newTicket = { DaySourceRequest(day, DaySource.VISITS, ++reads) },
                        publish = { id, _ ->
                            shown = id
                            if (!first.isCompleted) first.complete(id) else second.complete(id)
                        },
                        invalidate = { if (shown == it) shown = null },
                    )
                }
            val earlier = withTimeout(2_000L) { first.await() }
            assertTrue(tableChanged.trySend(Unit).isSuccess)
            val later = withTimeout(2_000L) { second.await() }
            assertEquals(DaySource.VISITS, later.source)
            assertEquals(earlier.generation + 1, later.generation)
            assertEquals(later, shown)
            consent.setEnabled(JournalSource.VISITS, false)
            assertNull(shown)
            job.cancelAndJoin()
            consent.close()
        }

    private class SelectedVisits : SourceConsentStore {
        override suspend fun enabled() = setOf(JournalSource.VISITS)

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) = Unit
    }
}
