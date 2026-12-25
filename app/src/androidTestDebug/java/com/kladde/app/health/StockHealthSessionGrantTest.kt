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
class StockHealthSessionGrantTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val zone = ZoneOffset.UTC

    @Test
    fun selectedSessionPermissionAllowsAnEmptyRecentDay(): Unit =
        runBlocking {
            val kind = selectedKind()
            val state = context.getSharedPreferences("stock_health_session_${kind.name}", Context.MODE_PRIVATE)
            assertFalse(state.contains("phase_a_pid"))
            val date = LocalDate.now(zone).minusDays(2)
            withStockAccess(kind, granted = true) { consent, provider ->
                val lane = kind.toDaySource()
                val timeline = DayTimelineLanes(DayTimeline.open(date, zone))
                var reads = 0
                var result: HealthResult? = null
                assertTrue(
                    withTimeout(8_000L) {
                        loadHealthDay(DaySourceGate(consent), { requestedKind, window ->
                            assertEquals(kind, requestedKind)
                            assertEquals(date, window.date)
                            reads++
                            provider.read(requestedKind, window)
                        }, timeline.load(lane)) { ticket, observed, state ->
                            result = observed
                            assertTrue(timeline.publish(ticket, state))
                        }
                    },
                )
                assertEquals(1, reads)
                assertEquals(HealthResult.Missing, result)
                assertEquals(DaySourceState.Empty, timeline.timeline.value.sourceState(lane))
            }
            assertTrue(
                state
                    .edit()
                    .putInt("phase_a_pid", Process.myPid())
                    .putLong("day", date.toEpochDay())
                    .commit(),
            )
            Log.i("K47_STOCK_HEALTH_SESSION", "kind=${kind.name} granted=true recent=empty otherHealthPerms=false pid=${Process.myPid()}")
        }

    @Test
    fun nextProcessDoesNotReadTheSameDayAfterSessionPermissionRevocation(): Unit =
        runBlocking {
            val kind = selectedKind()
            val state = context.getSharedPreferences("stock_health_session_${kind.name}", Context.MODE_PRIVATE)
            val prior = state.getInt("phase_a_pid", 0)
            assertTrue(prior > 0 && prior != Process.myPid())
            val date = LocalDate.ofEpochDay(state.getLong("day", Long.MIN_VALUE))
            try {
                withStockAccess(kind, granted = false) { consent, _ ->
                    val timeline = DayTimelineLanes(DayTimeline.open(date, zone))
                    var reads = 0
                    var publications = 0
                    assertFalse(
                        withTimeout(8_000L) {
                            loadHealthDay(DaySourceGate(consent), { _, _ ->
                                reads++
                                error("A denied day reached its Health session provider")
                            }, timeline.load(kind.toDaySource())) { _, _, _ -> publications++ }
                        },
                    )
                    assertEquals(0, reads)
                    assertEquals(0, publications)
                    Log.i("K47_STOCK_HEALTH_SESSION", "kind=${kind.name} granted=false recent=denied readerCalls=0 pid=${Process.myPid()}")
                }
            } finally {
                assertTrue(state.edit().clear().commit())
            }
        }

    private fun selectedKind(): HealthKind {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue(args.getString("k47StockHealth") == "disposable-empty")
        return when (args.getString("k47StockHealthSession")) {
            "sleep" -> HealthKind.SLEEP
            "exercise" -> HealthKind.WORKOUTS
            else -> error("Select one stock session permission: sleep or exercise")
        }
    }

    private suspend fun withStockAccess(
        kind: HealthKind,
        granted: Boolean,
        check: suspend (SourceConsentGate, AndroidHealthConnect) -> Unit,
    ) {
        for ((candidate, permission) in mapOf(
            HealthKind.STEPS to HealthPermissions.READ_STEPS,
            HealthKind.SLEEP to HealthPermissions.READ_SLEEP,
            HealthKind.WORKOUTS to HealthPermissions.READ_EXERCISE,
        )) {
            assertEquals(granted && candidate == kind, context.checkSelfPermission(permission) == PERMISSION_GRANTED)
        }
        assertFalse(context.checkSelfPermission(HealthPermissions.READ_HEALTH_DATA_HISTORY) == PERMISSION_GRANTED)
        val access = AndroidSourceAccess(context)
        val optIns =
            object : SourceConsentStore {
                override suspend fun enabled() = setOf(kind.source)

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) = error("The app opt-in is fixed")
            }
        SourceConsentGate.open(optIns, access::check).use { consent ->
            consent.setForeground(true)
            val provider = AndroidHealthConnect(context, consent)
            assertTrue("Stock Health Connect framework is required", provider.isAvailable())
            assertTrue(consent.status(kind.source).enabled)
            assertEquals(if (granted) SourceAccess.READY else SourceAccess.UNAVAILABLE, consent.status(kind.source).access)
            HealthKind.entries.filter { it != kind }.forEach { assertEquals(SourceAccess.DISABLED, consent.status(it.source).access) }
            check(consent, provider)
        }
    }
}
