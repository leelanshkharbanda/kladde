package com.kladde.app.search

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class SearchFilterDatePresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun datePickerStagesExactDayAndManualInputStillValidatesBeforeApply() {
        val initial =
            SearchFilters(
                dates = SearchDates(LocalDate.of(2026, 12, 24), LocalDate.of(2026, 12, 30)),
                moods = setOf(4),
            )
        var applied: SearchFilters? = null
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                SearchFilterSheet(initial, SearchDirectoryState.Ready(SearchDirectory(emptyList(), emptyList())), { applied = it }, {})
            }
        }
        val start = context.getString(R.string.recall_date_from)
        val end = context.getString(R.string.recall_date_through)
        val pickStart = context.getString(R.string.recall_pick_date, start)
        val pickEnd = context.getString(R.string.recall_pick_date, end)
        val chosen = LocalDate.of(2026, 12, 16)
        val formatted =
            chosen.format(
                DateTimeFormatter
                    .ofLocalizedDate(FormatStyle.FULL)
                    .withLocale(context.resources.configuration.locales[0]),
            )
        compose.onNodeWithContentDescription(pickStart).assertIsDisplayed().performClick()
        compose.onNodeWithText(formatted).assertIsDisplayed().performClick()
        compose.onNodeWithText(context.getString(R.string.action_done)).performClick()
        compose.onNodeWithText("2026-12-16").assertIsDisplayed()
        compose.runOnIdle { assertNull(applied) }

        compose.onNodeWithContentDescription(pickEnd).performClick()
        pressBack()
        compose.onNodeWithText("2026-12-30").assertIsDisplayed()
        val throughField = compose.onNode(hasSetTextAction() and hasText(end))
        throughField.performTextReplacement("2026-12-15")
        compose.onNodeWithText(context.getString(R.string.action_apply)).assertIsNotEnabled()
        throughField.performTextReplacement("2026-12-27")
        compose.onNodeWithText(context.getString(R.string.action_apply)).performClick()
        compose.runOnIdle {
            assertEquals(SearchFilters(dates = SearchDates(chosen, LocalDate.of(2026, 12, 27)), moods = setOf(4)), applied)
        }
    }
}
