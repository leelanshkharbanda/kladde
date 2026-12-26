package com.kladde.app.placement

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.PlaceSource
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftPlace
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class PlacePickerPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun optionalCoordinatesOpenOnDemandAndCommitTheSameManualPlace() {
        var applied: DraftPlace? = null
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PlacePickerDialog(null, false, onCancel = {}, onApply = { applied = it })
            }
        }
        val latitude = context.getString(R.string.placement_latitude_field)
        val longitude = context.getString(R.string.placement_longitude_field)
        compose.onNodeWithText(latitude).assertDoesNotExist()
        compose.onNodeWithText(longitude).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.recall_enter_coordinates)).assertIsDisplayed().performClick()
        compose.onNode(hasSetTextAction() and hasText(latitude)).performScrollTo().performTextReplacement("12.5")
        compose.onNode(hasSetTextAction() and hasText(longitude)).performScrollTo().performTextReplacement("-34.25")
        compose.runOnIdle { assertNull(applied) }
        compose.onNodeWithText(context.getString(R.string.composer_apply)).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(DraftPlace(125000000, -342500000, PlaceSource.MANUAL.code), applied)
        }
    }

    @Test
    fun anExistingPlaceKeepsCoordinatesVisibleWithoutAnotherAction() {
        val initial = DraftPlace(125000000, -342500000, PlaceSource.MANUAL.code, "Synthetic walk")
        var applied: DraftPlace? = null
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                PlacePickerDialog(initial, false, onCancel = {}, onApply = { applied = it })
            }
        }
        compose.onNodeWithText(context.getString(R.string.placement_latitude_field)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.placement_longitude_field)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.recall_enter_coordinates)).assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.composer_apply)).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(initial, applied) }
    }
}
