package com.kladde.app.people

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class PeopleDirectoryIdentityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun shortHandlesRemainReadableAtOrdinarySize() = verify(listOf("anna-east", "anna-west"), width = 360, scale = 1f, dark = false)

    @Test fun longDistinctHandlesRemainReadableAtLargeSizeLight() =
        verify(
            listOf("anna-university-photography-east", "anna-university-photography-west"),
            width = 300,
            scale = 2f,
            dark = false,
        )

    @Test fun longDistinctHandlesRemainReadableAtLargeSizeDark() =
        verify(
            listOf("anna-university-photography-east", "anna-university-photography-west"),
            width = 300,
            scale = 2f,
            dark = true,
        )

    private fun assertUnabridged(
        text: String,
        layout: TextLayoutResult,
    ) {
        // A rounded paragraph height can report visual overflow even without a truncated glyph.
        assertFalse(
            "Visible text must not be ellipsized: $text",
            (0 until layout.lineCount).any(layout::isLineEllipsized),
        )
        assertEquals(
            "The final visible character must be present: $text",
            text.length,
            layout.getLineEnd(layout.lineCount - 1, visibleEnd = true),
        )
    }

    private fun verify(
        handles: List<String>,
        width: Int,
        scale: Float,
        dark: Boolean,
    ) = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "Anna Morgan"
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = fixture.open(VaultOpenMode.CREATE)
            val people = PeopleRepository(db)
            val ids = handles.map { (people.create(it, name) as PersonWriteResult.Saved).personId }
            assertEquals(2, ids.distinct().size)
            val opened = mutableListOf<String>()
            val showing = mutableStateOf(true)
            compose.setContent {
                val density = LocalDensity.current
                if (showing.value) {
                    CompositionLocalProvider(
                        LocalDensity provides
                            if (density.fontScale == scale) density else Density(density.density, scale),
                    ) {
                        KladdeTheme(darkTheme = dark, reducedMotion = true) {
                            Box(Modifier.width(width.dp)) {
                                PeopleDirectoryScreen(people, db.media, { opened += it }, {})
                            }
                        }
                    }
                }
            }
            try {
                for (handle in handles) {
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText("@$handle", useUnmergedTree = true).fetchSemanticsNodes().size == 1
                    }
                    val layouts = mutableListOf<TextLayoutResult>()
                    compose
                        .onNodeWithText("@$handle", useUnmergedTree = true)
                        .assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    val layout = layouts.single()
                    assertUnabridged("@$handle", layout)
                    if (scale == 2f) {
                        assertTrue("The full-width handle should use at most three lines", layout.lineCount <= 3)
                        assertTrue(
                            "A handle should not strand a single character on its own line",
                            (0 until layout.lineCount).all { line ->
                                layout.getLineEnd(line, visibleEnd = true) - layout.getLineStart(line) > 1
                            },
                        )
                    } else {
                        assertEquals(1, layout.lineCount)
                    }
                    val count = context.resources.getQuantityString(R.plurals.people_entry_count, 0, 0)
                    compose
                        .onNodeWithContentDescription("$name, @$handle, $count")
                        .assertIsDisplayed()
                        .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                        .assertHeightIsAtLeast(48.dp)
                        .assertWidthIsAtLeast(48.dp)
                        .performTouchInput { click() }
                }
                val names = compose.onAllNodesWithText(name, useUnmergedTree = true)
                assertEquals(2, names.fetchSemanticsNodes().size)
                for (index in handles.indices) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    names[index].performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    assertUnabridged(name, layouts.single())
                }
                compose.runOnIdle { assertEquals(ids, opened) }
            } finally {
                compose.runOnIdle { showing.value = false }
                compose.waitForIdle()
            }
        }
    }
}
