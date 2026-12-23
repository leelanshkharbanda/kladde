package com.kladde.app.consent

import android.Manifest.permission.READ_CALENDAR
import android.content.pm.PackageManager
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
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

@RunWith(AndroidJUnit4::class)
class SourceSettingsPresentationTest {
    @get:Rule val compose = createComposeRule()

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
