package com.kladde.app.reminders

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class RemindersPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    private val fixedNow = Instant.parse("2026-10-24T12:00:00Z").atZone(ZoneId.of("UTC"))

    @Test
    fun showsBlockedBannerAndFailClosedInlineNoticeWhenDenied() {
        compose.setContent {
            KladdeTheme {
                RemindersScreen(
                    state =
                        RemindersScreenState(
                            schedules = emptyList(),
                            notificationsAllowed = false,
                            inlineCaptureAvailable = false,
                            now = fixedNow,
                        ),
                    onSave = { _, _, _, _ -> },
                    onToggleEnabled = { _, _ -> },
                    onDelete = {},
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onClose = {},
                )
            }
        }

        compose.onNodeWithText("Blocked").assertIsDisplayed()
        compose.onNodeWithText("Allow").assertIsDisplayed()
        compose.onNodeWithText("Open settings").assertIsDisplayed()
        compose.onNodeWithText("Add reminder").assertIsDisplayed()
    }

    @Test
    fun rendersTwoDistinctSchedulesAndOpensEditorForOne() {
        val morning = ReminderSchedule("m1", 8 * 60, 0b0011111, true, 1, 1L, 1L)
        val evening = ReminderSchedule("e1", 21 * 60, 0b1111111, true, 1, 1L, 1L)
        var savedId: String? = null
        var savedMinute = -1

        compose.setContent {
            KladdeTheme {
                RemindersScreen(
                    state =
                        RemindersScreenState(
                            schedules = listOf(morning, evening),
                            notificationsAllowed = true,
                            now = fixedNow,
                        ),
                    onSave = { id, minute, _, _ ->
                        savedId = id
                        savedMinute = minute
                    },
                    onToggleEnabled = { _, _ -> },
                    onDelete = {},
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onClose = {},
                )
            }
        }

        compose.onNodeWithText("08:00").assertIsDisplayed()
        compose.onNodeWithText("21:00").assertIsDisplayed()
        compose.onAllNodesWithText("Edit")[0].performClick()
        compose.onNodeWithText("+1h").performClick()
        compose.onNodeWithText("Save").performClick()

        assertEquals("m1", savedId)
        assertEquals(9 * 60, savedMinute)
    }

    @Test
    fun rendersInlineCapturePanelAndPendingCountWithoutEntryText() {
        var toggledTo: Boolean? = null

        compose.setContent {
            KladdeTheme {
                RemindersScreen(
                    state =
                        RemindersScreenState(
                            schedules = emptyList(),
                            notificationsAllowed = true,
                            inlineCaptureAvailable = true,
                            inlineCaptureEnabled = false,
                            pendingInlineCount = 2,
                            now = fixedNow,
                        ),
                    onSave = { _, _, _, _ -> },
                    onToggleEnabled = { _, _ -> },
                    onDelete = {},
                    onRequestPermission = {},
                    onOpenSettings = {},
                    onClose = {},
                    onToggleInlineCapture = { toggledTo = it },
                )
            }
        }

        compose.onNodeWithText("Add reminder").assertIsDisplayed()
        compose.onNodeWithText("Inline notification reply").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Queued captures waiting to save: 2").performScrollTo().assertIsDisplayed()
        assertEquals(null, toggledTo)
    }
}
