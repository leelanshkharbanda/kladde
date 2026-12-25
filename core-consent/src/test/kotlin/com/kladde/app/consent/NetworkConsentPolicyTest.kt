package com.kladde.app.consent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkConsentPolicyTest {
    @Test
    fun mapsConsentKeyRejectsLegacyOpenFreeMapHost(): Unit {
        assertTrue(NetworkConsentPolicy.isHostAllowed(JournalSource.MAPS, "tile.openstreetmap.org"))
        assertFalse(NetworkConsentPolicy.isHostAllowed(JournalSource.MAPS, "tiles.openfreemap.org"))
    }

    @Test
    fun weatherAndCloudSourcesAllowOnlyDeclaredHosts(): Unit {
        assertTrue(NetworkConsentPolicy.isHostAllowed(JournalSource.WEATHER, "archive-api.open-meteo.com"))
        assertTrue(NetworkConsentPolicy.isHostAllowed(JournalSource.WEATHER, "api.open-meteo.com"))
        assertFalse(NetworkConsentPolicy.isHostAllowed(JournalSource.WEATHER, "tile.openstreetmap.org"))

        assertTrue(NetworkConsentPolicy.isHostAllowed(JournalSource.CLOUD_TRANSCRIPTION, "api.openai.com"))
        assertFalse(NetworkConsentPolicy.isHostAllowed(JournalSource.CLOUD_TRANSCRIPTION, "api.open-meteo.com"))
    }

    @Test
    fun deviceOnlySourcesNeverAuthorizeNetworkHosts(): Unit {
        assertFalse(NetworkConsentPolicy.isNetworkSource(JournalSource.PHOTOS))
        assertFalse(NetworkConsentPolicy.isHostAllowed(JournalSource.PHOTOS, "example.com"))
        assertFalse(NetworkConsentPolicy.isHostAllowed(JournalSource.CALENDAR, "example.com"))
    }
}
