package com.kladde.app.settings

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.ProfileEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.profile.ProfileDayCount
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.util.Locale

class ProfileSettingsNavigationTest {
    @get:Rule val compose = createComposeRule()
    private val base = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun profileLinksKeepTheirOwnActionAtDoubleTextSizeInRtl() {
        val config = Configuration(base.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val german = base.createConfigurationContext(config)
        val opened = mutableListOf<Int>()
        val destinations =
            listOf(
                R.string.people_title,
                R.string.album_tags_library,
                R.string.social_bookmarks,
                R.string.maps_title_journal,
                R.string.profile_statistics,
                R.string.memories_title,
                R.string.guard_settings,
            )
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalContext provides german,
                LocalDensity provides Density(LocalDensity.current.density, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                KladdeTheme(darkTheme = true, reducedMotion = true) {
                    OwnerProfileScreen(
                        owner = ProfileEntity(name = "Sample", createdMs = 0, updatedMs = 0),
                        avatar = null,
                        onClose = {},
                        onPeople = { opened += R.string.people_title },
                        onTags = { opened += R.string.album_tags_library },
                        onBookmarks = { opened += R.string.social_bookmarks },
                        onMap = { opened += R.string.maps_title_journal },
                        onStatistics = { opened += R.string.profile_statistics },
                        onMemories = { opened += R.string.memories_title },
                        onSettings = { opened += R.string.guard_settings },
                        frequency = listOf(ProfileDayCount(LocalDate.of(2026, 12, 24), 1)),
                        onActivityDay = {},
                    )
                }
            }
        }
        compose
            .onNodeWithContentDescription(german.getString(R.string.guard_settings))
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        for (destination in destinations) {
            compose
                .onNodeWithText(german.getString(destination))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        compose.onNodeWithText(german.getString(R.string.profile_journal_activity)).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(german.getString(R.string.profile_stats_frequency)).performScrollTo().assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf(R.string.guard_settings) + destinations, opened) }
    }

    @Test fun dataRowsExplainTheirDifferentConsequencesAndOpenOnlyTheChosenRoute() {
        val config = Configuration(base.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val german = base.createConfigurationContext(config)
        val opened = mutableListOf<Int>()
        val routes =
            listOf(
                R.string.export_title to R.string.settings_export_scope,
                R.string.backup_title to R.string.settings_backup_scope,
                R.string.guard_restore to R.string.settings_restore_scope,
            )
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalContext provides german,
                LocalDensity provides Density(LocalDensity.current.density, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                KladdeTheme(darkTheme = true, reducedMotion = true) {
                    SettingsScreen(
                        JournalSettings(PortablePreferences(), LocalSecurityPreferences(), null),
                        false,
                        null,
                        onUpdatePortable = { error("Navigation must not write a preference") },
                        onUpdateSecurity = { error("Navigation must not write a security preference") },
                        onLockNow = { error("Navigation must not lock the journal") },
                        onRestore = { opened += R.string.guard_restore },
                        onClose = {},
                        onReadableExport = { opened += R.string.export_title },
                        onBackup = { opened += R.string.backup_title },
                    )
                }
            }
        }
        for ((label, consequence) in routes) {
            compose
                .onNode(hasText(german.getString(label)) and hasText(german.getString(consequence)))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        compose.runOnIdle { assertEquals(routes.map { it.first }, opened) }
    }

    @Test fun preferenceSheetHasOneRadioPerOptionAndOnlyWritesAChangedValue() {
        val preferences = mutableStateOf(PortablePreferences())
        val changes = mutableListOf<AppThemeMode>()
        compose.setContent {
            KladdeTheme {
                SettingsScreen(
                    JournalSettings(preferences.value, LocalSecurityPreferences(), null),
                    false,
                    null,
                    onUpdatePortable = {
                        preferences.value = it
                        changes += it.resolvedThemeMode()
                    },
                    onUpdateSecurity = {},
                    onLockNow = {},
                    onRestore = {},
                    onClose = {},
                )
            }
        }
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)

        fun open() = compose.onNodeWithText(base.getString(R.string.settings_theme)).performClick()

        fun option(id: Int) = compose.onNode(radio and hasText(base.getString(id)))
        open()
        compose.onAllNodes(radio).assertCountEquals(3)
        option(R.string.settings_system).assertIsSelected().assertHeightIsAtLeast(48.dp).performClick()
        compose.runOnIdle { assertEquals(emptyList<AppThemeMode>(), changes) }
        open()
        option(R.string.settings_dark).performClick()
        open()
        option(R.string.settings_dark).assertIsSelected()
        compose.runOnIdle { assertEquals(listOf(AppThemeMode.DARK), changes) }
    }
}
