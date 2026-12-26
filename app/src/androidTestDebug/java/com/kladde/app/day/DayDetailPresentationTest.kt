package com.kladde.app.day

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PersonEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.feed.FeedClock
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class DayDetailPresentationTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val kolkata = ZoneId.of("Asia/Kolkata")
    private val today = LocalDate.of(2026, 10, 21)
    private val yesterday = today.minusDays(1)
    private val emptyHistory = LocalDate.of(2025, 4, 11)

    @Test
    fun entryDateOpensItsExactSavedDayAndBackReturnsToTheOriginalEntry(): Unit =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                val savedZone = ZoneId.of("Pacific/Kiritimati")
                val viewingZone = ZoneId.of("UTC")
                val date = LocalDate.of(2026, 10, 21)
                val first = "Morning at the ferry"
                val later = "Evening at the market"
                val other = "Different date"

                suspend fun post(
                    body: String,
                    instant: String,
                    zone: ZoneId,
                ): String {
                    val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(Instant.parse(instant), zone)))
                    val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    return (entries.publish(saved.stamp) as PublishResult.Published).entryId
                }
                // The first event occurred the previous UTC date; its archived civil date is still October 21.
                val id = post(first, "2026-10-20T14:00:00Z", savedZone)
                val laterId = post(later, "2026-10-21T06:00:00Z", savedZone)
                post(other, "2026-10-20T14:00:00Z", viewingZone)

                val navigation = KladdeNavigationState().apply { setPrivateVisible(true) }
                val original = KladdeRoute.EntryDetail(id)
                navigation.navigate(original)
                val detail = DetailRepository(db, session)
                val days = DayRepository(db, session)
                val locale = context.resources.configuration.locales[0]
                val clock = FeedClock(today = date.plusDays(1), is24Hour = true, locale = locale, zone = viewingZone)
                val dateLabel = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale))
                val compactDate = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
                val compactStamp = context.getString(R.string.detail_time_and_zone, compactDate, clock.time(240))
                val loadedIds = AtomicReference<List<String>?>(null)

                compose.setContent {
                    val visible by navigation.visible.collectAsState()
                    key(visible.route) {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                            KladdeTheme(reducedMotion = true) {
                                Box(Modifier.width(320.dp)) {
                                    when (val route = visible.route) {
                                        is KladdeRoute.EntryDetail -> {
                                            EntryDetailScreen(
                                                route.entryId,
                                                detail,
                                                entries,
                                                onClose = navigation::back,
                                                onEdit = {},
                                                use24Hours = true,
                                                onOpenDay = { day -> navigation.navigate(KladdeRoute.DayDetail(day)) },
                                            )
                                        }

                                        is KladdeRoute.DayDetail -> {
                                            val timeline =
                                                remember(route) {
                                                    DayTimeline.open(LocalDate.parse(route.localDay), viewingZone)
                                                }
                                            val journal by
                                                remember(timeline.request) {
                                                    days.observe(timeline.request)
                                                }.collectAsState(initial = null)
                                            SideEffect { loadedIds.set(journal?.rows?.map { it.id }) }
                                            DayDetailScreen(
                                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                                failed = false,
                                                clock = clock,
                                                author = "Synthetic Owner",
                                                authorPortrait = null,
                                                media = db.media,
                                                useFahrenheit = false,
                                                onBack = navigation::back,
                                                onPreviousDay = null,
                                                onNextDay = null,
                                                onAdd = {},
                                                onOpenEntry = { entry -> navigation.navigate(KladdeRoute.EntryDetail(entry)) },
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
                    }
                }

                fun saveEvidence(filename: String) {
                    if (InstrumentationRegistry.getArguments().getString("kladdeDayLinkEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(filename, Context.MODE_PRIVATE).use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                }
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(compactStamp).fetchSemanticsNodes().isNotEmpty()
                }
                val dateAction =
                    compose
                        .onNodeWithText(compactStamp)
                        .assertIsDisplayed()
                        .assertHeightIsAtLeast(48.dp)
                        .assertIsEnabled()
                assertEquals(
                    context.getString(R.string.memories_open_day),
                    dateAction.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
                )
                saveEvidence("date-link-entry-200.png")
                dateAction.performTouchInput { click(center) }
                assertEquals(KladdeRoute.DayDetail(date.toString()), navigation.visible.value.route)

                compose.waitUntil(8_000) { loadedIds.get() != null }
                assertEquals(setOf(id, laterId), loadedIds.get()?.toSet())
                assertEquals(2, loadedIds.get()?.size)
                compose.onNodeWithText(dateLabel).assertIsDisplayed()
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(first))
                compose.onNodeWithText(first).assertIsDisplayed()
                saveEvidence("date-link-day-200.png")
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(later))
                compose.onNodeWithText(later).assertIsDisplayed()
                compose.onNodeWithText(other).assertDoesNotExist()

                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
                assertEquals(original, navigation.visible.value.route)
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(first).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(first).assertIsDisplayed()
                compose.onNodeWithText(compactStamp).assertIsDisplayed()
            }
        }

    @Test
    fun savedDayShowsPostsPeopleMoodAndAdjacentNavigationWithAllProvidersOff() =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                val personId = UUID.randomUUID().toString()
                db.peopleDao().insertPerson(PersonEntity(personId, "nila", "nila", "Nila", createdMs = 1, updatedMs = 1))

                val firstMoment = EntryMoment.fromInstant(Instant.parse("2026-10-21T02:30:00Z"), kolkata) // 08:00 IST
                val secondMoment = EntryMoment.fromInstant(Instant.parse("2026-10-21T08:15:00Z"), kolkata) // 13:45 IST
                val prevMoment = EntryMoment.fromInstant(Instant.parse("2026-10-20T18:00:00Z"), kolkata) // 23:30 IST

                val d1 = checkNotNull(entries.begin(DraftSlot.New, firstMoment))
                val s1 =
                    checkNotNull(
                        entries.autosave(
                            d1.stamp.id,
                            1,
                            d1.payload.copy(
                                body = "@nila Morning coffee",
                                mood = 4,
                                mentions = listOf(DraftMention(DraftIdentity.Existing(personId), TextSpan(0, 5))),
                            ),
                        ),
                    )
                entries.publish(s1.stamp) as PublishResult.Published

                val d2 = checkNotNull(entries.begin(DraftSlot.New, secondMoment))
                val s2 = checkNotNull(entries.autosave(d2.stamp.id, 1, d2.payload.copy(body = "Afternoon walk")))
                entries.publish(s2.stamp) as PublishResult.Published

                val dp = checkNotNull(entries.begin(DraftSlot.New, prevMoment))
                val sp = checkNotNull(entries.autosave(dp.stamp.id, 1, dp.payload.copy(body = "Yesterday note")))
                entries.publish(sp.stamp) as PublishResult.Published

                val repo = DayRepository(db, session)
                val locale = context.resources.configuration.locales[0]
                val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                val fullDate = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withLocale(locale)
                var currentDate by mutableStateOf(today)
                var addedFor: LocalDate? = null
                var backClicks = 0
                var openedPerson: String? = null

                compose.setContent {
                    val base = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                    val journal by remember(repo, base.request) { repo.observe(base.request) }.collectAsState(initial = null)
                    val timeline = journal?.let(base::updateJournal) ?: base
                    KladdeTheme(reducedMotion = true) {
                        DayDetailScreen(
                            timeline = timeline,
                            failed = false,
                            clock = clock,
                            author = "Synthetic Owner",
                            authorPortrait = null,
                            media = db.media,
                            useFahrenheit = false,
                            onBack = { backClicks++ },
                            onPreviousDay = currentDate.minusDays(1).takeIf { it.year >= 1 }?.let { before -> { currentDate = before } },
                            onNextDay = currentDate.plusDays(1).takeIf { currentDate < today }?.let { after -> { currentDate = after } },
                            onAdd = { addedFor = currentDate },
                            onOpenEntry = {},
                            onOpenPerson = { openedPerson = it },
                            onOpenTag = {},
                            onOpenMood = { _, _ -> },
                            onRetry = {},
                        )
                    }
                }

                // Today: heading semantics, person, posts, mood pill, next disabled.
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("@nila Morning coffee", substring = true).fetchSemanticsNodes().isNotEmpty()
                }
                compose
                    .onNodeWithText(context.getString(R.string.label_today))
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
                compose.onNodeWithContentDescription("Nila").assertIsDisplayed().performClick()
                assertEquals(personId, openedPerson)
                compose
                    .onNodeWithText(context.resources.getQuantityString(R.plurals.profile_activity_posts, 2, 2))
                    .assertIsDisplayed()
                compose.onNodeWithText("Afternoon walk").assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.day_next)).assertIsNotEnabled()
                compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).assertIsEnabled()

                // Anchor composer to today.
                compose.onNodeWithText(context.getString(R.string.day_add)).performClick()
                assertEquals(today, addedFor)

                // Step to yesterday and verify header/content update and Next enables.
                compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("Yesterday note").fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(fullDate.format(yesterday)).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.day_next)).assertIsEnabled()
                compose.onNodeWithText(context.getString(R.string.day_add)).performClick()
                assertEquals(yesterday, addedFor)

                // Step back to today, then jump to empty historical date.
                compose.onNodeWithContentDescription(context.getString(R.string.day_next)).performClick()
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("Afternoon walk").fetchSemanticsNodes().isNotEmpty()
                }
                compose.runOnUiThread { currentDate = emptyHistory }
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(context.getString(R.string.day_no_posts)).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(fullDate.format(emptyHistory)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.day_add)).performClick()
                assertEquals(emptyHistory, addedFor)

                // Back action works cleanly.
                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
                assertEquals(1, backClicks)
            }
        }

    @Test
    fun staleSourceReplyFromPreviousDayIsIgnoredAndControlsSurviveLargeTextDarkMode() =
        runBlocking {
            withFixture { _, db ->
                val locale = context.resources.configuration.locales[0]
                val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                val initial = DayTimeline.open(yesterday, kolkata)
                val (loadingOld, oldTicket) = initial.load(DaySource.CALENDAR)
                val oldJournal = DayJournal.fromSaved(initial.request, DaySavedEntries(emptyList(), emptyMap(), 0))
                val switched = loadingOld.updateJournal(oldJournal).select(today, kolkata)
                val todayJournal = DayJournal.fromSaved(switched.request, DaySavedEntries(emptyList(), emptyMap(), 0))
                val staleRow =
                    DaySourceRow(
                        DaySourceId(DaySource.CALENDAR, "stale", "evt-1"),
                        DayEventTime.Span(
                            yesterday.atStartOfDay(kolkata).toInstant().plusSeconds(3600),
                            yesterday.atStartOfDay(kolkata).toInstant().plusSeconds(7200),
                        ),
                        label = "STALE_YESTERDAY_EVENT",
                    )
                // Attempt to publish stale reply onto today's timeline.
                val afterStale =
                    switched
                        .updateJournal(todayJournal)
                        .finish(oldTicket, DaySourceState.Ready(DaySourceValue.Rows(listOf(staleRow))))

                compose.setContent {
                    val base = LocalDensity.current
                    CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale = 2.0f)) {
                        KladdeTheme(darkTheme = true, reducedMotion = true) {
                            Box(Modifier.width(360.dp).height(640.dp)) {
                                DayDetailScreen(
                                    timeline = afterStale,
                                    failed = false,
                                    clock = clock,
                                    author = "Synthetic Owner",
                                    authorPortrait = null,
                                    media = db.media,
                                    useFahrenheit = false,
                                    onBack = {},
                                    onPreviousDay = {},
                                    onNextDay = null,
                                    onAdd = {},
                                    onOpenEntry = {},
                                    onOpenPerson = {},
                                    onOpenTag = {},
                                    onOpenMood = { _, _ -> },
                                    onRetry = {},
                                )
                            }
                        }
                    }
                }

                compose.onNodeWithText(context.getString(R.string.label_today)).assertIsDisplayed()
                assertEquals(0, compose.onAllNodesWithText("STALE_YESTERDAY_EVENT").fetchSemanticsNodes().size)
                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.day_add)).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.day_next)).assertIsDisplayed().assertIsNotEnabled()
            }
        }

    @Test
    fun dayDetailNavigationFeedbackStaysWithinBudget() =
        runBlocking {
            withFixture { session, db ->
                val entries = EntriesRepository(db)
                val m1 = EntryMoment.fromInstant(Instant.parse("2026-10-21T03:00:00Z"), kolkata)
                val m2 = EntryMoment.fromInstant(Instant.parse("2026-10-20T03:00:00Z"), kolkata)
                for ((moment, body) in listOf(m1 to "Perf today post", m2 to "Perf yesterday post")) {
                    val d = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val s = checkNotNull(entries.autosave(d.stamp.id, 1, d.payload.copy(body = body)))
                    entries.publish(s.stamp) as PublishResult.Published
                }

                val repo = DayRepository(db, session)
                val locale = context.resources.configuration.locales[0]
                val clock = FeedClock(today = today, is24Hour = true, locale = locale, zone = kolkata)
                var currentDate by mutableStateOf(today)

                compose.setContent {
                    val base = remember(currentDate) { DayTimeline.open(currentDate, kolkata) }
                    val journal by remember(repo, base.request) { repo.observe(base.request) }.collectAsState(initial = null)
                    val timeline = journal?.let(base::updateJournal) ?: base
                    KladdeTheme(reducedMotion = true) {
                        DayDetailScreen(
                            timeline = timeline,
                            failed = false,
                            clock = clock,
                            author = "Synthetic Owner",
                            authorPortrait = null,
                            media = db.media,
                            useFahrenheit = false,
                            onBack = {},
                            onPreviousDay = { currentDate = yesterday },
                            onNextDay = { currentDate = today },
                            onAdd = {},
                            onOpenEntry = {},
                            onOpenPerson = {},
                            onOpenTag = {},
                            onOpenMood = { _, _ -> },
                            onRetry = {},
                        )
                    }
                }

                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText("Perf today post").fetchSemanticsNodes().isNotEmpty()
                }

                val samplesMs = mutableListOf<Long>()
                repeat(10) { i ->
                    val targetDate = if (i % 2 == 0) yesterday else today
                    val expectedBody = if (i % 2 == 0) "Perf yesterday post" else "Perf today post"
                    val startNs = System.nanoTime()
                    compose.runOnUiThread { currentDate = targetDate }
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithText(expectedBody).fetchSemanticsNodes().isNotEmpty()
                    }
                    val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
                    samplesMs += elapsedMs
                }
                val sorted = samplesMs.sorted()
                val median = sorted[sorted.size / 2]
                val max = sorted.last()
                Log.i("K26Perf", "day_switch_samples_ms=$samplesMs median_ms=$median max_ms=$max")
                assertTrue("Expected median day switch <= 500 ms, got ${median}ms ($samplesMs)", median <= 500L)
            }
        }

    private suspend fun withFixture(block: suspend (VaultSession, KladdeDatabase) -> Unit) {
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        try {
            val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
            block(session, db)
        } finally {
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
        }
    }
}
