package com.kladde.app.design

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

class WeekMoodStampAccessibilityTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun englishDescriptionsDistinguishTheFourStates() =
        verify(Locale.US, listOf("Activity not available", "No entries", "Entries without a mood", "Mood: Good"))

    @Test
    fun germanDescriptionsDistinguishTheFourStates() =
        verify(Locale.GERMANY, listOf("Aktivität nicht verfügbar", "Keine Einträge", "Einträge ohne Stimmung", "Stimmung: Gut"))

    @Test
    fun spanishDescriptionsDistinguishTheFourStates() =
        verify(
            Locale.forLanguageTag("es-ES"),
            listOf("Actividad no disponible", "No hay entradas", "Entradas sin estado de ánimo", "Estado de ánimo: Bien"),
        )

    private fun verify(
        locale: Locale,
        spokenStates: List<String>,
    ) {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(base.resources.configuration).apply { setLocale(locale) }
        val context = base.createConfigurationContext(configuration)
        val marks = listOf(WeekStampMark.Unknown, WeekStampMark.Empty, WeekStampMark.Unrated, WeekStampMark.Rated(4))
        val fullDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
        val items =
            List(7) { index ->
                WeekStampItem(
                    label = "·",
                    dayNumber = (index + 1).toString(),
                    spokenDate = fullDate.format(LocalDate.of(2024, 4, index + 1)),
                    mark = marks[index % marks.size],
                    isActive = index == 6,
                )
            }
        compose.setContent {
            CompositionLocalProvider(LocalContext provides context, LocalConfiguration provides configuration) {
                KladdeTheme { WeekMoodStampStrip(items) }
            }
        }

        compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription)).assertCountEquals(7)
        items.forEachIndexed { index, item ->
            val label = "${item.spokenDate}, ${spokenStates[index % marks.size]}"
            val node = compose.onNodeWithContentDescription(label).assertHasNoClickAction()
            assertEquals(index.toFloat(), node.fetchSemanticsNode().config[SemanticsProperties.TraversalIndex])
        }
    }
}
