package com.kladde.app.settings

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsInformationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsOpensLocalShortcutHelpAndProviderNoticesWithoutChangingPreferences() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext

        fun label(id: Int) = context.getString(id)
        var changed = 0
        var exited = 0
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                SettingsScreen(
                    JournalSettings(PortablePreferences(), LocalSecurityPreferences(), owner = null),
                    busy = false,
                    error = null,
                    onUpdatePortable = { changed++ },
                    onUpdateSecurity = { changed++ },
                    onLockNow = { error("Help must not lock the journal") },
                    onRestore = { error("Licenses must not enter restore") },
                    onClose = { exited++ },
                    onSources = {},
                    onReminders = {},
                )
            }
        }

        fun openSetting(id: Int) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(label(id)))
            compose.onNodeWithText(label(id)).assertIsDisplayed().performClick()
        }

        fun sheet(id: Int) = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, label(id)))
        openSetting(R.string.settings_shortcut_help)
        sheet(R.string.settings_shortcut_help).assertIsDisplayed()
        val widget = label(R.string.widget_recent_title)
        val privateSlots = context.getString(R.string.settings_shortcut_widget, widget)
        compose.onNodeWithText(privateSlots).assertIsDisplayed()
        pressBack()
        compose.onNodeWithText(privateSlots).assertDoesNotExist()

        openSetting(R.string.settings_licenses_credits)
        sheet(R.string.settings_licenses_credits).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_provider_credits)).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_notice_sqlcipher)).performScrollTo().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("ZETETIC LLC", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        sheet(R.string.settings_notice_sqlcipher).assertIsDisplayed()
        compose.onNodeWithText("ZETETIC LLC", substring = true).assertIsDisplayed()

        pressBack()
        sheet(R.string.settings_notice_sqlcipher).assertDoesNotExist()
        sheet(R.string.settings_licenses_credits).assertIsDisplayed()
        compose.onNodeWithText(label(R.string.settings_provider_credits)).assertIsDisplayed()

        pressBack()
        sheet(R.string.settings_licenses_credits).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.settings_provider_credits)).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.settings_licenses_credits)).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, exited)
            assertEquals(0, changed)
        }
    }
}
