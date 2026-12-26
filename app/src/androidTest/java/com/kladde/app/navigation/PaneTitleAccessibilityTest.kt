package com.kladde.app.navigation

import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeScreenContainer
import com.kladde.app.design.KladdeTheme
import com.kladde.app.vault.RecoveryReason
import com.kladde.app.vault.VaultState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PaneTitleAccessibilityTest {
    @get:Rule
    val compose = createComposeRule()

    private fun label(id: Int): String = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private fun hasPaneTitle(expected: String): SemanticsMatcher = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, expected)

    private fun hasAnyPaneTitle(): SemanticsMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)

    @Test
    fun routeContainerExposesExpectedLocalizedPaneTitlesForAllRoutes() {
        val sampleId = "12345678-1234-1234-1234-123456789abc"
        val routes =
            listOf(
                KladdeRoute.Home,
                KladdeRoute.Composer,
                KladdeRoute.EntryDetail(sampleId),
                KladdeRoute.EntryRecording(sampleId, sampleId),
                KladdeRoute.EntryPhoto(sampleId, sampleId),
                KladdeRoute.EntryEdit(sampleId),
                KladdeRoute.EntryReply(sampleId),
                KladdeRoute.DayDetail("2026-10-21"),
                KladdeRoute.Search,
                KladdeRoute.Calendar,
                KladdeRoute.Profile,
                KladdeRoute.PeopleDirectory,
                KladdeRoute.PersonDetail(sampleId),
                KladdeRoute.TagDirectory,
                KladdeRoute.TagDetail(sampleId),
                KladdeRoute.Bookmarks,
                KladdeRoute.Statistics,
                KladdeRoute.MapView("journal"),
                KladdeRoute.MapView("entry", sampleId),
                KladdeRoute.OnThisDay,
                KladdeRoute.Settings,
                KladdeRoute.SourcesSettings,
                KladdeRoute.RemindersSettings,
                KladdeRoute.Export,
                KladdeRoute.Backup,
                KladdeRoute.Restore,
                KladdeRoute.DesignCatalog,
            )
        var currentRoute by mutableStateOf<KladdeRoute>(routes.first())

        compose.setContent {
            KladdeTheme {
                KladdeScreenContainer(title = stringResource(currentRoute.paneTitleRes())) {
                    BasicText(currentRoute.toString())
                }
            }
        }

        for (route in routes) {
            compose.runOnIdle { currentRoute = route }
            compose.onNode(hasPaneTitle(label(route.paneTitleRes()))).assertIsDisplayed()
        }
    }

    @Test
    fun guardHostExposesLocalizedPaneTitlesForVisibleGuardStatesAndOmitsPrivacyCurtain() {
        var vaultState by mutableStateOf<VaultState>(VaultState.New)
        var present by mutableStateOf(true)
        var presentationFailed by mutableStateOf(false)
        var showRestore by mutableStateOf(false)

        compose.setContent {
            KladdeTheme {
                KladdeGuardHost(
                    vaultState = vaultState,
                    present = present,
                    privateRoute = KladdeRoute.Settings,
                    presentationFailed = presentationFailed,
                    onStart = {},
                    onUnlock = {},
                    onRetry = {},
                    onSecuritySettings = {},
                    showRestore = showRestore,
                    privateDestination = { route ->
                        KladdeScreenContainer(title = stringResource(route.paneTitleRes())) {
                            BasicText("private")
                        }
                    },
                )
            }
        }

        // Welcome
        compose.onNode(hasPaneTitle(label(R.string.guard_welcome_pane_title))).assertIsDisplayed()

        // Public restore entry
        compose.runOnIdle { showRestore = true }
        compose.onNode(hasPaneTitle(label(R.string.guard_restore))).assertIsDisplayed()

        // Locked
        compose.runOnIdle {
            showRestore = false
            vaultState = VaultState.Locked("fixture")
        }
        compose.onNode(hasPaneTitle(label(R.string.guard_locked_pane_title))).assertIsDisplayed()

        // RecoveryRequired
        compose.runOnIdle {
            vaultState = VaultState.RecoveryRequired(RecoveryReason.OPEN_FAILED, "fixture", true)
        }
        compose.onNode(hasPaneTitle(label(R.string.guard_recovery))).assertIsDisplayed()

        // Presentation failure
        compose.runOnIdle { presentationFailed = true }
        compose.onNode(hasPaneTitle(label(R.string.guard_recovery))).assertIsDisplayed()

        // PrivacyCurtain must not emit a paneTitle
        compose.runOnIdle {
            presentationFailed = false
            present = false
        }
        compose.onNode(hasAnyPaneTitle()).assertDoesNotExist()
    }
}
