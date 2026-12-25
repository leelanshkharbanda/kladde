package com.kladde.app.restore

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.MainActivity
import com.kladde.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class K44WelcomeRestoreRouteTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun aFreshWelcomeOpensTheRealPickerWithoutAuthorizingAnArchive() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeK44WelcomeRoute") == "disposable")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.applicationContext
        assertEquals("com.kladde.app.debug", app.packageName)
        assertEquals(37, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        assertNotEquals(UserHandle.getUserHandleForUid(0), Process.myUserHandle())
        assertTrue(app.getSystemService(PowerManager::class.java)?.isInteractive == true)
        assertTrue(app.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false)
        requireEmptyAppVault(app)

        val labels = app.resources
        val start = labels.getString(R.string.guard_start)
        val welcomeRestore = labels.getString(R.string.guard_restore)
        val checkBackup = labels.getString(R.string.restore_inspect_title)
        val choose = labels.getString(R.string.restore_inspect_choose)
        val protectedActions =
            listOf(
                R.string.restore_inspect_validate,
                R.string.restore_install_review,
                R.string.restore_install_confirm_new,
                R.string.restore_install_confirm_replace,
                R.string.restore_install_backup_first,
            ).map(labels::getString)

        fun noAuthorizedForm() {
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            protectedActions.forEach {
                compose.onNode(hasText(it) and hasClickAction()).assertDoesNotExist()
            }
            compose.onNodeWithText(labels.getString(R.string.restore_inspect_reading)).assertDoesNotExist()
            compose.onNodeWithText(labels.getString(R.string.restore_inspect_verified)).assertDoesNotExist()
        }

        ActivityScenario.launch<MainActivity>(Intent(app, MainActivity::class.java)).use { scenario ->
            awaitLabel(start)
            compose.onNodeWithText(start).assertIsDisplayed()
            compose.onNodeWithText(labels.getString(R.string.guard_recovery)).assertDoesNotExist()
            compose.onNodeWithText(checkBackup).assertDoesNotExist()
            visibleButton(welcomeRestore).performClick()

            awaitLabel(choose)
            compose.onNodeWithText(checkBackup).assertIsDisplayed()
            compose.onNodeWithText(start).assertDoesNotExist()
            compose.onNodeWithText(labels.getString(R.string.settings_restore_unavailable)).assertDoesNotExist()
            visibleButton(choose)
            noAuthorizedForm()

            val filter =
                IntentFilter(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    addDataType("*/*")
                }
            val monitor = instrumentation.addMonitor(filter, null, false)
            val automation = instrumentation.getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
            try {
                visibleButton(choose).performClick()
                val pickerDeadline = SystemClock.elapsedRealtime() + 5_000
                while (!isStockPicker(automation) && SystemClock.elapsedRealtime() < pickerDeadline) {
                    SystemClock.sleep(40)
                }
                check(isStockPicker(automation)) { "The expected stock document picker did not become active" }
                assertEquals(1, monitor.hits)
                assertTrue(automation.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK))

                compose.waitUntil(timeoutMillis = 5_000) {
                    scenario.state == Lifecycle.State.RESUMED &&
                        compose.onAllNodesWithText(choose).fetchSemanticsNodes().isNotEmpty()
                }
                visibleButton(choose)
                noAuthorizedForm()
                assertEquals(1, monitor.hits)
            } finally {
                instrumentation.removeMonitor(monitor)
            }
        }
        requireEmptyAppVault(app)
        instrumentation.sendStatus(
            2,
            Bundle().apply {
                putString(
                    "stream",
                    "\nK44_WELCOME_ROUTE new=true restoreButton=true picker=stock " +
                        "pickerCancelled=true archiveSelected=false preauthorizationOnly=true journalCreated=false\n",
                )
            },
        )
    }

    private fun isStockPicker(automation: UiAutomation): Boolean = automation.rootInActiveWindow?.packageName?.toString() in STOCK_PICKERS

    private fun requireEmptyAppVault(app: Context) {
        val metadata = File(app.noBackupFilesDir, "vault/metadata.json")
        check(!metadata.exists() && !File(metadata.path + ".created").exists())
    }

    private fun awaitLabel(text: String) =
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }

    private fun visibleButton(text: String) =
        compose
            .onNode(
                hasText(text) and hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button),
            ).assertIsDisplayed()
            .assertIsEnabled()

    private companion object {
        val STOCK_PICKERS = setOf("com.android.documentsui", "com.google.android.documentsui")
    }
}
