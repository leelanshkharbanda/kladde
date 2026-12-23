package com.kladde.app.composer

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MoodChoiceSheet
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ComposerTactilePresentationTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun dismissingNativeMoodSheetDoesNotCommitStagedMood() {
        val open = mutableStateOf(true)
        val committed = mutableListOf<Int?>()
        val staged = mutableStateOf<Int?>(4)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                if (open.value) {
                    MoodChoiceSheet(
                        title = context.getString(R.string.composer_mood),
                        stagedMood = staged.value,
                        onStage = { staged.value = it },
                        canConfirm = true,
                        onDone = { committed += staged.value },
                        onCancel = { open.value = false },
                    )
                }
            }
        }
        val candidate = compose.onNodeWithText(context.getString(R.string.mood_very_good))
        candidate.assertIsNotSelected().performClick().assertIsSelected()
        compose.onNodeWithContentDescription(context.getString(R.string.action_cancel)).performClick()
        compose.runOnIdle {
            assertEquals(emptyList<Int?>(), committed)
            assertEquals(false, open.value)
        }
    }

    @Test
    fun compactRtlToolbarKeepsToolsShortcutsAndSendOnScreen() {
        compose.setContent {
            KladdeTheme(darkTheme = true, preferSolidPanels = true) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Box(Modifier.width(236.dp)) {
                        ComposerToolbarLayout(
                            horizontalGap = 6.dp,
                            verticalGap = 4.dp,
                            progress = { 1f },
                            left = { Box(Modifier.size(144.dp, 48.dp)) { Text("Writer tools") } },
                            shortcuts = { Box(Modifier.size(96.dp, 48.dp)) { Text("Shortcuts") } },
                            right = { Box(Modifier.size(96.dp, 48.dp)) { Text("Send") } },
                        )
                    }
                }
            }
        }
        compose.onNodeWithText("Writer tools").assertIsDisplayed()
        compose.onNodeWithText("Shortcuts").assertIsDisplayed()
        compose.onNodeWithText("Send").assertIsDisplayed()
    }
}
