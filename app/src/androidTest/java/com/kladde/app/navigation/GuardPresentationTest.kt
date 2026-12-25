package com.kladde.app.navigation

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.settings.JournalSettings
import com.kladde.app.settings.LocalSecurityPreferences
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.settings.SettingsScreen
import com.kladde.app.vault.LockTimeout
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultError
import com.kladde.app.vault.VaultState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GuardPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    private fun label(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    @Test
    fun cancellationAndBackgroundDoNotComposeThePrivateDestination() {
        val present = mutableStateOf(true)
        val sentinel = "Synthetic K07 presentation marker"
        compose.setContent {
            KladdeTheme(darkTheme = true) {
                KladdeGuardHost(
                    vaultState = VaultState.Locked("fixture", VaultError.AUTH_CANCELLED),
                    present = present.value,
                    privateRoute = KladdeRoute.Home,
                    presentationFailed = false,
                    onStart = {},
                    onUnlock = {},
                    onRetry = {},
                    onSecuritySettings = {},
                    privateDestination = { BasicText(sentinel) },
                )
            }
        }
        compose.onNodeWithText(label(R.string.guard_auth_cancelled)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.action_unlock)).assertIsDisplayed()
        compose.onNodeWithText(sentinel).assertDoesNotExist()

        compose.runOnIdle { present.value = false }
        compose.onNodeWithText(label(R.string.action_unlock)).assertDoesNotExist()
        compose.onNodeWithText(sentinel).assertDoesNotExist()
    }

    @Test
    fun unavailableCredentialOffersOnlyDeviceSecuritySettings() {
        var opens = 0
        compose.setContent {
            KladdeTheme {
                KladdeGuardHost(
                    vaultState = VaultState.RecoveryRequired(RecoveryReason.DEVICE_CREDENTIAL_REMOVED, "fixture", false),
                    present = true,
                    privateRoute = KladdeRoute.Settings,
                    presentationFailed = false,
                    onStart = {},
                    onUnlock = {},
                    onRetry = {},
                    onSecuritySettings = { opens++ },
                    privateDestination = { error("Recovery must not compose a private route") },
                )
            }
        }
        compose.onNodeWithText(label(R.string.action_unlock)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.guard_security_settings)).performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun privacyControlsReportAndApplyOnlyTheChosenValue() {
        var last = LocalSecurityPreferences()
        compose.setContent {
            var privacy by remember { mutableStateOf(last) }
            KladdeTheme {
                SettingsScreen(
                    settings = JournalSettings(PortablePreferences(), privacy, null),
                    busy = false,
                    error = null,
                    onUpdatePortable = {},
                    onUpdateSecurity = {
                        privacy = it
                        last = it
                    },
                    onRestore = {},
                    onLockNow = {},
                    onClose = {},
                )
            }
        }
        compose.onNodeWithText(label(R.string.guard_block_screenshots)).performScrollTo().assertIsOn()
        compose.onNodeWithText(label(R.string.guard_lock_interval)).performScrollTo().performClick()
        compose.onNodeWithText(label(R.string.guard_one_minute)).performClick()
        compose.runOnIdle { assertEquals(LocalSecurityPreferences(lockTimeoutCode = LockTimeout.ONE_MINUTE.name), last) }
        compose.onNodeWithText(label(R.string.guard_one_minute)).performScrollTo().assertIsDisplayed()
        compose
            .onNodeWithText(label(R.string.guard_block_screenshots))
            .performScrollTo()
            .performClick()
            .assertIsOff()
        compose.runOnIdle {
            assertEquals(LocalSecurityPreferences(lockTimeoutCode = LockTimeout.ONE_MINUTE.name, screenshotBlockingEnabled = false), last)
        }
    }
}
