package com.kladde.app.design

import android.content.res.Configuration
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

class KladdeDesignTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun moodPairsKeepTheirOrderAndTheFifthChoiceIsCentered() {
        compose.setContent {
            var selected by remember { mutableStateOf<Int?>(null) }
            KladdeTheme {
                MoodChoices(selected, { selected = it }, Modifier.width(320.dp))
            }
        }

        val boxes =
            (1..5).map { n ->
                mood(n).assertIsDisplayed().assertHeightIsAtLeast(84.dp).getUnclippedBoundsInRoot()
            }
        assertEquals(boxes[0].top, boxes[1].top)
        assertEquals(boxes[2].top, boxes[3].top)
        assertTrue(boxes[0].top < boxes[2].top && boxes[2].top < boxes[4].top)
        assertTrue(boxes[0].left > boxes[2].left)
        assertTrue(boxes[1].right < boxes[3].right)
        assertEquals(boxes[2].left, boxes[4].left)
        assertEquals(boxes[3].right, boxes[4].right)
        mood(5).performClick().assertIsSelected()
    }

    @Test
    fun moodAccessibilityNumbersChoicesInReadingOrderAcrossVisualRows() {
        compose.setContent {
            var selected by remember { mutableStateOf<Int?>(null) }
            KladdeTheme(darkTheme = true) {
                MoodChoices(selected, { selected = it }, Modifier.width(320.dp))
            }
        }

        compose
            .onNode(
                SemanticsMatcher("a list of five mood choices") { node ->
                    val collection = node.config.getOrNull(SemanticsProperties.CollectionInfo)
                    collection?.rowCount == 5 && collection.columnCount == 1
                },
            ).assertExists()

        (1..5).forEach { level ->
            val choice =
                mood(level)
                    .assertIsDisplayed()
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
            val semantics = choice.fetchSemanticsNode().config
            val item = semantics[SemanticsProperties.CollectionItemInfo]
            assertEquals(level - 1, item.rowIndex)
            assertEquals(0, item.columnIndex)
            assertEquals((level - 1).toFloat(), semantics[SemanticsProperties.TraversalIndex])
            assertEquals(Role.RadioButton, semantics[SemanticsProperties.Role])
            choice.performClick().assertIsSelected()
            (1..5).filter { it != level }.forEach { mood(it).assertIsNotSelected() }
        }
    }

    @Test
    fun longGermanLabelsAtLargeTextAreSeparateReachableChoicesInRtl() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = Configuration(base.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val german = base.createConfigurationContext(configuration)
        compose.setContent {
            val density = LocalDensity.current.density
            var selected by remember { mutableStateOf<Int?>(null) }
            CompositionLocalProvider(
                LocalDensity provides Density(density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
                LocalContext provides german,
                LocalConfiguration provides configuration,
            ) {
                KladdeTheme(darkTheme = true, reducedMotion = true, preferSolidPanels = true) {
                    MoodChoices(selected, { selected = it }, Modifier.width(272.dp))
                }
            }
        }
        val first = compose.onNodeWithText("Sehr schlecht").assertIsDisplayed()
        val second = compose.onNodeWithText("Schlecht").assertIsDisplayed()
        assertTrue(first.getUnclippedBoundsInRoot().bottom <= second.getUnclippedBoundsInRoot().top)
        second.performClick().assertIsSelected()
    }

    @Test
    fun compactDayRemainsAButtonWithOneFullSummaryAndDisabledActionDoesNotFire() {
        val summary = "Today, 780 steps, 12 entries, 6 photos, Alex, Lee, Mira"
        val portraits = listOf(Color(0xFF1675AA), Color(0xFFA34532), Color(0xFF41682F))
        compose.setContent {
            var result by remember { mutableStateOf("Waiting") }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                KladdeTheme(darkTheme = false, reducedMotion = true, preferSolidPanels = true) {
                    Column(Modifier.width(256.dp)) {
                        DaySummaryPill(
                            dayLabel = "Today",
                            entryCount = 12,
                            stepsLabel = "780",
                            photoCount = 6,
                            eventCount = 1,
                            workoutCount = 1,
                            peopleLabels = listOf("A", "L", "M"),
                            peoplePortraits = portraits.map(::ColorPainter),
                            accessibleSummary = summary,
                            isHeading = true,
                            onLongClickLabel = "Day options",
                            onLongClick = { result = "Opened day options" },
                            onClick = { result = "Expanded day" },
                        )
                        FloatingIconButton(
                            onClick = { result = "Unexpected save" },
                            contentDescription = "Save",
                            enabled = false,
                            size = 36.dp,
                        ) { DesignGlyph(DesignIcon.Save) }
                        BasicText(result)
                    }
                }
            }
        }
        compose
            .onNodeWithContentDescription("Save")
            .assertIsNotEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performTouchInput { click() }
        compose.onNodeWithText("Waiting").assertIsDisplayed()
        val day =
            compose
                .onNodeWithContentDescription(summary)
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
        val pixels = day.captureToImage().toPixelMap()
        val shown = hashSetOf<Color>()
        for (y in 0 until pixels.height) for (x in 0 until pixels.width) shown += pixels[x, y]
        portraits.forEach { assertTrue("A compact portrait was clipped out", it in shown) }
        assertTrue("The three-digit step badge was clipped out", KladdeLightColors.pillStepsBg in shown)
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation

        fun summaryNodes() = namedNativeNodes(automation.rootInActiveWindow, summary)
        compose.waitUntil(5_000) { summaryNodes().isNotEmpty() }
        val platformDay = summaryNodes().single()
        assertEquals("android.widget.Button", platformDay.className.toString())
        assertTrue(
            "The named day is not one enabled, focusable native action",
            platformDay.isEnabled && platformDay.isFocusable && platformDay.isClickable,
        )
        assertTrue(platformDay.isHeading)
        assertTrue(platformDay.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK })
        assertTrue(
            platformDay.actionList.any {
                it.id == AccessibilityNodeInfo.ACTION_LONG_CLICK && it.label?.toString() == "Day options"
            },
        )
        assertTrue(platformDay.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK))
        compose.onNodeWithText("Opened day options").assertIsDisplayed()
        assertTrue(summaryNodes().single().performAction(AccessibilityNodeInfo.ACTION_CLICK))
        compose.onNodeWithText("Expanded day").assertIsDisplayed()
    }

    @Test
    fun sharedAvatarAndStackKeepOneWholeGraphemeInTheUiLocale() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val turkish = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("tr-TR")) }
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides turkish) {
                KladdeTheme {
                    Column {
                        AvatarBadge("  👩‍🔬 lab ")
                        AvatarBadge("  ")
                        AvatarBadge("Robin")
                        StackedAvatars(labels = listOf("🇮🇳 notes", "e\u0301lan", "istanbul"))
                        AvatarBadge("Hidden", portrait = ColorPainter(Color.Red))
                    }
                }
            }
        }
        listOf("👩‍🔬", "·", "R", "🇮🇳", "E\u0301", "İ").forEach {
            compose.onNodeWithText(it).assertIsDisplayed()
        }
        compose.onNodeWithText("H").assertDoesNotExist()
    }

    @Test
    fun frostedVellumShowsTheBackdropButSolidModeBlocksItInBothThemes() {
        val dark = mutableStateOf(false)
        val solid = mutableStateOf(false)
        compose.setContent {
            KladdeTheme(darkTheme = dark.value, preferSolidPanels = solid.value) {
                Box(Modifier.size(260.dp, 164.dp).testTag("vellum")) {
                    TwoToneBackdrop()
                    Box(
                        Modifier
                            .align(Alignment.Center)
                            .size(184.dp, 96.dp)
                            .matteGlass(shape = RoundedCornerShape(26.dp), frosted = true),
                    )
                }
            }
        }

        fun snapshot() = compose.onNodeWithTag("vellum").captureToImage().toPixelMap()
        for (isDark in listOf(false, true)) {
            compose.runOnIdle {
                dark.value = isDark
                solid.value = false
            }
            val frosted = snapshot()
            assertTrue(
                "Frosted material lost the underlying color, dark=$isDark",
                colorDifference(frosted.sample(91, 82), frosted.sample(168, 82)) > .012f,
            )

            compose.runOnIdle { solid.value = true }
            val opaque = snapshot()
            assertTrue(
                "Solid mode shows the backdrop, dark=$isDark",
                colorDifference(opaque.sample(91, 82), opaque.sample(168, 82)) <= 1.5f / 255,
            )
        }
    }

    @Test
    fun mattePanelHasLightOnlyOutsideElevationWithoutChangingItsFill() {
        val dark = mutableStateOf(false)
        val elevation = mutableStateOf(0.dp)
        compose.setContent {
            KladdeTheme(darkTheme = dark.value, preferSolidPanels = true) {
                Box(Modifier.size(260.dp, 164.dp).testTag("panel-contact")) {
                    TwoToneBackdrop()
                    FloatingPanel(
                        Modifier.align(Alignment.Center).size(184.dp, 96.dp),
                        shape = RoundedCornerShape(26.dp),
                        elevation = elevation.value,
                    ) {}
                }
            }
        }

        fun snapshot() = compose.onNodeWithTag("panel-contact").captureToImage().toPixelMap()
        for (isDark in listOf(false, true)) {
            compose.runOnIdle {
                dark.value = isDark
                elevation.value = 0.dp
            }
            val flat = snapshot()
            compose.runOnIdle { elevation.value = 6.dp }
            val raised = snapshot()
            for (x in listOf(51, 91, 168, 209)) {
                for (y in listOf(53, 82, 111, 118)) {
                    val difference = colorDifference(flat.sample(x, y), raised.sample(x, y))
                    assertTrue(
                        "Elevation changed the ink/paper fill at ($x, $y), dark=$isDark: $difference",
                        difference <= 1.5f / 255,
                    )
                }
            }
            val left = flat.width * 38 / 260
            val right = flat.width * 222 / 260
            val top = flat.height * 34 / 164
            val bottom = flat.height * 130 / 164
            var outsideDelta = 0f
            for (y in 0 until flat.height) {
                for (x in 0 until flat.width) {
                    if (x < left || x >= right || y < top || y >= bottom) {
                        outsideDelta = maxOf(outsideDelta, colorDifference(flat[x, y], raised[x, y]))
                    }
                }
            }
            val hasOutsideShadow = outsideDelta >= .5f / 255
            assertEquals(
                "Approved light-only elevation; max exterior channel difference=$outsideDelta",
                !isDark,
                hasOutsideShadow,
            )
        }
    }

    @Composable
    private fun TwoToneBackdrop() {
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFF485D75)))
            Box(Modifier.weight(1f).fillMaxHeight().background(Color(0xFFD8BA91)))
        }
    }

    private fun namedNativeNodes(
        node: AccessibilityNodeInfo?,
        label: String,
    ): List<AccessibilityNodeInfo> {
        if (node == null) return emptyList()
        return buildList {
            if (node.contentDescription?.toString() == label) add(node)
            repeat(node.childCount) { index -> addAll(namedNativeNodes(node.getChild(index), label)) }
        }
    }

    private fun PixelMap.sample(
        x: Int,
        y: Int,
    ) = this[width * x / 260, height * y / 164]

    private fun colorDifference(
        a: Color,
        b: Color,
    ) = maxOf(abs(a.red - b.red), abs(a.green - b.green), abs(a.blue - b.blue))

    private fun mood(level: Int) =
        compose.onNodeWithText(
            InstrumentationRegistry.getInstrumentation().targetContext.getString(
                listOf(
                    R.string.mood_very_bad,
                    R.string.mood_bad,
                    R.string.mood_okay,
                    R.string.mood_good,
                    R.string.mood_very_good,
                )[level - 1],
            ),
        )
}
