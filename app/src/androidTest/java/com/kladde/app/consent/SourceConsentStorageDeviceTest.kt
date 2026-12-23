package com.kladde.app.consent

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.VaultPreferenceEntity
import com.kladde.app.settings.SettingsFormat
import com.kladde.app.settings.SettingsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class SourceConsentStorageDeviceTest {
    @Test fun onlyTheChosenSourceSurvivesColdOpenAndPortableSettingsDoNotContainConsent() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32) { 37 }
            try {
                VaultSession(generation, key).use { session ->
                    val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val preferences = database.preferenceDao()
                    preferences.put(VaultPreferenceEntity("unrelated", "on"))
                    preferences.put(VaultPreferenceEntity("source_consent_v1_calendar", "ON"))
                    preferences.put(VaultPreferenceEntity("source_consent_v1_visits", "on "))
                    assertEquals(listOf("unrelated"), preferences.keysWithValue("on"))
                    val store = VaultSourceConsentStore(database, session)
                    val gate = SourceConsentGate.open(store) { SourceAccess.READY }
                    session.registerResource(gate)
                    assertEquals(emptySet<JournalSource>(), store.enabled())
                    assertTrue(gate.setEnabled(JournalSource.WEATHER, true))
                    assertEquals(setOf(JournalSource.WEATHER), store.enabled())
                    val portable = SettingsRepository(database).getPortablePreferences()
                    assertFalse(SettingsFormat.encode(portable).contains("weather", ignoreCase = true))
                }
                VaultSession(generation, key).use { session ->
                    val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.EXISTING)
                    val store = VaultSourceConsentStore(database, session)
                    val gate = SourceConsentGate.open(store) { SourceAccess.READY }
                    session.registerResource(gate)
                    assertEquals(setOf(JournalSource.WEATHER), store.enabled())
                    assertTrue(gate.status(JournalSource.WEATHER).enabled)
                    assertEquals(SourceAccess.DISABLED, gate.status(JournalSource.WEATHER).access)
                    assertTrue(gate.setEnabled(JournalSource.CALENDAR, true))
                    assertTrue(gate.setEnabled(JournalSource.WEATHER, false))
                    assertEquals(setOf(JournalSource.CALENDAR), store.enabled())
                }
                VaultSession(generation, key).use { session ->
                    val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.EXISTING)
                    assertEquals(setOf(JournalSource.CALENDAR), VaultSourceConsentStore(database, session).enabled())
                }
            } finally {
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }

    @Test fun priorOpenFreeMapGrantDoesNotEnableOsmMapsAndLeavesUnrelatedConsentIntact() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32) { 41 }
            try {
                VaultSession(generation, key).use { session ->
                    val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    database.preferenceDao().put(
                        VaultPreferenceEntity("source_consent_v1_online_maps_openfreemap_v1", "on"),
                    )
                    val store = VaultSourceConsentStore(database, session)
                    assertTrue(store.enabled().isEmpty())
                    val gate = SourceConsentGate.open(store) { SourceAccess.READY }
                    session.registerResource(gate)
                    assertTrue(gate.setEnabled(JournalSource.CALENDAR, true))
                    assertFalse(gate.status(JournalSource.MAPS).enabled)
                    assertEquals(setOf(JournalSource.CALENDAR), store.enabled())
                    assertEquals(null, database.preferenceDao().get("source_consent_v1_online_maps_openstreetmap_v1"))

                    assertTrue(gate.setEnabled(JournalSource.MAPS, true))
                    assertEquals(
                        "on",
                        database.preferenceDao().get("source_consent_v1_online_maps_openstreetmap_v1"),
                    )
                    assertEquals(setOf(JournalSource.CALENDAR, JournalSource.MAPS), store.enabled())

                    assertTrue(gate.setEnabled(JournalSource.MAPS, false))
                    assertEquals(setOf(JournalSource.CALENDAR), store.enabled())
                }
            } finally {
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }
}
