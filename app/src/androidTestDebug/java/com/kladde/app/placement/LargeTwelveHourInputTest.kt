package com.kladde.app.placement

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
class LargeTwelveHourInputTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun germanLabelsFitAndSwitchBetweenMidnightAndNoon() = verify("de", "Vormittags (AM)", "Nachmittags (PM)")

    @Test
    fun englishLabelsFitAndSwitchBetweenMidnightAndNoon() = verify("en", "Before noon (AM)", "After noon (PM)")

    @Test
    fun spanishLabelsFitAndSwitchBetweenMidnightAndNoon() = verify("es", "Antes del mediodía (a. m.)", "Después del mediodía (p. m.)")

    private fun verify(
        language: String,
        am: String,
        pm: String,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config =
            Configuration(context.resources.configuration).apply {
                setLocales(LocaleList.forLanguageTags(language))
                fontScale = 2f
            }
        val localized = context.createConfigurationContext(config)
        val input = mutableStateOf(TwelveHourInput.from(LocalTime.MIDNIGHT))
        compose.setContent {
            val physicalDensity = LocalDensity.current.density
            CompositionLocalProvider(
                LocalContext provides localized,
                LocalConfiguration provides config,
                LocalDensity provides Density(physicalDensity, fontScale = 2f),
            ) {
                KladdeTheme(reducedMotion = true) {
                    Box(Modifier.width(320.dp)) { LargeTwelveHourInput(input.value) { input.value = it } }
                }
            }
        }

        for (label in listOf(am, pm)) {
            val layout = mutableListOf<TextLayoutResult>()
            compose
                .onNodeWithText(label, useUnmergedTree = true)
                .assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layout) }
            assertFalse("The full $language period label must fit", layout.single().hasVisualOverflow)
        }
        compose.onNodeWithText(am).assertIsSelected()
        compose
            .onNodeWithText(pm)
            .assertIsNotSelected()
            .performClick()
            .assertIsSelected()
        compose.onNodeWithText(am).assertIsNotSelected()
        compose.runOnIdle { assertEquals(LocalTime.NOON, input.value.toTimeOrNull()) }
        compose.onNodeWithText(am).performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(LocalTime.MIDNIGHT, input.value.toTimeOrNull()) }
    }
}
