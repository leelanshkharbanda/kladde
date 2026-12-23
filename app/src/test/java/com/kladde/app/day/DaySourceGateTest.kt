package com.kladde.app.day

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

class DaySourceGateTest {
    @Test
    fun withdrawingCalendarDiscardsItsLateReadButKeepsTheIndependentRealZeroSteps() =
        runBlocking {
            val store =
                object : SourceConsentStore {
                    private val active = mutableSetOf(JournalSource.CALENDAR, JournalSource.HEALTH_STEPS)

                    override suspend fun enabled() = active.toSet()

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) {
                        if (enabled) active.add(source) else active.remove(source)
                    }
                }
            val day = DayTimeline.open(LocalDate.of(2026, 3, 8), ZoneOffset.UTC)
            val (calendarLoading, calendar) = day.load(DaySource.CALENDAR)
            val (bothLoading, steps) = calendarLoading.load(DaySource.STEPS)
            val screen = MutableStateFlow(bothLoading)
            val enteringCalendar = CompletableDeferred<Unit>()
            val enteringSteps = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val consent = SourceConsentGate.open(store) { SourceAccess.READY }
            consent.use {
                consent.setForeground(true)
                val reads = DaySourceGate(consent)
                reads
                    .onInvalidate(DaySource.CALENDAR) {
                        screen.update { it.disable(DaySource.CALENDAR) }
                    }.use {
                        val old =
                            async {
                                reads.read(
                                    calendar,
                                    DaySourceProvider {
                                        enteringCalendar.complete(Unit)
                                        release.await()
                                        DaySourceState.Empty
                                    },
                                ) { ticket, result -> screen.update { it.finish(ticket, result) } }
                            }
                        val independent =
                            async {
                                reads.read(
                                    steps,
                                    DaySourceProvider {
                                        enteringSteps.complete(Unit)
                                        release.await()
                                        DaySourceState.Ready(DaySourceValue.Steps(0))
                                    },
                                ) { ticket, result -> screen.update { it.finish(ticket, result) } }
                            }
                        enteringCalendar.await()
                        enteringSteps.await()
                        assertTrue(consent.setEnabled(JournalSource.CALENDAR, false))
                        release.complete(Unit)
                        assertFalse(old.await())
                        assertTrue(independent.await())
                        assertEquals(DaySourceState.Disabled, screen.value.sourceState(DaySource.CALENDAR))
                        assertEquals(DaySourceState.Ready(DaySourceValue.Steps(0)), screen.value.sourceState(DaySource.STEPS))
                        assertFalse(
                            reads.read(calendar, DaySourceProvider { error("Disabled source was queried") }) { _, _ ->
                                error("Disabled source published a result")
                            },
                        )
                    }
            }
        }
}
