package com.kladde.app.consent

import android.Manifest.permission.READ_CALENDAR
import android.content.pm.PackageManager
import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class SourceSettingsPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun groupedSourcesRetainIndependentControlAndVisibleStatusAtDoubleTextSizeInRtl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val german = context.createConfigurationContext(config)
        val states =
            JournalSource.entries.associateWith {
                if (it == JournalSource.PHOTOS) {
                    SourceStatus(true, SourceAccess.PARTIAL, 1)
                } else {
                    SourceStatus(false, SourceAccess.DISABLED, 0)
                }
            }
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalContext provides german,
                LocalDensity provides Density(LocalDensity.current.density, 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                KladdeTheme(darkTheme = true, reducedMotion = true) {
                    SourceSettingsScreen(
                        states,
                        false,
                        null,
                        onChange = { _, _ -> error("Reading permissions must not change consent") },
                        onRequest = { error("Reading permissions must not request access") },
                        onSettings = { error("Reading permissions must not launch Android settings") },
                        onClose = {},
                    )
                }
            }
        }
        val list = compose.onNode(hasScrollAction())
        for (group in listOf(
            R.string.source_group_device,
            R.string.source_group_health,
            R.string.source_group_location,
            R.string.source_group_online,
        )) {
            list.performScrollToNode(hasText(german.getString(group)))
            compose.onNodeWithText(german.getString(group)).assertIsDisplayed()
        }
        val sources =
            listOf(
                R.string.source_photos to R.string.source_photos_detail,
                R.string.source_calendar to R.string.source_calendar_detail,
                R.string.source_steps to R.string.source_steps_detail,
                R.string.source_sleep to R.string.source_sleep_detail,
                R.string.source_workouts to R.string.source_workouts_detail,
                R.string.source_history to R.string.source_history_detail,
                R.string.source_visits to R.string.source_visits_detail,
                R.string.source_maps to R.string.source_maps_detail,
                R.string.source_weather to R.string.source_weather_detail,
                R.string.source_links to R.string.source_links_detail,
                R.string.source_cloud to R.string.source_cloud_detail,
            )
        for ((name, detail) in sources) {
            val photo = name == R.string.source_photos
            val status = if (photo) R.string.source_selected else R.string.source_off
            val control = hasText(german.getString(name)) and hasText(german.getString(status))
            list.performScrollToNode(control)
            val row = compose.onNode(control).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
            if (photo) row.assertIsOn() else row.assertIsOff()
            val disclosure = german.getString(detail)
            list.performScrollToNode(hasText(disclosure))
            compose.onNodeWithText(disclosure).assertIsDisplayed()
        }
    }

    @Test fun androidGrantDoesNotEnableCalendarAndWeatherRequiresSeparateConfirmation() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        // Android kills instrumentation if a runtime grant is revoked in-process.
        if (context.checkSelfPermission(READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, READ_CALENDAR)
        }
        val platform = AndroidSourceAccess(context)
        assertEquals(SourceAccess.READY, platform.check(JournalSource.CALENDAR))
        val store =
            object : SourceConsentStore {
                private val allowed = mutableSetOf<JournalSource>()

                override suspend fun enabled() = allowed.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) allowed += source else allowed -= source
                }
            }
        val gate =
            runBlocking {
                SourceConsentGate.open(store) { source ->
                    if (source == JournalSource.WEATHER) SourceAccess.READY else platform.check(source)
                }
            }.also { it.setForeground(true) }
        try {
            runBlocking {
                assertFalse(gate.read(JournalSource.CALENDAR, load = { error("provider queried while disabled") }, publish = {}))
            }
            compose.setContent {
                val states by gate.states.collectAsState()
                val scope = rememberCoroutineScope()
                KladdeTheme {
                    SourceSettingsScreen(
                        states,
                        false,
                        null,
                        { source, enabled -> scope.launch { gate.setEnabled(source, enabled) } },
                        {},
                        {},
                        {},
                    )
                }
            }
            val list = compose.onNode(hasScrollAction())

            fun row(id: Int) = compose.onNodeWithText(context.getString(id))
            list.performScrollToNode(hasText(context.getString(R.string.source_calendar)))
            row(R.string.source_calendar).assertIsOff()
            list.performScrollToNode(hasText(context.getString(R.string.source_weather)))
            row(R.string.source_weather).assertIsOff().performClick()
            row(android.R.string.cancel).performClick()
            row(R.string.source_weather).assertIsOff().performClick()
            row(R.string.source_enable).performClick()
            row(R.string.source_weather).assertIsOn()
            list.performScrollToNode(hasText(context.getString(R.string.source_maps)))
            row(R.string.source_maps).assertIsOff()
        } finally {
            gate.close()
        }
    }
}
