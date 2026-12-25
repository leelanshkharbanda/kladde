package com.kladde.app.health

import android.content.Context
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.health.connect.HealthPermissions
import android.os.Process
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.AndroidSourceAccess
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceGate
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(AndroidJUnit4::class)
class StockHealthStepsGrantTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val state get() = context.getSharedPreferences("stock_health_steps_grant", Context.MODE_PRIVATE)
    private val zone = ZoneOffset.UTC

    @Test
    fun stepsGrantAllowsAnEmptyRecentDayButDoesNotGrantHistory(): Unit =
        runBlocking {
            requireDisposable()
            assertFalse(state.contains("phase_a_pid"))
            val today = LocalDate.now(zone)
            val recent = today.minusDays(2)
            val old = today.minusDays(45)
            withStockAccess(stepsGranted = true) { consent, provider ->
                assertEquals(
                    HealthResult.Missing to DaySourceState.Empty,
                    readDay(consent, recent, provider::read),
                )
                assertEquals(
                    HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE) to
                        DaySourceState.Unavailable(DaySourceState.Reason.HISTORY_UNAVAILABLE),
                    readDay(consent, old, provider::read),
                )
            }
            assertTrue(
                state
                    .edit()
                    .putInt("phase_a_pid", Process.myPid())
                    .putLong("recent", recent.toEpochDay())
                    .commit(),
            )
            Log.i("K47_STOCK_HEALTH", "granted steps=true history=false recent=empty older=history_restricted pid=${Process.myPid()}")
        }

    @Test
    fun nextProcessDeniesTheSameRecentDayWhenOnlyStepsWasRevoked(): Unit =
        runBlocking {
            requireDisposable()
            val priorPid = state.getInt("phase_a_pid", 0)
            assertTrue(priorPid > 0 && priorPid != Process.myPid())
            val sameDay = LocalDate.ofEpochDay(state.getLong("recent", Long.MIN_VALUE))
            try {
                withStockAccess(stepsGranted = false) { consent, _ ->
                    val lanes = DayTimelineLanes(DayTimeline.open(sameDay, zone))
                    var reads = 0
                    var publishes = 0
                    assertFalse(
                        withTimeout(8_000L) {
                            loadHealthDay(
                                DaySourceGate(consent),
                                { _, _ ->
                                    reads++
                                    error("The denied Day entered its Health reader")
                                },
                                lanes.load(DaySource.STEPS),
                            ) { _, _, _ -> publishes++ }
                        },
                    )
                    assertEquals(0, reads)
                    assertEquals(0, publishes)
                    Log.i("K47_STOCK_HEALTH", "revoked steps=false history=false recent=denied readerCalls=0 pid=${Process.myPid()}")
                }
            } finally {
                assertTrue(state.edit().clear().commit())
            }
        }

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("k47StockHealth") == "disposable-empty")
    }

    private suspend fun withStockAccess(
        stepsGranted: Boolean,
        check: suspend (SourceConsentGate, AndroidHealthConnect) -> Unit,
    ) {
        val steps = JournalSource.HEALTH_STEPS
        val history = JournalSource.HEALTH_HISTORY
        val platform = AndroidSourceAccess(context)

        fun granted(permission: String) = context.checkSelfPermission(permission) == PERMISSION_GRANTED

        assertEquals(stepsGranted, granted(HealthPermissions.READ_STEPS))
        assertFalse(granted(HealthPermissions.READ_HEALTH_DATA_HISTORY))
        assertFalse(granted(HealthPermissions.READ_SLEEP))
        assertFalse(granted(HealthPermissions.READ_EXERCISE))
        val optIns =
            object : SourceConsentStore {
                override suspend fun enabled() = setOf(steps, history)

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) = error("App opt-ins must not change")
            }
        SourceConsentGate.open(optIns, platform::check).use { consent ->
            consent.setForeground(true)
            val provider = AndroidHealthConnect(context, consent)
            assertTrue("Stock Health Connect framework is required", provider.isAvailable())
            assertTrue(consent.status(steps).enabled)
            assertEquals(if (stepsGranted) SourceAccess.READY else SourceAccess.UNAVAILABLE, consent.status(steps).access)
            assertTrue(consent.status(history).enabled)
            assertEquals(SourceAccess.UNAVAILABLE, consent.status(history).access)
            check(consent, provider)
        }
    }

    private suspend fun readDay(
        consent: SourceConsentGate,
        date: LocalDate,
        read: suspend (HealthKind, HealthDayWindow) -> HealthResult,
    ): Pair<HealthResult, DaySourceState> {
        val lanes = DayTimelineLanes(DayTimeline.open(date, zone))
        var result: HealthResult? = null
        assertTrue(
            withTimeout(8_000L) {
                loadHealthDay(DaySourceGate(consent), read, lanes.load(DaySource.STEPS)) { ticket, actual, state ->
                    result = actual
                    assertTrue(lanes.publish(ticket, state))
                }
            },
        )
        return checkNotNull(result) to lanes.timeline.value.sourceState(DaySource.STEPS)
    }
}
