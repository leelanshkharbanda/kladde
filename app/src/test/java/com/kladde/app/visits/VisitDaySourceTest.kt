package com.kladde.app.visits

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DayOwnerToken
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

class VisitDaySourceTest {
    private val owner = DayOwnerToken()
    private val zone = ZoneId.of("UTC")
    private val day = LocalDate.parse("2026-12-20")
    private val overnight =
        RecordedVisit(
            UUID.fromString("81de91ca-b8bb-4c77-9836-7972d8b2ce19"),
            Instant.parse("2026-12-20T23:50:00Z"),
            Instant.parse("2026-12-21T00:25:00Z"),
            ZoneId.of("Asia/Kolkata"),
            checkNotNull(VisitFix.coarse(0.25, 0.12, 200f)),
        )

    @Test
    fun overnightSharesStableIdAcrossDisplayDaysWithoutProjectingTheLocation() =
        runBlocking {
            val bounds = mutableListOf<Pair<Instant, Instant>>()
            val reader =
                VisitDaySource { start, end ->
                    bounds += start to end
                    listOf(overnight, overnight)
                }
            val first = reader.read(ticket(day)).rows().single()
            val second = reader.read(ticket(day.plusDays(1))).rows().single()
            assertEquals(first, second)
            assertEquals("81de91ca-b8bb-4c77-9836-7972d8b2ce19", first.id.item)
            assertEquals(DayEventTime.Span(overnight.start, overnight.end), first.time)
            assertEquals(null, first.label)
            assertEquals(DaySourceState.Empty, reader.read(ticket(day.plusDays(2))))
            assertEquals(Instant.parse("2026-12-20T00:00:00Z") to Instant.parse("2026-12-21T00:00:00Z"), bounds.first())
        }

    @Test
    fun exactExclusiveMidnightAndSkippedCivilDayNeverRenderAVisit() =
        runBlocking {
            var calls = 0
            val reader =
                VisitDaySource { _, _ ->
                    calls++
                    listOf(overnight.copy(end = Instant.parse("2026-12-21T00:00:00Z")))
                }
            assertEquals(DaySourceState.Empty, reader.read(ticket(day.plusDays(1))))
            val skipped = DayRequest(LocalDate.parse("2011-12-30"), ZoneId.of("Pacific/Apia"), owner, 2)
            assertEquals(DaySourceState.Empty, reader.read(DaySourceRequest(skipped, DaySource.VISITS, 2)))
            assertEquals(1, calls)
        }

    @Test
    fun disabledAndInFlightRevokedVisitLaneCannotPublishSavedCoordinatesOrRows() =
        runBlocking {
            var calls = 0
            val beforeRevoke = CompletableDeferred<Unit>()
            val adapter =
                VisitDaySource { _, _ ->
                    calls++
                    beforeRevoke.complete(Unit)
                    awaitCancellation()
                }
            val consent =
                SourceConsentGate.open(
                    object : SourceConsentStore {
                        override suspend fun enabled() = emptySet<JournalSource>()

                        override suspend fun write(
                            source: JournalSource,
                            enabled: Boolean,
                        ) = Unit
                    },
                ) { SourceAccess.READY }
            consent.setForeground(true)
            val gate = DaySourceGate(consent)
            val read = ticket(day)
            val published = mutableListOf<DaySourceState.Complete>()
            assertFalse(gate.read(read, adapter) { _, value -> published += value })
            assertEquals(0, calls)
            assertTrue(consent.setEnabled(JournalSource.VISITS, true))
            val started = async { gate.read(read.copy(generation = 2), adapter) { _, value -> published += value } }
            beforeRevoke.await()
            assertTrue(consent.setEnabled(JournalSource.VISITS, false))
            assertFalse(started.await())
            assertEquals(1, calls)
            assertTrue(published.isEmpty())
            consent.close()
        }

    private fun ticket(date: LocalDate) = DaySourceRequest(DayRequest(date, zone, owner, 1), DaySource.VISITS, 1)

    private fun DaySourceState.Complete.rows() = ((this as DaySourceState.Ready).value as DaySourceValue.Rows).rows
}
