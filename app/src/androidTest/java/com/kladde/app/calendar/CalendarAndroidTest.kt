package com.kladde.app.calendar

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID

class CalendarAndroidTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val leap = LocalDate.of(2024, 2, 29)

    @Test
    fun loadingGridReservesTheNextMonthPositionWithoutInventingClickableDays() =
        runBlocking {
            withCalendarDatabase { database, _ ->
                val december = YearMonth.of(2026, 12)
                val november = december.minusMonths(1)
                val today = december.atEndOfMonth()
                val state = mutableStateOf<MonthLoad>(MonthLoad.Waiting)
                val locale = context.resources.configuration.locales[0]
                val previousMonth = november.month.getDisplayName(TextStyle.FULL_STANDALONE, locale)
                val landing = december.atDay(15)
                val landingLabel = summary(landing, 0, R.string.mood_none)
                var opened: LocalDate? = null
                var retries = 0
                val moods = MoodRepository(database.moodDao())
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        Column {
                            CalendarMonthView(
                                december,
                                moods,
                                null,
                                today,
                                null,
                                false,
                                null,
                                preloaded = state.value,
                                onRetryPreloaded = { retries++ },
                                onDay = { opened = it },
                            )
                            CalendarMonthView(
                                november,
                                moods,
                                null,
                                today,
                                null,
                                false,
                                null,
                                preloaded = MonthLoad.Waiting,
                                onDay = { opened = it },
                            )
                        }
                    }
                }
                compose.onNodeWithContentDescription(landingLabel).assertDoesNotExist()
                val nextHeading = compose.onNodeWithText(previousMonth)
                nextHeading.assertIsDisplayed()
                val loadingY = nextHeading.fetchSemanticsNode().boundsInRoot.top
                compose.runOnIdle {
                    assertNull(opened)
                    state.value = MonthLoad.Ready(CalendarMonth(december, emptyMap()))
                }
                val readyY = nextHeading.fetchSemanticsNode().boundsInRoot.top
                assertEquals(loadingY, readyY, 1f)
                compose.onNodeWithContentDescription(landingLabel).assertIsDisplayed().performClick()
                compose.runOnIdle {
                    assertEquals(landing, opened)
                    state.value = MonthLoad.Failed
                }
                compose.onNodeWithContentDescription(landingLabel).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.action_retry)).assertIsDisplayed().performClick()
                compose.runOnIdle { assertEquals(1, retries) }
            }
        }

    @Test
    fun realStoredLeapDaySurvivesListSwitchAndMidnight() =
        runBlocking {
            withCalendarDatabase { database, _ ->
                publish(database, "2024-02-29T11:00:00Z", 4)
                val today = mutableStateOf(leap)
                val cursor = CalendarCursor(leap)
                val moods = MoodRepository(database.moodDao())
                val opened = mutableListOf<LocalDate>()
                compose.setContent {
                    KladdeTheme(darkTheme = true, preferSolidPanels = true, reducedMotion = true) {
                        CalendarScreen(moods, cursor, today.value, { opened += it }, {})
                    }
                }
                val leapDescription = summary(leap, 1, R.string.mood_good)
                compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription(leapDescription)).fetchSemanticsNodes().isNotEmpty() }
                val day = compose.onNodeWithContentDescription(leapDescription)
                day.assertIsDisplayed().assertIsNotSelected().assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        context.getString(R.string.label_today),
                    ),
                )
                compose.onNodeWithText(context.getString(R.string.label_today)).performClick()
                day.assertIsSelected().assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.StateDescription,
                        context.getString(R.string.calendar_today_selected),
                    ),
                )
                day.performClick()
                compose.onNodeWithText(context.getString(R.string.calendar_show_list)).performClick()
                compose.onNodeWithContentDescription(leapDescription).assertIsDisplayed().assertIsSelected()
                compose.runOnIdle { today.value = leap.plusDays(1) }
                compose.onNodeWithText(context.getString(R.string.calendar_show_grid)).performClick()
                day.assertIsDisplayed().assertIsSelected()
                compose.onNodeWithText(context.getString(R.string.calendar_show_list)).performClick()
                compose.onNodeWithContentDescription(leapDescription).assertIsDisplayed().assertIsSelected()
                compose.runOnIdle {
                    assertEquals(leap, cursor.selected)
                    assertEquals(listOf(leap), opened)
                }
            }
        }

    @Test
    fun largeTextListUsesTheSameFilteredRealRowsAsItsMonthTotal() =
        runBlocking {
            withCalendarDatabase { database, _ ->
                publish(database, "2024-02-29T08:00:00Z", 4)
                val excludedDate = leap.minusDays(1)
                publish(database, "2024-02-28T08:00:00Z", 1)
                val moods = MoodRepository(database.moodDao())
                val filtered =
                    CalendarFilterProjection(1, {}) { month ->
                        moods.observeRange(month.atDay(1), month.atEndOfMonth()).map { it.filterKeys { date -> date == leap } }
                    }
                val cursor = CalendarCursor(leap)
                compose.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                        KladdeTheme { CalendarScreen(moods, cursor, leap, {}, {}, filters = filtered) }
                    }
                }
                val included = summary(leap, 1, R.string.mood_good)
                compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription(included)).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(context.getString(R.string.calendar_show_grid)).assertIsNotEnabled()
                compose.onNodeWithContentDescription(included).assertIsDisplayed()
                compose.onNodeWithContentDescription(summary(excludedDate, 0, R.string.mood_none)).assertExists()
                compose.onNodeWithText(context.getString(R.string.calendar_active_filters, "1")).assertIsDisplayed()
            }
        }

    @Test
    fun spanishLargeTextSpokenPeriodsOpenSavedDayAndBackRetainsSelection() =
        runBlocking {
            withCalendarDatabase { database, session ->
                publish(database, "2024-02-29T08:00:00Z", 2)
                publish(database, "2024-02-29T10:00:00Z", 3)
                publish(database, "2024-02-29T12:00:00Z", 5)
                publish(database, "2024-02-28T20:00:00Z", 1)
                val locale = Locale.forLanguageTag("es-ES")
                val configuration =
                    Configuration(context.resources.configuration).apply {
                        setLocale(locale)
                        fontScale = 2f
                    }
                val spanish = context.createConfigurationContext(configuration)
                val zone = ZoneId.of("UTC")
                val clock = FeedClock(leap, is24Hour = true, locale = locale, zone = zone)
                val moods = MoodRepository(database.moodDao())
                val days = DayRepository(database, session)
                val cursor = CalendarCursor(leap)
                val navigation =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(KladdeRoute.Calendar)
                    }

                compose.setContent {
                    val visible by navigation.visible.collectAsState()
                    val density = LocalDensity.current.density
                    CompositionLocalProvider(
                        LocalContext provides spanish,
                        LocalConfiguration provides configuration,
                        LocalDensity provides Density(density, 2f),
                    ) {
                        BackHandler(visible.canGoBack, navigation::back)
                        KladdeTheme(darkTheme = true, reducedMotion = true) {
                            when (val route = visible.route) {
                                KladdeRoute.Calendar -> {
                                    CalendarScreen(moods, cursor, leap, onOpenDay = {
                                        navigation.navigate(KladdeRoute.DayDetail(it.toString()))
                                    }, onClose = navigation::back)
                                }

                                is KladdeRoute.DayDetail -> {
                                    val base = remember(route) { DayTimeline.open(LocalDate.parse(route.localDay), zone) }
                                    val saved by remember(base.request) { days.observe(base.request) }.collectAsState(initial = null)
                                    DayDetailScreen(
                                        timeline = saved?.let(base::updateJournal) ?: base,
                                        failed = false,
                                        clock = clock,
                                        author = "Synthetic Owner",
                                        authorPortrait = null,
                                        media = database.media,
                                        useFahrenheit = false,
                                        onBack = navigation::back,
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
                                    Unit
                                }
                            }
                        }
                    }
                }

                val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
                val selected = "${date.format(leap)}. 3 entradas. Mañana: Normal. Mediodía: Muy bien. Noche: Sin ánimo."
                val previous = "${date.format(leap.minusDays(1))}. 1 entrada. Mañana: Sin ánimo. Mediodía: Sin ánimo. Noche: Muy mal."
                compose.waitUntil(8_000) {
                    compose.onAllNodes(hasContentDescription(selected)).fetchSemanticsNodes().size == 1 &&
                        compose.onAllNodes(hasContentDescription(previous)).fetchSemanticsNodes().size == 1
                }
                compose.onAllNodes(hasContentDescription(selected)).assertCountEquals(1)
                compose.onNodeWithText("Mostrar cuadrícula").assertIsNotEnabled()
                val day = compose.onNodeWithContentDescription(selected)
                day.assertIsDisplayed().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                assertEquals("Abrir día", day.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
                day.performClick()
                compose.runOnIdle { assertEquals(KladdeRoute.DayDetail(leap.toString()), navigation.visible.value.route) }
                compose
                    .onNode(
                        hasText("Hoy") and SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
                    ).assertIsDisplayed()

                pressBack()
                compose.waitUntil(8_000) { compose.onAllNodes(hasContentDescription(selected)).fetchSemanticsNodes().size == 1 }
                compose.runOnIdle { assertEquals(KladdeRoute.Calendar, navigation.visible.value.route) }
                day.assertIsDisplayed().assertIsSelected()
            }
        }

    private fun summary(
        date: LocalDate,
        count: Int,
        morning: Int,
    ): String {
        val locale = context.resources.configuration.locales[0]
        val day = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
        return context.getString(
            R.string.calendar_day_summary,
            day,
            context.resources.getQuantityString(R.plurals.feed_entries_count, count, count),
            context.getString(morning),
            context.getString(R.string.mood_none),
            context.getString(R.string.mood_none),
        )
    }

    private suspend fun publish(
        database: KladdeDatabase,
        whenUtc: String,
        mood: Int,
    ) {
        val entries = EntriesRepository(database)
        val moment = EntryMoment.fromInstant(Instant.parse(whenUtc), ZoneId.of("UTC"))
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Synthetic date", mood = mood)))
        check(entries.publish(saved.stamp) is PublishResult.Published)
    }

    private suspend fun withCalendarDatabase(test: suspend (KladdeDatabase, VaultSession) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val session = VaultSession(generation, ByteArray(32) { 12 })
        try {
            test(KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE), session)
        } finally {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
        }
    }
}
