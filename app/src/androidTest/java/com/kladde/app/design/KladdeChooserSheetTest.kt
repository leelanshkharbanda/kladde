package com.kladde.app.design

import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import kotlin.math.abs

class KladdeChooserSheetTest {
    private val motionScale =
        object : MotionDurationScale {
            override var scaleFactor by mutableFloatStateOf(1f)
        }

    @get:Rule val compose = createComposeRule(effectContext = motionScale)
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val good get() = context.getString(R.string.mood_good)
    private val done get() = compose.onNodeWithText(context.getString(R.string.action_done))
    private val clear get() = compose.onNodeWithText(context.getString(R.string.action_clear))
    private val cancel get() = compose.onNodeWithContentDescription(context.getString(R.string.action_cancel))
    private val heading get() = compose.onNodeWithText("Mood chooser")
    private var commits = 0
    private var committed: Int? = null

    private fun openSheet(reduced: Boolean = false) {
        motionScale.scaleFactor = if (reduced) 0f else 1f
        compose.setContent {
            var open by remember { mutableStateOf(false) }
            var text by remember { mutableStateOf("") }
            KladdeTheme(reducedMotion = reduced) {
                Column {
                    BasicTextField(text, onValueChange = { text = it })
                    TextButton(onClick = { open = true }) { Text("Open chooser") }
                }
                if (open) {
                    var staged by remember { mutableStateOf(committed) }
                    MoodChoiceSheet(
                        title = "Mood chooser",
                        stagedMood = staged,
                        onStage = { staged = it },
                        canConfirm = staged != null || committed != null,
                        onDone = {
                            committed = staged
                            commits++
                            open = false
                        },
                        onCancel = { open = false },
                    )
                }
            }
        }
        compose.onNode(hasSetTextAction()).performClick().performTextInput("draft")
        reopen()
    }

    private fun reopen() {
        compose.onNodeWithText("Open chooser").performClick()
        heading.assertIsDisplayed()
    }

    @Test fun stagedGoodCanBeDiscardedAndOnlyDoneAppliesClearing() {
        openSheet()
        done.assertIsNotEnabled()
        compose.onNodeWithText(good).performClick().assertIsSelected()
        cancel.performClick()
        compose.onNode(hasSetTextAction()).assertTextEquals("draft").assertIsFocused()
        compose.runOnIdle { assertEquals(0, commits) }

        reopen()
        done.assertIsNotEnabled()
        compose.onNodeWithText(good).performClick()
        done.performClick()
        compose.runOnIdle {
            assertEquals(4, committed)
            assertEquals(1, commits)
        }

        reopen()
        clear.performClick()
        cancel.performClick()
        reopen()
        compose.onNodeWithText(good).assertIsSelected()
        clear.performClick()
        done.performClick()
        compose.runOnIdle {
            assertEquals(null, committed)
            assertEquals(2, commits)
        }
    }

    @Test fun nativeBackAndDownwardFlingDiscardTheChoice() {
        openSheet()
        compose.onNodeWithText(good).performClick()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        heading.assertDoesNotExist()
        compose.onNode(hasSetTextAction()).assertTextEquals("draft").assertIsFocused()

        reopen()
        done.assertIsNotEnabled()
        compose.onNodeWithText(good).performClick()
        heading.performTouchInput {
            down(center)
            repeat(5) { moveBy(Offset(0f, 16.dp.toPx()), delayMillis = 12) }
            up()
        }
        compose.waitForIdle()
        heading.assertDoesNotExist()
        compose.runOnIdle { assertEquals(0, commits) }
    }

    @Test fun androidExportsEachMoodOnceWithItsOwnNameAndSelectedState() {
        openSheet(reduced = true)
        val names =
            listOf(
                R.string.mood_very_bad,
                R.string.mood_bad,
                R.string.mood_okay,
                R.string.mood_good,
                R.string.mood_very_good,
            ).map(context::getString)

        fun AccessibilityNodeInfo.subtree(): Sequence<AccessibilityNodeInfo> =
            sequence {
                yield(this@subtree)
                repeat(childCount) { getChild(it)?.let { child -> yieldAll(child.subtree()) } }
            }

        fun radio(name: String) =
            instrumentation.uiAutomation.rootInActiveWindow
                ?.subtree()
                ?.singleOrNull { it.text?.toString() == name && it.isCheckable && it.isEnabled && it.isVisibleToUser }

        compose.waitUntil(5_000) { names.all { radio(it)?.getChecked() == AccessibilityNodeInfo.CHECKED_STATE_FALSE } }
        for (name in names) {
            val choice = compose.onNodeWithText(name)
            val label = context.getString(R.string.choose_mood_action, name)
            assertEquals(label, choice.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
            val unselected = checkNotNull(radio(name))
            assertTrue(unselected.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK && it.label == label })
            assertTrue(unselected.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            choice.assertIsSelected()
            compose.waitUntil(5_000) {
                names.all {
                    val expected =
                        if (it == name) {
                            AccessibilityNodeInfo.CHECKED_STATE_TRUE
                        } else {
                            AccessibilityNodeInfo.CHECKED_STATE_FALSE
                        }
                    radio(it)?.getChecked() == expected
                }
            }
        }
        compose.runOnIdle { assertEquals(0, commits) }
    }

    @Test fun reducedMotionStillTracksAndReversesBeforeRelease() {
        openSheet(reduced = true)
        val rest = heading.getUnclippedBoundsInRoot().top
        heading.performTouchInput {
            down(center)
            moveBy(Offset(0f, 48.dp.toPx()), delayMillis = 120)
        }
        val pulled = heading.getUnclippedBoundsInRoot().top
        assertTrue(pulled - rest >= 24.dp)
        heading.performTouchInput { moveBy(Offset(0f, -18.dp.toPx()), delayMillis = 120) }
        val reversed = heading.getUnclippedBoundsInRoot().top
        assertEquals(18f, (pulled - reversed).value, 2f)
        compose.mainClock.autoAdvance = false
        try {
            heading.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(32)
            assertEquals(rest.value, heading.getUnclippedBoundsInRoot().top.value, 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.runOnIdle { assertEquals(0, commits) }
    }

    @Test fun catchDownwardFlingAtTheMovingHeadingAndPullItOpenAgain() {
        openSheet()
        val rest = heading.getUnclippedBoundsInRoot().top
        compose.mainClock.autoAdvance = false
        try {
            heading.performTouchInput {
                down(center)
                repeat(5) { moveBy(Offset(0f, 14.dp.toPx()), delayMillis = 12) }
                up()
            }
            compose.mainClock.advanceTimeBy(32)
            val catch = heading.getUnclippedBoundsInRoot().top
            assertTrue(catch - rest > 40.dp)
            heading.performTouchInput {
                down(center)
                moveBy(Offset(0f, -22.dp.toPx()), delayMillis = 32)
            }
            compose.mainClock.advanceTimeByFrame()
            val recaptured = heading.getUnclippedBoundsInRoot().top
            assertEquals(22f, (catch - recaptured).value, 3f)
            heading.performTouchInput {
                moveBy(Offset(0f, -(recaptured - rest + 12.dp).toPx()), delayMillis = 64)
                up()
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        assertTrue(abs((heading.getUnclippedBoundsInRoot().top - rest).value) < 2f)
        compose.onNodeWithText(good).performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(0, commits) }
    }
}
