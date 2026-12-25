package com.kladde.app.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.PublishResult
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EntryEditConflictActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun reviewDoesNotCopyAndExplicitCopyForwardsTheDisplayedDraftStamp() {
        val earlier = DraftStamp(DraftId("fixture-edit"), 1, listOf("fixture-first", "fixture-second"))
        val current = earlier.copy(revision = 2, mediaIds = earlier.mediaIds.reversed())
        val stamp = mutableStateOf(earlier)
        val writable = mutableStateOf(false)
        val reviewed = mutableListOf<String>()
        val copyRequests = mutableListOf<DraftStamp>()
        val conflict = PublishResult.EditConflict("fixture-existing-entry", 3)
        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true) {
                EntryEditConflictActions(
                    conflict,
                    stamp.value,
                    canReview = true,
                    canSaveAsNew = writable.value,
                    onReview = { reviewed += it },
                    onSaveAsNew = { copyRequests += it },
                )
            }
        }
        compose.onNodeWithText(label(R.string.detail_edit_conflict)).assertIsDisplayed()
        val save = compose.onNodeWithText(label(R.string.detail_save_as_new)).assertIsNotEnabled()
        compose.onNodeWithText(label(R.string.detail_review_changes)).performClick()
        compose.runOnIdle {
            assertEquals(listOf(conflict.entryId), reviewed)
            assertEquals(emptyList<DraftStamp>(), copyRequests)
            stamp.value = current
            writable.value = true
        }

        save.performClick()
        compose.runOnIdle { assertEquals(listOf(current), copyRequests) }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)
}
