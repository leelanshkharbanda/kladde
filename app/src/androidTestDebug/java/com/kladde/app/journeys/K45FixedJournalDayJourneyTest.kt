package com.kladde.app.journeys

import android.os.Build
import android.os.Bundle
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.MoodPeriod
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.feed.FeedRepository
import com.kladde.app.mooddetail.DailyMoodSheet
import com.kladde.app.mooddetail.MoodRepository
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.privacy.K47RestoreOracle
import com.kladde.app.privacy.seedK47RestoreFixture
import com.kladde.app.profile.ProfileRepository
import com.kladde.app.profile.ProfileTotals
import com.kladde.app.search.SearchActions
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchIndex
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.search.SearchScreen
import com.kladde.app.search.SearchUiState
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class K45FixedJournalDayJourneyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun deleteParentThenMoveAndFindTheSameRecordingInTheFixedJournal() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            assumeTrue(InstrumentationRegistry.getArguments().getString("auditK45FixedJournal") == "disposable")
            val context = instrumentation.targetContext
            check(context.packageName == "com.kladde.app.debug" && Build.VERSION.SDK_INT == 37 && Build.HARDWARE == "ranchu")
            val fixture = K47RestoreOracle
            val today = LocalDate.parse(fixture.TODAY)
            val yesterday = LocalDate.parse(fixture.YESTERDAY)
            val zone = ZoneId.of(fixture.ZONE)
            val clock = FeedClock(today = today, is24Hour = true, locale = context.resources.configuration.locales[0], zone = zone)

            fun postsLabel(count: Int) = context.resources.getQuantityString(R.plurals.profile_activity_posts, count, count)

            fun body(id: String) = fixture.entries.single { it.id == id }.body

            VoiceMediaDeviceTest.Fixture().use { testVault ->
                val db = testVault.open(VaultOpenMode.CREATE)
                val vault = testVault.session
                val ids = seedK47RestoreFixture(db, vault)
                val entries = EntriesRepository(db)
                val day = DayRepository(db, vault)
                val detail = DetailRepository(db, vault)
                val search = SearchRepository(db, vault)
                val voice = VaultVoiceNotes(db.media, vault)
                val moods = MoodRepository(db.moodDao())
                val people = PeopleRepository(db)
                val profile = ProfileRepository(db)
                val searchState = SearchUiState(vault)
                val personFilter = SearchFilters(personIds = setOf(fixture.ana))
                val tagFilter = SearchFilters(tagIds = setOf(fixture.tea))
                val intersection = personFilter.copy(tagIds = tagFilter.tagIds)
                val index = SearchIndex(db)
                db.withTransaction { fixture.entries.forEach { index.refresh(it.id) } }

                suspend fun savedDay(date: LocalDate) = withTimeout(5_000) { day.observe(DayTimeline.open(date, zone).request).first() }

                val home = FeedRepository(db).read(null).window.rows
                assertEquals(listOf(fixture.c, fixture.b, fixture.a, fixture.d, fixture.e), home.map { it.id })
                assertEquals(listOf(fixture.a, fixture.b, fixture.c), savedDay(today).rows.map { it.id })
                val bookmark = home.single { it.id == fixture.b }.bookmarkedMs
                assertNotNull(bookmark)
                assertEquals(listOf(fixture.c), search.search(SearchRequest("station")).matches.map { it.entryId })
                val totals = withTimeout(5_000) { profile.observeOverview(today).first() }
                assertEquals(ProfileTotals(5, 3, 1), totals.totals)
                assertEquals(2, totals.currentStreak)

                val mood = withTimeout(5_000) { moods.observeDay(today).first() }
                assertEquals(3, mood.daily.score)
                assertEquals(3, mood.periods.getValue(MoodPeriod.MORNING).score)
                assertEquals(5, mood.periods.getValue(MoodPeriod.MIDDAY).score)
                assertNull(mood.periods.getValue(MoodPeriod.EVENING).score)
                assertEquals(0, mood.periods.getValue(MoodPeriod.EVENING).count)

                suspend fun matching(filters: SearchFilters): List<String> =
                    search
                        .search(SearchRequest(filters = filters))
                        .matches
                        .map { it.entryId }
                        .sorted()

                assertEquals(listOf(fixture.a, fixture.b).sorted(), matching(personFilter))
                assertEquals(listOf(fixture.c), matching(SearchFilters(personIds = setOf(fixture.ann2))))
                assertEquals(listOf(fixture.a, fixture.c).sorted(), matching(tagFilter))
                assertEquals(listOf(fixture.a), matching(intersection))
                val duplicateNames = withTimeout(5_000) { people.observeDirectory("Anna").first() }
                assertEquals(2, duplicateNames.size)
                assertEquals(
                    mapOf(fixture.ana to ("ana" to 2), fixture.ann2 to ("ann2" to 1)),
                    duplicateNames.associate { it.person.id to (it.person.handle to it.entryCount) },
                )

                var date by mutableStateOf(today)
                var opened by mutableStateOf<Opened?>(null)
                var searching by mutableStateOf(false)
                var explainingDay by mutableStateOf(false)
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        val shown = opened
                        when {
                            shown != null -> {
                                EntryDetailScreen(
                                    shown.entry,
                                    detail,
                                    entries,
                                    onClose = { opened = null },
                                    onEdit = {},
                                    media = db.media,
                                    voiceNotes = voice,
                                    requestedRecordingId = shown.recording,
                                )
                            }

                            searching -> {
                                SearchScreen(
                                    search,
                                    searchState,
                                    SearchActions(
                                        openEntry = { opened = Opened(it) },
                                        openPerson = {},
                                        openTag = {},
                                        openRecording = { entry, clip -> opened = Opened(entry, clip) },
                                        close = { searching = false },
                                    ),
                                )
                            }

                            else -> {
                                val base = remember(date) { DayTimeline.open(date, zone) }
                                val journal by remember(base.request) { day.observe(base.request) }.collectAsState(initial = null)
                                DayDetailScreen(
                                    journal?.let(base::updateJournal) ?: base,
                                    false,
                                    clock,
                                    "Synthetic Owner",
                                    null,
                                    db.media,
                                    false,
                                    onBack = {},
                                    onPreviousDay = { date = date.minusDays(1) },
                                    onNextDay = null,
                                    onAdd = {},
                                    onOpenEntry = { opened = Opened(it) },
                                    onOpenPerson = {},
                                    onOpenTag = {},
                                    onOpenMood = { entry, savedDay ->
                                        if (entry == null && savedDay == fixture.TODAY) explainingDay = true
                                    },
                                    onRetry = {},
                                )
                                if (explainingDay) {
                                    DailyMoodSheet(
                                        mood,
                                        true,
                                        onOpenEntry = {
                                            opened = Opened(it)
                                            explainingDay = false
                                        },
                                        onClose = { explainingDay = false },
                                    )
                                }
                            }
                        }
                    }
                }

                waitForText(postsLabel(3))
                val dailyLabel = context.getString(R.string.mood_okay)
                compose.onAllNodes(hasText(dailyLabel) and hasClickAction())[0].performClick()
                waitForText(context.getString(R.string.mood_detail_daily))
                val explain = context.getString(R.string.mood_detail_show_math)
                compose
                    .onNodeWithText(explain)
                    .performScrollTo()
                    .assertIsDisplayed()
                    .performClick()
                val arithmetic = context.getString(R.string.mood_detail_arithmetic, 10L, 3, 3)
                compose.onNodeWithText(arithmetic).performScrollTo().assertIsDisplayed()
                compose.onNodeWithContentDescription(context.getString(R.string.action_cancel)).performClick()
                compose.waitUntil(5_000) { !explainingDay }

                // Verify the actual search result surface using the same controller/request and rows.
                compose.runOnIdle {
                    searchState.openWithFilters(intersection)
                    searching = true
                }
                waitForText(body(fixture.a))
                compose.onNodeWithText(body(fixture.a)).assertIsDisplayed()

                val note = checkNotNull(db.peopleDao().getNoteById(fixture.note))
                assertEquals(fixture.ana, note.personId)
                assertEquals(fixture.NOTE, note.body)
                assertEquals(PersonWriteResult.Saved(fixture.ana), people.update(fixture.ana, "anarenamed", "Anna Renamed"))
                assertEquals("anarenamed", people.getPerson(fixture.ana)?.handle)
                assertEquals("ann2", people.getPerson(fixture.ann2)?.handle)
                assertEquals(listOf(fixture.a, fixture.b).sorted(), matching(personFilter))
                assertEquals(listOf(fixture.a), matching(intersection))
                assertEquals(note, db.peopleDao().getNoteById(fixture.note))

                // The query is global (no filters) and the note containing this marker exists.
                val privateSearch = search.search(SearchRequest("marker"))
                assertTrue(privateSearch.hasEntries)
                assertEquals(emptyList<String>(), privateSearch.matches.map { it.entryId })
                compose.runOnIdle {
                    searchState.openWithFilters(SearchFilters())
                    searchState.query("marker")
                }
                waitForText(context.getString(R.string.search_no_matches))
                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()

                waitForText(body(fixture.a))
                compose.onNodeWithText(body(fixture.a)).assertIsDisplayed().performClick()
                val edit = context.getString(R.string.detail_edit)
                compose.waitUntil(5_000) {
                    compose.onAllNodesWithContentDescription(edit).fetchSemanticsNodes().size == 1
                }
                assertEquals(Opened(fixture.a), compose.runOnIdle { opened })
                compose.onNodeWithContentDescription(context.getString(R.string.feed_entry_options)).performClick()
                val delete = context.getString(R.string.detail_delete)
                compose.onNodeWithText(delete).performClick()
                waitForText(context.getString(R.string.detail_delete_title))
                compose.onNodeWithText(delete).performClick()
                compose.waitUntil(5_000) { opened == null }
                waitForText(body(fixture.b))
                assertEquals(listOf(fixture.b, fixture.c), savedDay(today).rows.map { it.id })
                assertNull(db.entryDao().getById(fixture.a))
                val retainedReply = checkNotNull(db.entryDao().getById(fixture.b))
                assertNull(retainedReply.parentId)
                assertEquals(bookmark, retainedReply.bookmarkedMs)

                // Use the production saved-entry edit transaction, not a raw SQL relocation.
                val draft = checkNotNull(entries.begin(DraftSlot.Edit(fixture.c)))
                val moved = EntryMoment.fromInstant(yesterday.atTime(12, 0).atZone(zone).toInstant(), zone)
                val edited =
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            draft.stamp.revision + 1,
                            draft.payload.copy(moment = moved, manualTime = true),
                        ),
                    )
                assertEquals(PublishResult.Published(fixture.c, fixture.YESTERDAY), entries.publish(edited.stamp))

                assertEquals(listOf(fixture.b), savedDay(today).rows.map { it.id })
                waitForText(postsLabel(1))
                val currentMood = withTimeout(5_000) { moods.observeDay(today).first() }
                assertEquals(1, currentMood.daily.count)
                assertEquals(3, currentMood.daily.score)
                assertEquals(listOf(fixture.c, fixture.d), savedDay(yesterday).rows.map { it.id })
                assertEquals(fixture.LAST_YEAR, db.entryDao().getById(fixture.e)?.localDay)
                assertEquals(
                    ids.draft,
                    entries
                        .recover(DraftSlot.New)
                        ?.stamp
                        ?.id
                        ?.value,
                )

                compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).performClick()
                waitForText(body(fixture.c))
                waitForText(body(fixture.d))

                // The harness enters Search; its production transcript result owns the next route.
                assertEquals(listOf(fixture.c), search.search(SearchRequest("station")).matches.map { it.entryId })
                compose.runOnIdle {
                    searchState.openWithFilters(SearchFilters())
                    searchState.query("station")
                    searching = true
                }
                val transcript = context.getString(R.string.search_transcript_match)
                waitForText(transcript)
                compose.onNodeWithText(transcript).assertIsDisplayed().performClick()
                val sameClip = ids.asset(K47RestoreOracle.Asset.C_AUDIO)
                assertEquals(Opened(fixture.c, sameClip), compose.runOnIdle { opened })
                waitForText(body(fixture.c))
                instrumentation.sendStatus(
                    2,
                    Bundle().apply {
                        putString(
                            "stream",
                            "\nK45_FIXED_JOURNAL countsAndStreak=true dailyMoodAndGap=true " +
                                "personTagIntersection=true renameStable=true privateMarkerExcluded=true " +
                                "parentDeleteAndRecordingMove=true sameDraftAndMemory=true\n",
                        )
                    },
                )
            }
        }

    private data class Opened(
        val entry: String,
        val recording: String? = null,
    )

    private fun waitForText(text: String) {
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    }
}
