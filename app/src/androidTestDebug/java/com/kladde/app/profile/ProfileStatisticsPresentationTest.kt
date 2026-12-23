package com.kladde.app.profile

import android.content.Context
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.ProfileEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.search.SearchActions
import com.kladde.app.search.SearchDates
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchScreen
import com.kladde.app.search.SearchUiState
import com.kladde.app.settings.OwnerProfileScreen
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class ProfileStatisticsPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 10, 21)
    private val month = YearMonth.of(2026, 10)

    @Test
    fun profileToStatisticsToSavedDayAndGroupFiltersUseRealEncryptedData() =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                val owner = ProfileEntity(name = "Synthetic Owner", createdMs = 1, updatedMs = 1)
                db.peopleDao().upsertProfile(owner)

                // Three posts over two consecutive days ending today:
                // Oct 20 (1 post) + Oct 21 (2 posts: root + reply, 1 bookmarked) + 1 unpublished draft.
                val day1Moment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:29:00Z"), kolkata) // 2026-10-20 23:59 IST
                val day2Moment = EntryMoment.fromInstant(Instant.parse("2026-10-21T02:30:00Z"), kolkata) // 2026-10-21 08:00 IST
                val day2ReplyMoment = EntryMoment.fromInstant(Instant.parse("2026-10-21T06:29:00Z"), kolkata) // 2026-10-21 11:59 IST

                val d1 = checkNotNull(entries.begin(DraftSlot.New, day1Moment))
                val d1Saved = checkNotNull(entries.autosave(d1.stamp.id, 1, d1.payload.copy(body = "Evening walk before midnight")))
                entries.publish(d1Saved.stamp) as PublishResult.Published

                val d2 = checkNotNull(entries.begin(DraftSlot.New, day2Moment))
                val d2Saved =
                    checkNotNull(
                        entries.autosave(
                            d2.stamp.id,
                            1,
                            d2.payload.copy(
                                body = "@ana #tea Morning note",
                                mood = 4,
                                mentions = listOf(DraftMention(DraftIdentity.Pending("ana"), TextSpan(0, 4))),
                                tags = listOf(DraftTag(DraftIdentity.Pending("tea"), true, listOf(TextSpan(5, 9)))),
                            ),
                        ),
                    )
                val rootId = (entries.publish(d2Saved.stamp) as PublishResult.Published).entryId

                val reply = checkNotNull(entries.begin(DraftSlot.Reply(rootId), day2ReplyMoment))
                val replySaved = checkNotNull(entries.autosave(reply.stamp.id, 1, reply.payload.copy(body = "Midday follow-up")))
                val replyId = (entries.publish(replySaved.stamp) as PublishResult.Published).entryId
                db.entryDao().setBookmark(replyId, 10, 10)

                val draft = checkNotNull(entries.begin(DraftSlot.New, day2Moment))
                checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Unpublished draft note", mood = 5)))

                val profile = ProfileRepository(db)
                val searchRepo = SearchRepository(db, session)
                val searchState = SearchUiState(session)
                val locale = context.resources.configuration.locales[0]
                val dayLabel = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)
                val expectedTodayLabel = dayLabel.format(today)

                var screen by mutableStateOf("profile")
                val statsPosition = StatisticsPosition()

                compose.setContent {
                    val activeMonth = statsPosition.month ?: month
                    val overview by remember(profile) { profile.observeOverview(today).map { Result.success(it) } }
                        .collectAsState(initial = null)
                    val monthData by remember(profile, activeMonth) { profile.observeMonth(activeMonth).map { Result.success(it) } }
                        .collectAsState(initial = null)
                    KladdeTheme(reducedMotion = true) {
                        when (screen) {
                            "profile" -> {
                                OwnerProfileScreen(
                                    owner = owner,
                                    avatar = null,
                                    onSettings = {},
                                    onClose = {},
                                    onBookmarks = {},
                                    activity = overview,
                                    frequency = monthData?.getOrNull()?.graph().orEmpty(),
                                    onActivityDay = { day ->
                                        searchState.openWithFilters(SearchFilters(dates = SearchDates(day, day)))
                                        screen = "search"
                                    },
                                    onStatistics = { screen = "statistics" },
                                )
                            }

                            "statistics" -> {
                                StatisticsScreen(
                                    month = activeMonth,
                                    result = monthData,
                                    position = statsPosition,
                                    onMonth = { statsPosition.month = it },
                                    onDay = { day ->
                                        searchState.openWithFilters(SearchFilters(dates = SearchDates(day, day)))
                                        screen = "search"
                                    },
                                    onGroup = { filters ->
                                        searchState.openWithFilters(
                                            filters.copy(dates = SearchDates(activeMonth.atDay(1), activeMonth.atEndOfMonth())),
                                        )
                                        screen = "search"
                                    },
                                    onRetry = {},
                                    onBack = { screen = "profile" },
                                )
                            }

                            "search" -> {
                                SearchScreen(
                                    repository = searchRepo,
                                    state = searchState,
                                    actions =
                                        SearchActions(
                                            openEntry = {},
                                            openPerson = {},
                                            openTag = {},
                                            openRecording = { _, _ -> },
                                            close = { screen = "statistics" },
                                        ),
                                )
                            }
                        }
                    }
                }

                // Lane 1: 3 posts, 2 active days, streak 2 ending today, 1 bookmark.
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("Current streak: 2 days").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("3 posts").assertIsDisplayed()
                compose.onNodeWithText("2 active days").assertIsDisplayed()
                compose.onNodeWithText("Current streak: 2 days").assertIsDisplayed()
                compose.onNodeWithText("1 bookmark").assertIsDisplayed()

                // Navigate Profile -> Statistics and measure action-to-first-visible feedback.
                val openStartNs = System.nanoTime()
                compose.onNodeWithText(context.getString(R.string.profile_statistics)).performScrollTo().performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(expectedTodayLabel).fetchSemanticsNodes().isNotEmpty()
                }
                val openElapsedMs = (System.nanoTime() - openStartNs) / 1_000_000L
                Log.i("K25Perf", "profile_to_statistics_ms=$openElapsedMs")
                assertTrue("Expected statistics feedback < 5000ms, got ${openElapsedMs}ms", openElapsedMs < 5_000L)

                compose.onNodeWithText("3 posts").assertIsDisplayed()
                compose.onNodeWithText("2 active days").assertIsDisplayed()
                compose.onNodeWithText("@ana").assertExists()
                compose.onNodeWithText("tea").assertExists()

                // Lane 3: Tap today's saved day row -> opens filtered Search with only Oct 21 posts.
                compose.onNodeWithText(expectedTodayLabel).performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("@ana #tea Morning note", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("Midday follow-up", substring = true).assertExists()
                assertEquals(0, compose.onAllNodesWithText("Evening walk before midnight", substring = true).fetchSemanticsNodes().size)
                assertEquals(0, compose.onAllNodesWithText("Unpublished draft note", substring = true).fetchSemanticsNodes().size)

                // Return to Statistics and navigate to previous (empty) month -> zero state without inventing a mood.
                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(context.getString(R.string.profile_stats_frequency)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithContentDescription(context.getString(R.string.profile_stats_previous)).performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(context.getString(R.string.profile_stats_empty_month)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText("0 posts").assertIsDisplayed()
                compose.onNodeWithText("0 active days").assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.profile_stats_no_moods)).assertExists()
            }
        }

    @Test
    fun darkLargeTextLandscapeRemainsLegibleAndGraceStreakExcludesFuture() =
        runBlocking {
            withFixture { _, db ->
                val entries = EntriesRepository(db)
                val owner = ProfileEntity(name = "Grace Owner", createdMs = 1, updatedMs = 1)
                db.peopleDao().upsertProfile(owner)

                // Two consecutive active days ending yesterday (Oct 19, Oct 20), today (Oct 21) empty,
                // plus one future-dated post (Oct 22) that must not extend the streak.
                for (iso in listOf("2026-10-19T10:00:00Z", "2026-10-20T10:00:00Z", "2026-10-22T10:00:00Z")) {
                    val m = EntryMoment.fromInstant(Instant.parse(iso), kolkata)
                    val d = checkNotNull(entries.begin(DraftSlot.New, m))
                    val s = checkNotNull(entries.autosave(d.stamp.id, 1, d.payload.copy(body = "Entry $iso")))
                    entries.publish(s.stamp) as PublishResult.Published
                }

                val profile = ProfileRepository(db)
                val overview = profile.observeOverview(today).first()
                assertEquals(ProfileTotals(postCount = 3, activeDays = 3, bookmarkCount = 0), overview.totals)
                assertEquals(2, overview.currentStreak)

                val monthData = Result.success(profile.observeMonth(month).first())
                val position = StatisticsPosition()
                compose.setContent {
                    val density = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                        KladdeTheme(darkTheme = true, preferSolidPanels = true, reducedMotion = true) {
                            Box(Modifier.width(640.dp).height(320.dp)) {
                                StatisticsScreen(
                                    month = month,
                                    result = monthData,
                                    position = position,
                                    onMonth = {},
                                    onDay = {},
                                    onGroup = {},
                                    onRetry = {},
                                    onBack = {},
                                )
                            }
                        }
                    }
                }

                compose.onNodeWithText(context.getString(R.string.profile_statistics)).assertIsDisplayed()
                compose.onNodeWithText("3 posts").assertIsDisplayed()
                compose.onNodeWithText("3 active days").assertIsDisplayed()
            }
        }

    @Test
    fun repositoryStatisticsQueryLatencyStaysWithinBudget() =
        runBlocking {
            withFixture { _, db ->
                val entries = EntriesRepository(db)
                db.peopleDao().upsertProfile(ProfileEntity(name = "Perf Owner", createdMs = 1, updatedMs = 1))
                for (dayOffset in 0L..9L) {
                    val m =
                        EntryMoment.fromInstant(
                            today
                                .minusDays(dayOffset)
                                .atTime(9, 0)
                                .atZone(kolkata)
                                .toInstant(),
                            kolkata,
                        )
                    val d = checkNotNull(entries.begin(DraftSlot.New, m))
                    val s = checkNotNull(entries.autosave(d.stamp.id, 1, d.payload.copy(body = "Day $dayOffset", mood = 4)))
                    entries.publish(s.stamp) as PublishResult.Published
                }
                val profile = ProfileRepository(db)
                // Warmup
                profile.observeOverview(today).first()
                profile.observeMonth(month).first()

                val overviewSamplesUs = LongArray(10)
                val monthSamplesUs = LongArray(10)
                for (i in 0 until 10) {
                    val t0 = System.nanoTime()
                    val ov = profile.observeOverview(today).first()
                    overviewSamplesUs[i] = (System.nanoTime() - t0) / 1_000L
                    assertEquals(10, ov.currentStreak)

                    val t1 = System.nanoTime()
                    val mo = profile.observeMonth(month).first()
                    monthSamplesUs[i] = (System.nanoTime() - t1) / 1_000L
                    assertEquals(10, mo.postCount)
                }
                val overviewMedianUs = overviewSamplesUs.sorted()[5]
                val monthMedianUs = monthSamplesUs.sorted()[5]
                Log.i(
                    "K25Perf",
                    "overview_samples_us=${overviewSamplesUs.joinToString(",")} overview_median_us=$overviewMedianUs " +
                        "month_samples_us=${monthSamplesUs.joinToString(",")} month_median_us=$monthMedianUs",
                )
                assertTrue("Overview query median ${overviewMedianUs}us exceeded 500ms", overviewMedianUs < 500_000L)
                assertTrue("Month query median ${monthMedianUs}us exceeded 500ms", monthMedianUs < 500_000L)
            }
        }

    private suspend fun withFixture(block: suspend (VaultSession, KladdeDatabase) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        try {
            VaultSession(generation, key).use { session ->
                val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                block(session, db)
            }
        } finally {
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            context.noBackupFilesDir
                .resolve("media")
                .resolve(generation)
                .deleteRecursively()
            key.fill(0)
        }
    }
}
