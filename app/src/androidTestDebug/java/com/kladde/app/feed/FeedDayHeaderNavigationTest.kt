package com.kladde.app.feed

import android.app.LocaleManager
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.EntryEntity
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.design.KladdeTheme
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.rules.TestRule
import org.junit.runners.model.Statement
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

class FeedDayHeaderNavigationTest {
    private val compose = createAndroidComposeRule<ComponentActivity>()

    // Apply the locale before launching the synthetic Activity; Android popup windows create their own context.
    @get:Rule val localized =
        RuleChain
            .outerRule(
                TestRule { statement, description ->
                    object : Statement() {
                        override fun evaluate() {
                            val locale =
                                when (description.methodName) {
                                    "englishLight" -> Locale.US
                                    "germanDarkReduced" -> Locale.GERMANY
                                    "spanishLightReduced" -> Locale.forLanguageTag("es-ES")
                                    else -> error("Missing locale for ${description.methodName}")
                                }
                            val instrumentation = InstrumentationRegistry.getInstrumentation()
                            val app = instrumentation.targetContext
                            check(app.packageName == "com.kladde.app.debug")
                            val manager = checkNotNull(app.getSystemService(LocaleManager::class.java))
                            val previous = manager.applicationLocales
                            try {
                                instrumentation.runOnMainSync { manager.applicationLocales = LocaleList(locale) }
                                statement.evaluate()
                            } finally {
                                instrumentation.runOnMainSync { manager.applicationLocales = previous }
                            }
                        }
                    }
                },
            ).around(compose)

    @Test fun englishLight() = checkDay(Locale.US, dark = false, reduced = false)

    @Test fun germanDarkReduced() = checkDay(Locale.GERMANY, dark = true, reduced = true)

    @Test fun spanishLightReduced() = checkDay(Locale.forLanguageTag("es-ES"), dark = false, reduced = true)

    private fun checkDay(
        locale: Locale,
        dark: Boolean,
        reduced: Boolean,
    ) = runBlocking {
        compose.waitUntil(5_000) {
            compose.activity.resources.configuration.locales[0]
                .language == locale.language
        }
        val local = compose.activity
        assertEquals(
            locale.language,
            local.resources.configuration.locales[0]
                .language,
        )
        if (InstrumentationRegistry.getArguments().getString("feedDayNativeLargeText") == "true") {
            assertEquals(
                "Prepare the disposable guest's real font scale before launch",
                2f,
                local.resources.configuration.fontScale,
                0.01f,
            )
        }
        val today = LocalDate.now()
        val checkPull = locale == Locale.GERMANY
        val day = if (checkPull) today else LocalDate.of(2024, 2, 29)
        val clock = FeedClock(today, true, locale, ZoneOffset.UTC)
        val dateLabel =
            if (checkPull) {
                local.getString(R.string.label_today)
            } else {
                day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
            }
        val spokenDate = if (checkPull) "$dateLabel, ${clock.date(day.toString())}" else clock.date(day.toString())
        val count = 12
        val summary =
            local.getString(
                R.string.feed_day_summary,
                spokenDate,
                local.resources.getQuantityString(R.plurals.feed_entries_count, count, count),
            )
        val options = local.getString(R.string.feed_day_options)
        val map = local.getString(R.string.feed_view_map)
        val add = local.getString(R.string.feed_add_on_day)
        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = fixture.open(VaultOpenMode.CREATE)
            val feed = FeedRepository(db)
            val days = DayRepository(db, fixture.session)
            val nav = KladdeNavigationState().apply { setPrivateVisible(true) }
            val position = FeedPosition()
            repeat(count) { i ->
                val instant = day.atTime(i, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                db.entryDao().insert(
                    EntryEntity(
                        id = "a1000000-0000-4000-8000-${i.toString().padStart(12, '0')}",
                        body = "Synthetic post $i",
                        localDay = day.toString(),
                        minute = i * 60,
                        occurredMs = instant,
                        zoneId = "UTC",
                        offsetSec = 0,
                        createdMs = instant,
                        updatedMs = instant,
                    ),
                )
            }
            val showing = mutableStateOf(true)
            var mapDay: String? = null
            var addedDay: String? = null
            compose.setContent {
                if (showing.value) {
                    CompositionLocalProvider(
                        LocalDensity provides LocalDensity.current.let { if (it.fontScale == 2f) it else Density(it.density, 2f) },
                    ) {
                        val visible by nav.visible.collectAsState()
                        BackHandler(visible.canGoBack, nav::back)
                        KladdeTheme(darkTheme = dark, reducedMotion = reduced) {
                            Box(Modifier.width(300.dp)) {
                                when (val route = visible.route) {
                                    KladdeRoute.Home -> {
                                        FeedScreen(
                                            feed,
                                            position,
                                            "fixture",
                                            "Owner",
                                            null,
                                            FeedActions(
                                                profile = {},
                                                openDay = { nav.navigate(KladdeRoute.DayDetail(it)) },
                                                addOnDay = { addedDay = it },
                                                mapDay = { mapDay = it },
                                            ),
                                            use24Hours = true,
                                        )
                                    }

                                    is KladdeRoute.DayDetail -> {
                                        val blank = remember(route) { DayTimeline.open(LocalDate.parse(route.localDay), ZoneOffset.UTC) }
                                        val saved by remember(blank) { days.observe(blank.request) }.collectAsState(initial = null)
                                        DayDetailScreen(
                                            timeline = saved?.let(blank::updateJournal) ?: blank,
                                            failed = false,
                                            clock = clock,
                                            author = "Owner",
                                            authorPortrait = null,
                                            media = db.media,
                                            useFahrenheit = false,
                                            onBack = nav::back,
                                            onPreviousDay = null,
                                            onNextDay = null,
                                            onAdd = {},
                                            onOpenEntry = {},
                                            onOpenPerson = {},
                                            onOpenTag = {},
                                            onOpenMood = { _, _ -> },
                                            onRetry = {},
                                        )
                                    }

                                    else -> {
                                        error("Unexpected route $route")
                                    }
                                }
                            }
                        }
                    }
                }
            }
            try {
                fun waitForFeed() =
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithContentDescription(summary).fetchSemanticsNodes().size == 1
                    }
                waitForFeed()
                if (checkPull) {
                    compose.onNodeWithTag("journal-feed").performTouchInput { swipeDown() }
                    compose.onNodeWithText(local.getString(R.string.feed_open_day)).assertIsDisplayed()
                    compose.runOnIdle { assertEquals(KladdeRoute.Home, nav.visible.value.route) }
                    compose.onNodeWithContentDescription(local.getString(R.string.action_close)).performTouchInput { click() }
                    waitForFeed()
                }
                val pill = compose.onNodeWithContentDescription(summary)
                pill
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                    .assertWidthIsAtLeast(48.dp)
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                pill.performTouchInput { click() }
                compose.runOnIdle { assertEquals(KladdeRoute.DayDetail(day.toString()), nav.visible.value.route) }
                compose.onNodeWithText(dateLabel).assertIsDisplayed()
                val savedCount = local.resources.getQuantityString(R.plurals.profile_activity_posts, count, count)
                compose.waitUntil(8_000) { compose.onAllNodesWithText(savedCount).fetchSemanticsNodes().isNotEmpty() }
                pressBack()
                waitForFeed()

                val overflow =
                    compose
                        .onNodeWithContentDescription(options)
                        .assertIsDisplayed()
                        .assertWidthIsAtLeast(48.dp)
                        .assertHeightIsAtLeast(48.dp)
                assertTrue(pill.getUnclippedBoundsInRoot().right <= overflow.getUnclippedBoundsInRoot().left)
                val mapItem = compose.onNodeWithText(map)
                val addItem = compose.onNodeWithText(add)
                overflow.performTouchInput { click() }
                compose.waitUntil(8_000) { mapItem.isDisplayed() && addItem.isDisplayed() }
                addItem.assertIsDisplayed().performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(day.toString(), addedDay)
                    assertEquals(KladdeRoute.Home, nav.visible.value.route)
                }
                overflow.performTouchInput { click() }
                compose.waitUntil(8_000) { mapItem.isDisplayed() }
                mapItem.assertIsDisplayed()
                pressBack()
                compose.waitUntil(8_000) { compose.onAllNodesWithText(map).fetchSemanticsNodes().isEmpty() }
                mapItem.assertDoesNotExist()
                pill.performTouchInput { longClick() }
                compose.waitUntil(8_000) { mapItem.isDisplayed() }
                mapItem.assertIsDisplayed().performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(day.toString(), mapDay)
                    addedDay = null
                }
                pill.performTouchInput { longClick() }
                compose.waitUntil(8_000) { addItem.isDisplayed() }
                addItem.assertIsDisplayed().performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(day.toString(), addedDay)
                    assertEquals(KladdeRoute.Home, nav.visible.value.route)
                }

                pill.performTouchInput { swipeUp() }
                compose.waitUntil(5_000) {
                    compose.runOnIdle { position.read("fixture")?.let { !it.atHeader || it.offset > 0 } == true }
                }
                compose.runOnIdle { assertEquals(KladdeRoute.Home, nav.visible.value.route) }
            } finally {
                compose.runOnIdle { showing.value = false }
                compose.waitForIdle()
            }
        }
    }
}
