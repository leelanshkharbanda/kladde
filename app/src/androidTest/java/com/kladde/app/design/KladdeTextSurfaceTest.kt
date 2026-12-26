package com.kladde.app.design

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KladdeTextSurfaceTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun kladdeTextResolvesExplicitThenStyleThenLocalContentColorInDarkMode() {
        val explicitColor = KladdeDarkColors.destructiveInk
        val styleColor = KladdeDarkColors.secondaryText
        val localDefault = KladdeDarkColors.mainText

        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true, preferSolidPanels = true) {
                KladdeScreenSurface {
                    Column {
                        KladdeText("Local default")
                        KladdeText("Style color", style = KladdeTheme.typography.body.copy(color = styleColor))
                        KladdeText(
                            "Explicit color",
                            color = explicitColor,
                            style = KladdeTheme.typography.body.copy(color = styleColor),
                        )
                    }
                }
            }
        }

        assertEquals(localDefault, compose.onNodeWithText("Local default").renderedTextColor())
        assertEquals(styleColor, compose.onNodeWithText("Style color").renderedTextColor())
        assertEquals(explicitColor, compose.onNodeWithText("Explicit color").renderedTextColor())
    }

    @Test
    fun alertDialogKladdeTextInheritsReadableDarkModeColors() {
        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true, preferSolidPanels = true) {
                AlertDialog(
                    onDismissRequest = {},
                    title = { KladdeText("Clear history?", style = KladdeTheme.typography.section) },
                    text = { KladdeText("This removes saved visit history.") },
                    confirmButton = {
                        TextButton(onClick = {}) {
                            KladdeText("Clear", style = KladdeTheme.typography.rowTitle)
                        }
                    },
                )
            }
        }

        assertEquals(KladdeDarkColors.mainText, compose.onNodeWithText("Clear history?").renderedTextColor())
        assertEquals(KladdeDarkColors.accent, compose.onNodeWithText("Clear").renderedTextColor())
    }

    private fun SemanticsNodeInteraction.renderedTextColor(): Color {
        val results = mutableListOf<TextLayoutResult>()
        val action = fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult]
        assertTrue("Text node must expose TextLayoutResult", action.action?.invoke(results) == true)
        assertTrue("Expected at least one TextLayoutResult", results.isNotEmpty())
        return results
            .first()
            .layoutInput.style.color
    }
}
