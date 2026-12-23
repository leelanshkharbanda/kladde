package com.kladde.app.events

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.consent.SourceSettingsScreen
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CalendarSelectionPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun settingsLetsOwnerPickJustOneCalendarAndBackDiscardsEdits(): Unit =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val work = VisibleCalendar(CalendarId(7), "Synthetic calendar one")
            val personal = VisibleCalendar(CalendarId(8), "Synthetic calendar two")
            val provider =
                object : CalendarProvider {
                    override suspend fun visibleCalendars() = listOf(work, personal)

                    override suspend fun instances(
                        range: CalendarRange,
                        selected: Set<CalendarId>,
                        occurrence: CalendarOccurrenceId?,
                    ) = error("A source chooser must not read calendar events")
                }
            val consent =
                SourceConsentGate.open(
                    object : SourceConsentStore {
                        override suspend fun enabled() = setOf(JournalSource.CALENDAR)

                        override suspend fun write(
                            source: JournalSource,
                            enabled: Boolean,
                        ) = Unit
                    },
                ) { SourceAccess.READY }
            consent.use {
                consent.setForeground(true)
                val persisted = mutableListOf<CalendarSelection>()
                val selection =
                    CalendarSelections(CalendarSelection(emptySet()), { persisted.add(it) }) {
                        consent.invalidate(JournalSource.CALENDAR)
                    }
                val calendar = CalendarController(consent, provider)
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        val state by consent.states.collectAsState()
                        var picking by remember { mutableStateOf(false) }
                        SourceSettingsScreen(
                            states = state,
                            saving = false,
                            error = null,
                            onChange = { _, _ -> },
                            onRequest = {},
                            onSettings = {},
                            onClose = {},
                            onChooseCalendars = { picking = true },
                        )
                        if (picking) CalendarSelectionSheet(calendar, selection, isCurrent = { picking }) { picking = false }
                    }
                }

                fun openChoice() {
                    val label = context.getString(R.string.calendar_select_title)
                    compose.onNode(hasScrollAction()).performScrollToNode(hasText(label))
                    compose.onNodeWithText(label).assertIsDisplayed().performClick()
                }
                val first = compose.onNodeWithText(checkNotNull(work.name))
                val second = compose.onNodeWithText(checkNotNull(personal.name))
                openChoice()
                first.assertIsOff().performClick()
                second.assertIsOff()
                compose.onNodeWithText(context.getString(R.string.action_done)).performClick()
                first.assertDoesNotExist()
                compose.runOnIdle { assertEquals(listOf(CalendarSelection(setOf(work.id))), persisted) }

                openChoice()
                first.assertIsOn()
                second.assertIsOff().performClick()
                pressBack()
                second.assertDoesNotExist()
                compose.runOnIdle { assertEquals(listOf(CalendarSelection(setOf(work.id))), persisted) }
            }
        }
}
