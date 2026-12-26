package com.kladde.app.settings

import com.kladde.app.vault.LockTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsContractTest {
    @Test
    fun portablePreferencesExcludeSecurityAndNetworkFieldsAndRoundTrip() {
        val prefs =
            PortablePreferences(
                themeMode = AppThemeMode.DARK.code,
                language = AppLanguage.DE.code,
                temperatureUnit = TemperatureUnit.FAHRENHEIT.code,
                promptMoodOnSave = true,
                usePhotoTimestamp = true,
                preferSolidPanels = true,
            )
        val encoded = SettingsFormat.encode(prefs)
        assertFalse(encoded.contains("lockTimeout"))
        assertFalse(encoded.contains("screenshotBlocking"))
        assertFalse(encoded.contains("apiKey"))
        assertFalse(encoded.contains("consent"))

        val decoded = SettingsFormat.portable(encoded)
        assertEquals(prefs, decoded)
        assertTrue(decoded.preferSolidPanels)
        assertFalse(SettingsFormat.portable("""{"themeMode":"light"}""").preferSolidPanels)
        assertEquals(AppThemeMode.DARK, decoded.resolvedThemeMode())
        assertEquals(AppLanguage.DE, decoded.resolvedLanguage())
        assertEquals(TemperatureUnit.FAHRENHEIT, decoded.resolvedTemperatureUnit())
    }

    @Test
    fun committedLanguageCorrectsAStalePlatformWithoutChangingTheSavedPreference() {
        val saved = """{"language":"de"}"""
        val language = SettingsFormat.portable(saved).resolvedLanguage()

        assertEquals("de", language.platformLocaleUpdate("en"))
        assertNull(language.platformLocaleUpdate("de"))
        assertEquals(AppLanguage.DE, SettingsFormat.portable(saved).resolvedLanguage())
    }

    @Test
    fun systemLanguageClearsOnlyAnActiveAppOverride() {
        val system = PortablePreferences().resolvedLanguage()

        assertEquals("", system.platformLocaleUpdate("de"))
        assertNull(system.platformLocaleUpdate(""))
    }

    @Test
    fun securityDefaultsAreStrictAndSafe() {
        val defaults = SettingsFormat.security(null, ownerExists = false)
        assertEquals(LockTimeout.IMMEDIATE, defaults.resolvedLockTimeout())
        assertTrue(defaults.screenshotBlockingEnabled)
        assertFalse(defaults.onboardingCompleted)
    }

    @Test
    fun malformedPreferenceFallbacksDoNotCrashOrWeakenSecurity() {
        val badSecurity = SettingsFormat.security("""{"lockTimeoutCode":"NEVER_LOCK"}""", ownerExists = false)
        assertEquals(LockTimeout.IMMEDIATE, badSecurity.resolvedLockTimeout())

        val badPortable = SettingsFormat.portable("""{"themeMode":"unknown","language":"zz","temperatureUnit":"kelvin"}""")
        assertEquals(AppThemeMode.SYSTEM, badPortable.resolvedThemeMode())
        assertEquals(AppLanguage.SYSTEM, badPortable.resolvedLanguage())
        assertEquals(TemperatureUnit.CELSIUS, badPortable.resolvedTemperatureUnit())
    }

    @Test
    fun damagedSecurityRecordCannotWeakenLockOrReopenSetupForExistingOwner() {
        val decoded = SettingsFormat.security("""{"screenshotBlockingEnabled":"invalid"}""", ownerExists = true)
        assertTrue(decoded.onboardingCompleted)
        assertTrue(decoded.screenshotBlockingEnabled)
        assertEquals(LockTimeout.IMMEDIATE, decoded.resolvedLockTimeout())
    }
}
