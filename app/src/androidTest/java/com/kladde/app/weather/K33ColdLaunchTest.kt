package com.kladde.app.weather

import android.os.Process
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.PlaceSource
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.settings.TemperatureUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

/**
 * Two-PID cold-restart sentinel test for K33 (lane 10).
 * Phase `seed` writes a synthetic journal sentinel entry + place + weather opt-in into a dedicated
 * test Room database and records the PID. Phase `verify` runs in a fresh process after
 * `am force-stop`, asserts a new PID, verifies the sentinel entry is unchanged, confirms weather
 * consent persisted, and performs one synthetic authorized weather load with zero private data.
 */
@RunWith(AndroidJUnit4::class)
class K33ColdLaunchTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dbFile get() = context.getDatabasePath("k33_cold_launch_test.db")
    private val pidFile get() = File(context.filesDir, "k33_cold_launch_pid.txt")

    private val day = LocalDate.of(2026, 11, 1)
    private val sentinelId = "00000000-0000-4000-8000-000000000033"
    private val sentinelBody = "Synthetic K33 sentinel entry"

    @Test
    fun phase1_seedSentinelAndWeatherOptIn() =
        runBlocking {
            context.deleteDatabase(dbFile.name)
            pidFile.delete()
            val db = openDb()
            try {
                db.entryDao().insert(
                    EntryEntity(
                        id = sentinelId,
                        body = sentinelBody,
                        occurredMs = 1793534400000L,
                        zoneId = "Europe/Berlin",
                        offsetSec = 3600,
                        localDay = day.toString(),
                        minute = 720,
                        mood = null,
                        parentId = null,
                        bookmarkedMs = null,
                        revision = 1,
                        createdMs = 1793534400000L,
                        updatedMs = 1793534400000L,
                    ),
                )
                db.entryPlaceDao().upsert(
                    EntryPlaceEntity(
                        entryId = sentinelId,
                        latE7 = 525200080,
                        lonE7 = 134049540,
                        label = "Berlin",
                        source = PlaceSource.MANUAL.code,
                        accuracyM = null,
                    ),
                )
                db.preferenceDao().put(VaultPreferenceEntity("source_consent_v1_weather_open_meteo_v1", "on"))
                pidFile.writeText(Process.myPid().toString())
            } finally {
                db.close()
            }
        }

    @Test
    fun phase2_verifyAcrossFreshPidAndWeatherLoad() =
        runBlocking {
            assertTrue("Expected phase1 PID marker", pidFile.exists())
            val previousPid = pidFile.readText().trim().toInt()
            assertNotEquals("Must run in a fresh PID after force-stop", previousPid, Process.myPid())

            val db = openDb()
            try {
                val saved = checkNotNull(db.entryDao().getById(sentinelId))
                assertEquals(sentinelBody, saved.body)
                assertEquals(day.toString(), saved.localDay)
                val places =
                    db.entryPlaceDao().weatherPlaces(day.toString()).mapNotNull {
                        weatherPlaceFromEntity(it.entryId, it.label, it.latE7, it.lonE7)
                    }
                assertEquals(1, places.size)
                assertEquals("Berlin", places.single().label)
                assertEquals("52.50", places.single().coordinates.formatLatitude())
                assertEquals("13.50", places.single().coordinates.formatLongitude())

                val store =
                    object : SourceConsentStore {
                        override suspend fun enabled(): Set<JournalSource> =
                            if (db.preferenceDao().get("source_consent_v1_weather_open_meteo_v1") == "on") {
                                setOf(JournalSource.WEATHER)
                            } else {
                                emptySet()
                            }

                        override suspend fun write(
                            source: JournalSource,
                            enabled: Boolean,
                        ) {
                            db.preferenceDao().put(
                                VaultPreferenceEntity("source_consent_v1_weather_open_meteo_v1", if (enabled) "on" else "off"),
                            )
                        }
                    }
                val gate = SourceConsentGate.open(store) { SourceAccess.READY }
                gate.setForeground(true)
                val requests = AtomicInteger(0)
                val client =
                    WeatherClient(
                        transport = { url ->
                            requests.incrementAndGet()
                            assertEquals("auto", url.queryParameter("timezone"))
                            WeatherHttpResponse(
                                200,
                                body =
                                    """
                                    {"timezone":"Europe/Berlin","daily":{
                                        "time":["$day"],
                                        "temperature_2m_min":[-2.5],
                                        "temperature_2m_max":[4.5],
                                        "weather_code":[3]
                                    }}
                                    """.trimIndent(),
                            )
                        },
                        todayProvider = { LocalDate.of(2026, 12, 21) },
                    )
                val session = WeatherSession(gate, client)
                try {
                    val state = session.load(day, ZoneId.of("America/New_York"), places) as WeatherState.Loaded
                    assertEquals(1, requests.get())
                    assertEquals(
                        FormattedWeatherRange(-3, 5, "°C", WeatherCondition.CLOUDY),
                        formatWeatherRange(state.weather, TemperatureUnit.CELSIUS),
                    )
                    assertEquals(
                        FormattedWeatherRange(28, 40, "°F", WeatherCondition.CLOUDY),
                        formatWeatherRange(state.weather, TemperatureUnit.FAHRENHEIT),
                    )
                    // Sentinel entry remains untouched after weather fetch.
                    assertEquals(sentinelBody, checkNotNull(db.entryDao().getById(sentinelId)).body)
                } finally {
                    session.close()
                    gate.close()
                }
            } finally {
                db.close()
                context.deleteDatabase(dbFile.name)
                pidFile.delete()
            }
        }

    private fun openDb(): KladdeDatabase = Room.databaseBuilder(context, KladdeDatabase::class.java, dbFile.name).build()
}
