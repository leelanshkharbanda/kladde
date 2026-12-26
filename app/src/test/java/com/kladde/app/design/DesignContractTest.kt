package com.kladde.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class DesignContractTest {
    private fun relativeLuminance(color: Color): Double {
        fun channel(c: Float): Double = if (c <= 0.03928f) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        return 0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)
    }

    private fun contrastRatio(
        fg: Color,
        bg: Color,
    ): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    @Test
    fun lightAndDarkTokensMeetWcagTextContrast() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            assertTrue("$mode mainText contrast < 4.5", contrastRatio(palette.mainText, palette.canvas) >= 4.5)
            assertTrue("$mode secondaryText contrast < 4.5", contrastRatio(palette.secondaryText, palette.canvas) >= 4.5)
            assertTrue("$mode accent contrast < 4.5", contrastRatio(palette.accent, palette.canvas) >= 4.5)
            assertTrue("$mode destructive contrast < 4.5", contrastRatio(palette.destructive, palette.canvas) >= 4.5)

            assertTrue("$mode weather pill contrast < 4.5", contrastRatio(palette.pillWeatherFg, palette.pillWeatherBg) >= 4.5)
            assertTrue("$mode steps pill contrast < 4.5", contrastRatio(palette.pillStepsFg, palette.pillStepsBg) >= 4.5)
            assertTrue("$mode entries pill contrast < 4.5", contrastRatio(palette.pillEntriesFg, palette.pillEntriesBg) >= 4.5)
            assertTrue("$mode photos pill contrast < 4.5", contrastRatio(palette.pillPhotosFg, palette.pillPhotosBg) >= 4.5)
            assertTrue("$mode events pill contrast < 4.5", contrastRatio(palette.pillEventsFg, palette.pillEventsBg) >= 4.5)
            assertTrue("$mode workout pill contrast < 4.5", contrastRatio(palette.pillWorkoutFg, palette.pillWorkoutBg) >= 4.5)
        }
    }

    @Test
    fun moodFacesRetainHighContrastDarkInkOnAllFiveLevels() {
        for (mood in 1..5) {
            val fill = KladdeLightColors.moodFill(mood)
            val ink = KladdeLightColors.moodInk
            assertTrue(
                "Mood $mood ink contrast < 4.5",
                contrastRatio(ink, fill) >= 4.5,
            )
        }
    }

    @Test
    fun meaningfulMoodStrokesContrastAgainstTheirCalendarCanvas() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            for (mood in 1..5) {
                assertTrue(
                    "Mood $mood ring contrast < 3 against canvas (dark=${palette.isDark})",
                    contrastRatio(palette.moodRingColor(mood), palette.canvas) >= 3,
                )
            }
        }
    }

    @Test
    fun focusRingAndPrimarySeparatorMeetWcagNonTextContrast() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            assertTrue(
                "$mode accent focus ring contrast against canvas < 5.0",
                contrastRatio(palette.accent, palette.canvas) >= 5.0,
            )
            assertTrue(
                "$mode accent focus ring contrast against raisedPanel < 5.0",
                contrastRatio(palette.accent, palette.raisedPanel) >= 5.0,
            )
            assertTrue(
                "$mode accent focus ring contrast against chipBackground < 5.0",
                contrastRatio(palette.accent, palette.chipBackground) >= 5.0,
            )
            assertTrue(
                "$mode canvas inner separator contrast against accent fill < 3.0",
                contrastRatio(palette.canvas, palette.accent) >= 3.0,
            )
            assertTrue(
                "$mode canvas inner separator contrast against destructive fill < 3.0",
                contrastRatio(palette.canvas, palette.destructive) >= 3.0,
            )
        }
    }

    @Test
    fun floatingPanelFallbackIsOpaqueAndBothModesKeepTextReadable() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val solid = palette.floatingPanel(useTranslucent = false)
            val transparent = palette.floatingPanel(useTranslucent = true)
            assertEquals(1f, solid.alpha, 0f)
            assertEquals(0.94f, transparent.alpha, 0.005f)
            for (underlay in listOf(Color.Black, Color.White)) {
                val panel = transparent.compositeOver(underlay)
                assertTrue(contrastRatio(palette.mainText, panel) >= 4.5)
                assertTrue(contrastRatio(palette.secondaryText, panel) >= 4.5)
            }
        }
    }
}
