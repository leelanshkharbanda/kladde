package com.kladde.app.settings

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.design.KladdeTheme
import com.kladde.app.navigation.KladdeGuardHost
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OwnerSetupPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun welcomeOffersRecoveryWithoutExposingThePrivateDestination() {
        val restoring = mutableStateOf(false)
        compose.setContent {
            KladdeTheme {
                KladdeGuardHost(
                    vaultState = VaultState.New,
                    present = true,
                    presentationFailed = false,
                    privateRoute = KladdeRoute.Home,
                    onStart = {},
                    onUnlock = {},
                    onRetry = {},
                    onSecuritySettings = {},
                    showRestore = restoring.value,
                    onOpenRestore = { restoring.value = true },
                    onCloseRestore = { restoring.value = false },
                    privateDestination = { BasicText("Synthetic private content") },
                )
            }
        }
        compose.onNodeWithText("Restore backup").performClick()
        compose.onNodeWithText("Backup files cannot be opened in this build.", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Synthetic private content").assertDoesNotExist()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Start journal").assertIsDisplayed()
    }

    @Test
    fun skipAndSettingChangeHaveLiteralObservableResults() {
        val phase = mutableStateOf<JournalSettings?>(null)
        val initial = JournalSettings(PortablePreferences(), LocalSecurityPreferences(), null)
        val completions = mutableListOf<String?>()
        compose.setContent {
            KladdeTheme {
                val current = phase.value
                if (current == null) {
                    OwnerIdentitySetupScreen(
                        owner = null,
                        avatar = null,
                        busy = false,
                        error = null,
                        onComplete = { name ->
                            completions += name
                            phase.value = initial
                        },
                        onChoosePhoto = {},
                        onRemovePhoto = {},
                    )
                } else {
                    SettingsScreen(
                        current,
                        false,
                        null,
                        onUpdatePortable = { phase.value = current.copy(portable = it) },
                        onUpdateSecurity = { phase.value = current.copy(security = it) },
                        onLockNow = {},
                        onRestore = {},
                        onClose = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Skip").performScrollTo().performClick()
        assertEquals(listOf<String?>(null), completions)
        compose
            .onNodeWithText("Ask for a mood when saving")
            .performScrollTo()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        compose.onNodeWithText("Block screenshots").performScrollTo().assertIsOn()
    }
}
