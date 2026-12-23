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
class StockHealthHistoryGrantTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val state get() = context.getSharedPreferences("stock_health_history_grant", Context.MODE_PRIVATE)
    private val zone = ZoneOffset.UTC

    @Test
    fun stockPastDataGrantReadsAnOlderEmptyDayAndKeepsRecentSteps(): Unit =
        runBlocking {
            requireDisposable()
            assertFalse(state.contains("phase_a_pid"))
            val today = LocalDate.now(zone)
            val recent = today.minusDays(2)
            val older = today.minusDays(45)
            checkDays(recent, older, historyGranted = true)
            assertTrue(
                state
                    .edit()
                    .putInt("phase_a_pid", Process.myPid())
                    .putLong("recent", recent.toEpochDay())
                    .putLong("older", older.toEpochDay())
                    .commit(),
            )
            Log.i("K47_STOCK_HEALTH_HISTORY", "history=true steps=true recent=empty older=empty pid=${Process.myPid()}")
        }

    @Test
    fun revokeOnlyPastDataReblocksTheSameOlderDayWithoutRemovingRecentSteps(): Unit =
        runBlocking {
            requireDisposable()
            val prior = state.getInt("phase_a_pid", 0)
            assertTrue(prior > 0 && prior != Process.myPid())
            try {
                checkDays(
                    LocalDate.ofEpochDay(state.getLong("recent", Long.MIN_VALUE)),
                    LocalDate.ofEpochDay(state.getLong("older", Long.MIN_VALUE)),
                    historyGranted = false,
                )
                Log.i("K47_STOCK_HEALTH_HISTORY", "history=false steps=true recent=empty older=history_restricted pid=${Process.myPid()}")
            } finally {
                assertTrue(state.edit().clear().commit())
            }
        }

    private fun requireDisposable() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("k47StockHealthHistory") == "disposable-empty")
    }

    private suspend fun checkDays(
        recent: LocalDate,
        older: LocalDate,
        historyGranted: Boolean,
    ) {
        val steps = JournalSource.HEALTH_STEPS
        val history = JournalSource.HEALTH_HISTORY
        val platform = AndroidSourceAccess(context)

        fun granted(permission: String) = context.checkSelfPermission(permission) == PERMISSION_GRANTED

        assertTrue(granted(HealthPermissions.READ_STEPS))
        assertFalse(granted(HealthPermissions.READ_SLEEP))
        assertFalse(granted(HealthPermissions.READ_EXERCISE))
        assertEquals(historyGranted, granted(HealthPermissions.READ_HEALTH_DATA_HISTORY))
        val optIns =
            object : SourceConsentStore {
                override suspend fun enabled() = setOf(steps, history)

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) = error("App opt-ins are fixed")
            }
        SourceConsentGate.open(optIns, platform::check).use { consent ->
            consent.setForeground(true)
            val platformHealth = AndroidHealthConnect(context, consent)
            assertTrue("Stock Health Connect is required", platformHealth.isAvailable())
            assertEquals(SourceAccess.READY, consent.status(steps).access)
            assertTrue(consent.status(history).enabled)
            assertEquals(if (historyGranted) SourceAccess.READY else SourceAccess.UNAVAILABLE, consent.status(history).access)

            val empty = HealthResult.Missing to DaySourceState.Empty
            val restricted =
                HealthResult.Unavailable(HealthProblem.HISTORY_UNAVAILABLE) to
                    DaySourceState.Unavailable(DaySourceState.Reason.HISTORY_UNAVAILABLE)
            assertEquals(if (historyGranted) empty else restricted, readSteps(older, consent, platformHealth))
            assertEquals(empty, readSteps(recent, consent, platformHealth))
        }
    }

    private suspend fun readSteps(
        date: LocalDate,
        consent: SourceConsentGate,
        platform: AndroidHealthConnect,
    ): Pair<HealthResult, DaySourceState> {
        val lanes = DayTimelineLanes(DayTimeline.open(date, zone))
        var result: HealthResult? = null
        assertTrue(
            withTimeout(8_000L) {
                loadHealthDay(DaySourceGate(consent), platform::read, lanes.load(DaySource.STEPS)) { ticket, actual, state ->
                    result = actual
                    assertTrue(lanes.publish(ticket, state))
                }
            },
        )
        return checkNotNull(result) to lanes.timeline.value.sourceState(DaySource.STEPS)
    }
}
