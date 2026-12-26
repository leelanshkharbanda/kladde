package com.kladde.app.feed

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import kotlin.math.roundToInt

/** Actual FeedEmpty component, on the journal canvas; no vault, entries, toolbar or composer. */
class FeedEmptyEvidenceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun emptyMarkPreservesHeadingHintAndDecorativeSemantics() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val arguments = InstrumentationRegistry.getArguments()
        val captureEvidence = arguments.getString("kladdeFeedEmptyEvidence") == "true"
        val dark = mutableStateOf(false)
        var fontScale = 0f
        compose.setContent {
            fontScale = LocalDensity.current.fontScale
            KladdeTheme(darkTheme = dark.value, reducedMotion = true) {
                Box(
                    Modifier.fillMaxSize().background(KladdeTheme.colors.canvas),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        Modifier
                            .widthIn(max = KladdeSpacing.maxContentWidth)
                            .fillMaxWidth()
                            .padding(horizontal = KladdeSpacing.screenGutter),
                    ) {
                        FeedEmpty()
                    }
                }
            }
        }
        for (theme in listOf("light", "dark")) {
            compose.runOnIdle { dark.value = theme == "dark" }
            val heading =
                compose
                    .onNodeWithText(context.getString(R.string.app_name))
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val hint =
                compose
                    .onNodeWithText(context.getString(R.string.feed_empty_hint))
                    .assertIsDisplayed()
                    .getUnclippedBoundsInRoot()
            val root = compose.onRoot().getUnclippedBoundsInRoot()
            // Existing top inset 54dp + 44dp mark slot + 12dp gap; allow density rounding.
            assertEquals(110f, (heading.top - root.top).value, 1f)
            assertEquals(6f, (hint.top - heading.bottom).value, 1f)
            compose
                .onAllNodes(
                    hasClickAction() or SemanticsMatcher.keyIsDefined(SemanticsProperties.Focused) or
                        SemanticsMatcher.keyIsDefined(SemanticsProperties.ContentDescription),
                    useUnmergedTree = true,
                ).assertCountEquals(0)
            if (captureEvidence) {
                val actualScale = compose.runOnIdle { fontScale }
                arguments.getString("kladdeFeedEmptyEvidenceFontScale")?.toFloat()?.let { expected ->
                    assertEquals(expected, actualScale, 0.01f)
                }
                val percent = (actualScale * 100).roundToInt()
                val image = compose.onRoot().captureToImage().asAndroidBitmap()
                context.openFileOutput("feed-empty-component-$theme-font-$percent.png", Context.MODE_PRIVATE).use {
                    check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                }
            }
        }
    }
}
