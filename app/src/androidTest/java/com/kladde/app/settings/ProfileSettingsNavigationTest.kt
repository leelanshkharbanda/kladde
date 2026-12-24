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
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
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
                    )
                }
            }
        }
        for (destination in destinations) {
            compose
                .onNodeWithText(german.getString(destination))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .performClick()
        }
        compose.runOnIdle { assertEquals(destinations, opened) }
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
