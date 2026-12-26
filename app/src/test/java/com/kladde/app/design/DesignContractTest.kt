package com.kladde.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class DesignContractTest {
    private val projectRoot: File
        get() = File(System.getProperty("kladde.projectRoot") ?: "..").canonicalFile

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
    fun dialogSheetAndSurfaceTokenPairsMeetWcagSc143() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            val surfaces =
                listOf(
                    "canvas" to palette.canvas,
                    "raisedPanel" to palette.raisedPanel,
                    "chipBackground" to palette.chipBackground,
                    "wash" to palette.wash,
                )
            // WCAG 2.2 SC 1.4.3 Technique G18: >= 4.5:1 for normal text.
            for ((surfaceName, surfaceColor) in surfaces) {
                assertTrue(
                    "$mode mainText on $surfaceName contrast < 4.5",
                    contrastRatio(palette.mainText, surfaceColor) >= 4.5,
                )
                assertTrue(
                    "$mode secondaryText on $surfaceName contrast < 4.5",
                    contrastRatio(palette.secondaryText, surfaceColor) >= 4.5,
                )
                assertTrue(
                    "$mode accentInk on $surfaceName contrast < 4.5",
                    contrastRatio(palette.accentInk, surfaceColor) >= 4.5,
                )
                assertTrue(
                    "$mode destructiveInk on $surfaceName contrast < 4.5",
                    contrastRatio(palette.destructiveInk, surfaceColor) >= 4.5,
                )
            }
            // AlertDialog (surfaceContainerHigh = chipBackground) TextButton tint uses primary (accent).
            assertTrue(
                "$mode accent on chipBackground (AlertDialog TextButton) contrast < 4.5",
                contrastRatio(palette.accent, palette.chipBackground) >= 4.5,
            )
            assertTrue(
                "$mode accent on raisedPanel contrast < 4.5",
                contrastRatio(palette.accent, palette.raisedPanel) >= 4.5,
            )
            // Primary button foreground (canvas) on filled button backgrounds.
            assertTrue(
                "$mode canvas on accent contrast < 4.5",
                contrastRatio(palette.canvas, palette.accent) >= 4.5,
            )
            assertTrue(
                "$mode canvas on destructive contrast < 4.5",
                contrastRatio(palette.canvas, palette.destructive) >= 4.5,
            )
            // WCAG 2.2 SC 1.4.3 Technique G145: >= 3.0:1 for large-scale text.
            assertTrue(
                "$mode tertiaryText on canvas contrast < 3.0",
                contrastRatio(palette.tertiaryText, palette.canvas) >= 3.0,
            )
            assertTrue(
                "$mode tertiaryText on raisedPanel contrast < 3.0",
                contrastRatio(palette.tertiaryText, palette.raisedPanel) >= 3.0,
            )
        }
    }

    @Test
    fun kladdeTextColorPrecedencePrefersExplicitThenStyleThenLocalDefault() {
        val explicit = KladdeDarkColors.accentInk
        val styleColor = KladdeDarkColors.secondaryText
        val localDefault = KladdeDarkColors.mainText

        assertEquals(explicit, resolveKladdeTextColor(explicit, styleColor, localDefault))
        assertEquals(styleColor, resolveKladdeTextColor(Color.Unspecified, styleColor, localDefault))
        assertEquals(localDefault, resolveKladdeTextColor(Color.Unspecified, Color.Unspecified, localDefault))
        assertEquals(Color.Unspecified, resolveKladdeTextColor(Color.Unspecified, Color.Unspecified, Color.Unspecified))
    }

    @Test
    fun kladdeThemeProvidesThemeAwareLocalContentColor() {
        val themeSource = File(projectRoot, "app/src/main/java/com/kladde/app/design/KladdeTheme.kt").readText()
        assertTrue(
            "KladdeTheme must provide LocalContentColor provides kladdeColors.mainText inside MaterialTheme",
            themeSource.contains("LocalContentColor provides kladdeColors.mainText"),
        )
    }

    @Test
    fun restoreScreensUseKladdeScreenSurface() {
        val restorePreview = File(projectRoot, "app/src/main/java/com/kladde/app/importer/RestorePreviewScreen.kt").readText()
        val restoreConfirm = File(projectRoot, "app/src/main/java/com/kladde/app/restore/RestoreReplacementConfirmation.kt").readText()
        assertTrue("RestorePreviewScreen must use KladdeScreenSurface", restorePreview.contains("KladdeScreenSurface"))
        assertTrue("RestoreReplacementConfirmation must use KladdeScreenSurface", restoreConfirm.contains("KladdeScreenSurface"))
    }

    @Test
    fun basicTextCallsInMainSourcesSpecifyExplicitForegroundColor() {
        val mainSrc = File(projectRoot, "app/src/main/java")
        val violations = mutableListOf<String>()
        for (file in mainSrc.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }) {
            val relativePath = file.relativeTo(mainSrc).path.replace('\\', '/')
            val source = file.readText()
            for (line in findUncoloredBasicTextCalls(source, relativePath)) {
                violations += "$relativePath:$line"
            }
        }
        assertTrue(
            "Found BasicText calls without an explicit foreground color (use KladdeText or pass an explicit color): $violations",
            violations.isEmpty(),
        )
    }

    @Test
    fun uncoloredBasicTextGuardrailFlagsRegressions() {
        val bad =
            """
            @Composable
            fun Broken() {
                BasicText("Unstyled")
                BasicText("Body without color", style = KladdeTheme.typography.body)
            }
            """.trimIndent()
        assertEquals(listOf(3, 4), findUncoloredBasicTextCalls(bad, "test/Broken.kt"))

        val good =
            """
            @Composable
            fun Safe() {
                val title = KladdeTheme.typography.rowTitle.copy(color = KladdeTheme.colors.mainText)
                BasicText("Direct", style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText))
                BasicText("ColorProducer", color = { KladdeTheme.colors.mainText })
                BasicText("LocalStyleVar", style = title)
                BasicText("LocalStyleCopy", style = title.copy(textAlign = TextAlign.Center))
                KladdeText("Theme-aware default")
            }
            """.trimIndent()
        assertEquals(emptyList<Int>(), findUncoloredBasicTextCalls(good, "test/Safe.kt"))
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

    private fun findUncoloredBasicTextCalls(
        source: String,
        relativePath: String,
    ): List<Int> {
        val coloredStyleVars =
            Regex("""\bval\s+(\w+)\s*=\s*[^\n]*\bcolor\s*=""")
                .findAll(source)
                .map { it.groupValues[1] }
                .toSet()
        val callPattern = Regex("""\bBasicText\s*\(""")
        val colorArgPattern = Regex("""\bcolor\s*=""")
        val violations = mutableListOf<Int>()
        for (match in callPattern.findAll(source)) {
            val openParen = source.indexOf('(', match.range.first)
            val closeParen = findMatchingParen(source, openParen)
            if (closeParen < 0) continue
            val callText = source.substring(match.range.first, closeParen + 1)
            val hasDirectColor = colorArgPattern.containsMatchIn(callText)
            val usesColoredStyleVar =
                coloredStyleVars.any { varName ->
                    Regex("""\bstyle\s*=\s*$varName\b|,\s*$varName\s*\)""").containsMatchIn(callText)
                }
            // Color emoji glyph badge in AlbumTagActivity renders multicolor emoji, not monochrome ink.
            val isColorEmojiAllowlisted =
                relativePath == "com/kladde/app/tags/AlbumTagActivity.kt" && callText.startsWith("BasicText(emoji,")
            if (!hasDirectColor && !usesColoredStyleVar && !isColorEmojiAllowlisted) {
                val lineNumber = source.substring(0, match.range.first).count { it == '\n' } + 1
                violations += lineNumber
            }
        }
        return violations
    }

    private fun findMatchingParen(
        source: String,
        openIndex: Int,
    ): Int {
        var depth = 0
        var i = openIndex
        var inString = false
        var escaped = false
        while (i < source.length) {
            val ch = source[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> {
                        inString = true
                    }

                    '(' -> {
                        depth++
                    }

                    ')' -> {
                        depth--
                        if (depth == 0) return i
                    }
                }
            }
            i++
        }
        return -1
    }

    @Test
    fun tertiaryTextAndDestructiveMeetWcagContrastAcrossAllSurfaces() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            val frostedFill = if (palette.isDark) DarkFrostedGlassFill else LightFrostedGlassFill
            val surfaces =
                listOf(
                    "canvas" to palette.canvas,
                    "raisedPanel" to palette.raisedPanel,
                    "chipBackground" to palette.chipBackground,
                    "wash" to palette.wash,
                    "frostedOverWhite" to frostedFill.compositeOver(Color.White),
                    "frostedOverBlack" to frostedFill.compositeOver(Color.Black),
                )
            for ((surfaceName, surface) in surfaces) {
                assertTrue(
                    "$mode tertiaryText on $surfaceName contrast < 4.5 (${contrastRatio(palette.tertiaryText, surface)})",
                    contrastRatio(palette.tertiaryText, surface) >= 4.5,
                )
                assertTrue(
                    "$mode destructive on $surfaceName contrast < 4.5 (${contrastRatio(palette.destructive, surface)})",
                    contrastRatio(palette.destructive, surface) >= 4.5,
                )
                assertTrue(
                    "$mode destructiveInk on $surfaceName contrast < 4.5 (${contrastRatio(palette.destructiveInk, surface)})",
                    contrastRatio(palette.destructiveInk, surface) >= 4.5,
                )
            }
            assertTrue(
                "$mode canvas on destructive contrast < 4.5 (${contrastRatio(palette.canvas, palette.destructive)})",
                contrastRatio(palette.canvas, palette.destructive) >= 4.5,
            )
        }
    }

    @Test
    fun selectedAccentChipsAndFrostedGlassMeetWcagTextContrast() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            val frostedFill = if (palette.isDark) DarkFrostedGlassFill else LightFrostedGlassFill
            val frostedWhite = frostedFill.compositeOver(Color.White)
            val frostedBlack = frostedFill.compositeOver(Color.Black)

            for ((underlayName, panel) in listOf("white" to frostedWhite, "black" to frostedBlack)) {
                assertTrue(
                    "$mode mainText on frosted $underlayName < 4.5",
                    contrastRatio(palette.mainText, panel) >= 4.5,
                )
                assertTrue(
                    "$mode secondaryText on frosted $underlayName < 4.5",
                    contrastRatio(palette.secondaryText, panel) >= 4.5,
                )
                assertTrue(
                    "$mode tertiaryText on frosted $underlayName < 4.5",
                    contrastRatio(palette.tertiaryText, panel) >= 4.5,
                )
                assertTrue(
                    "$mode accentInk on frosted $underlayName < 4.5",
                    contrastRatio(palette.accentInk, panel) >= 4.5,
                )
            }

            val chipTints = listOf(0.14f, if (palette.isDark) 0.16f else 0.10f)
            val backings =
                listOf(
                    "canvas" to palette.canvas,
                    "raisedPanel" to palette.raisedPanel,
                    "chipBackground" to palette.chipBackground,
                    "wash" to palette.wash,
                    "frostedOverWhite" to frostedWhite,
                )
            for (alpha in chipTints) {
                for ((backingName, backing) in backings) {
                    val chipBg = palette.accent.copy(alpha = alpha).compositeOver(backing)
                    assertTrue(
                        "$mode accentInk on accent@$alpha over $backingName < 4.5 (${contrastRatio(palette.accentInk, chipBg)})",
                        contrastRatio(palette.accentInk, chipBg) >= 4.5,
                    )
                }
            }
        }
    }

    @Test
    fun componentBoundariesAndSharedBordersMeetWcagNonTextContrast() {
        for (palette in listOf(KladdeLightColors, KladdeDarkColors)) {
            val mode = if (palette.isDark) "dark" else "light"
            val frostedFill = if (palette.isDark) DarkFrostedGlassFill else LightFrostedGlassFill
            val surfaces =
                listOf(
                    "canvas" to palette.canvas,
                    "raisedPanel" to palette.raisedPanel,
                    "chipBackground" to palette.chipBackground,
                    "wash" to palette.wash,
                    "frostedOverWhite" to frostedFill.compositeOver(Color.White),
                    "frostedOverBlack" to frostedFill.compositeOver(Color.Black),
                )
            for ((surfaceName, surface) in surfaces) {
                assertTrue(
                    "$mode controlOutline on $surfaceName < 3.0 (${contrastRatio(palette.controlOutline, surface)})",
                    contrastRatio(palette.controlOutline, surface) >= 3.0,
                )
                assertTrue(
                    "$mode boundaryInk on $surfaceName < 3.0 (${contrastRatio(palette.boundaryInk, surface)})",
                    contrastRatio(palette.boundaryInk, surface) >= 3.0,
                )
                assertTrue(
                    "$mode accentInk border on $surfaceName < 3.0 (${contrastRatio(palette.accentInk, surface)})",
                    contrastRatio(palette.accentInk, surface) >= 3.0,
                )
                for (mood in 1..5) {
                    val ring = palette.moodRingColor(mood)
                    val moodPillBg = palette.moodFill(mood).copy(alpha = 0.20f).compositeOver(surface)
                    assertTrue(
                        "$mode mood $mood ring border on $surfaceName < 3.0 (${contrastRatio(ring, surface)})",
                        contrastRatio(ring, surface) >= 3.0,
                    )
                    assertTrue(
                        "$mode mood $mood ring border on pill fill over $surfaceName < 3.0 (${contrastRatio(ring, moodPillBg)})",
                        contrastRatio(ring, moodPillBg) >= 3.0,
                    )
                }
            }
        }
    }
}
