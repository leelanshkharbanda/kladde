package com.kladde.app.visual

import android.app.LocaleManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.mooddetail.DailyMood
import com.kladde.app.mooddetail.DailyMoodSheet
import com.kladde.app.mooddetail.MoodPost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class DailyMoodLandscapeAccessibilityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun englishPeriodsAndActionsAtTwoHundredPercent() = verify(cases[0])

    @Test fun germanPeriodsAndActionsAtTwoHundredPercent() = verify(cases[1])

    @Test fun spanishPeriodsAndActionsAtTwoHundredPercent() = verify(cases[2])

    private fun verify(part: Case) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("k46DailyMoodLandscape") == "disposable")
        val app = instrumentation.targetContext
        check(app.packageName == "com.kladde.app.debug" && Build.VERSION.SDK_INT == 37 && Build.HARDWARE == "ranchu")
        check(Process.myUserHandle() != UserHandle.getUserHandleForUid(0))
        val localeManager = checkNotNull(app.getSystemService(LocaleManager::class.java))
        val previousLocales = localeManager.applicationLocales

        fun viewport(): Configuration = Configuration(compose.activity.resources.configuration)

        fun assertCompactLargeText(configuration: Configuration) {
            assertEquals(Configuration.ORIENTATION_LANDSCAPE, configuration.orientation)
            assertTrue("Use a compact landscape phone-height viewport", configuration.screenHeightDp in 1..450)
            assertEquals("Prepare real system font scale 200% before launch", 2f, configuration.fontScale, 0.01f)
        }

        assertCompactLargeText(viewport())
        try {
            // Use the app's normal Android per-app locale, so the separate sheet window receives it too.
            instrumentation.runOnMainSync { localeManager.applicationLocales = LocaleList(part.locale) }
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (viewport().locales[0].language != part.locale.language && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(40)
            }
            val configured = viewport()
            assertCompactLargeText(configured)
            assertEquals("Host Activity must receive the real Android app locale", part.locale.language, configured.locales[0].language)
            instrumentation.sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK46_DAILY_MOOD_CONFIGURATION locale=${configured.locales[0].toLanguageTag()} " +
                            "heightDp=${configured.screenHeightDp} fontScale=${configured.fontScale}\n",
                    )
                },
            )

            val samplesDay = LocalDate.of(2026, 10, 21)

            fun post(
                id: String,
                hour: Int,
                rating: Int,
            ) = MoodPost(
                samplesDay.toString(),
                id,
                samplesDay.atTime(hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli(),
                0,
                hour * 60,
                rating,
            )
            val mood =
                DailyMood.fromPosts(
                    samplesDay,
                    listOf(post("morning-one", 8, 4), post("morning-two", 9, 4), post("evening", 18, 2)),
                )
            var showing by mutableStateOf(true)
            var openedEntry: String? = null
            compose.setContent {
                if (showing) {
                    KladdeTheme(darkTheme = true, preferSolidPanels = true, reducedMotion = true) {
                        DailyMoodSheet(mood, use24Hours = true, onOpenEntry = { openedEntry = it }, onClose = { showing = false })
                    }
                }
            }

            compose.waitUntil(5_000) { compose.onAllNodesWithText(part.title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(part.title).assertIsDisplayed()
            val labels = cases.flatMap { it.periods }.map { hasText(it.first) }.reduce { a, b -> a or b }
            val expectedRows = part.periods.map { (name, description) -> listOf(name, description) }
            val exposedRows =
                compose.onAllNodes(labels).fetchSemanticsNodes().map { node ->
                    node.config[SemanticsProperties.Text].map { it.text }
                }
            assertEquals("Wrong localized Daily Mood rows for ${part.locale.language}", expectedRows, exposedRows)
            for ((name, result) in part.periods) {
                compose
                    .onNode(hasText(name) and hasText(result))
                    .assertHasNoClickAction()
                    .performScrollTo()
                    .assertIsDisplayed()
            }
            compose
                .onNodeWithText(part.showCalculation)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
            compose.onNodeWithText(part.calculation).performScrollTo().assertIsDisplayed()
            compose
                .onNodeWithText(part.hideCalculation)
                .performScrollTo()
                .assertIsEnabled()
                .performClick()
            compose.onNodeWithText(part.calculation).assertDoesNotExist()
            compose
                .onNode(hasText(part.eveningPost) and hasClickAction())
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .assertHeightIsAtLeast(48.dp)
                .assertWidthIsAtLeast(48.dp)
                .performClick()
            compose.runOnIdle { assertEquals("evening", openedEntry) }

            val cancel = compose.activity.getString(R.string.action_cancel)
            compose
                .onNodeWithContentDescription(cancel)
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithText(part.title).fetchSemanticsNodes().isEmpty() }
            instrumentation.sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK46_DAILY_MOOD_LANDSCAPE locale=${part.locale.language} fontScale=2.0 periods=3 " +
                            "missingPeriod=true calculationAndContributorReachable=true semanticsOnly=true\n",
                    )
                },
            )
        } finally {
            instrumentation.runOnMainSync { localeManager.applicationLocales = previousLocales }
        }
    }

    private data class Case(
        val locale: Locale,
        val title: String,
        val periods: List<Pair<String, String>>,
        val showCalculation: String,
        val hideCalculation: String,
        val calculation: String,
        val eveningPost: String,
    )

    private val cases =
        listOf(
            Case(
                Locale.US,
                "Daily mood",
                listOf(
                    "Morning" to "Good · 2 ratings",
                    "Midday" to "No mood · 0 ratings",
                    "Evening" to "Bad · 1 rating",
                ),
                "How it’s calculated",
                "Hide calculation",
                "10 ÷ 3 rounds to 3",
                "18:00 · Bad",
            ),
            Case(
                Locale.GERMANY,
                "Tagesstimmung",
                listOf(
                    "Morgen" to "Gut · 2 Bewertungen",
                    "Mittag" to "Keine Stimmung · 0 Bewertungen",
                    "Abend" to "Schlecht · 1 Bewertung",
                ),
                "So wird der Wert berechnet",
                "Berechnung ausblenden",
                "10 ÷ 3 ergibt gerundet 3",
                "18:00 · Schlecht",
            ),
            Case(
                Locale.forLanguageTag("es-ES"),
                "Estado de ánimo del día",
                listOf(
                    "Mañana" to "Bien · 2 valoraciones",
                    "Mediodía" to "Sin ánimo · 0 valoraciones",
                    "Tarde y noche" to "Mal · 1 valoración",
                ),
                "Cómo se calcula",
                "Ocultar cálculo",
                "10 ÷ 3 se redondea a 3",
                "18:00 · Mal",
            ),
        )
}
