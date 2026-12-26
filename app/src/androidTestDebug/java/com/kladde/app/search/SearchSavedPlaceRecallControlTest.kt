package com.kladde.app.search

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.PlaceSource
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.UUID

/** Test-only prior-app control for an explicit, bounded saved place-name recall source. */
class SearchSavedPlaceRecallControlTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val day = LocalDate.of(2026, 12, 25)

    @Test
    fun knownSavedNamesOpenExactEntryWithoutBypassingFiltersOrRepeatingTextHit() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val names = listOf("PaperOnlyAtrium", "OpalPlace", "CAFÉBookshop", "Literal 100%_room")
                val exact =
                    names.mapIndexed { index, label ->
                        val place =
                            if (index == 1) {
                                DraftPlace(482_000_000, -1_232_000_000, PlaceSource.MANUAL.code, label)
                            } else {
                                DraftPlace(null, null, PlaceSource.MANUAL.code, label)
                            }
                        publish(entries, "Fictional reading record $index", place, index)
                    }
                val sharedName = "sharednameonly"
                val matchingBody = "A fictional $sharedName in the journal."
                val matching = publish(entries, matchingBody, DraftPlace(null, null, PlaceSource.MANUAL.code, sharedName), 8)
                val state = SearchUiState(fixture.session)
                state.takeInitialFocus()
                val repository = SearchRepository(db, fixture.session)
                val detail = DetailRepository(db, fixture.session)
                val opened = mutableListOf<String>()
                val nav =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(KladdeRoute.Search)
                    }
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        val visible by nav.visible.collectAsState()
                        BackHandler(enabled = visible.canGoBack, onBack = nav::back)
                        when (val route = visible.route) {
                            KladdeRoute.Search -> {
                                SearchScreen(
                                    repository,
                                    state,
                                    SearchActions({
                                        opened += it
                                        nav.navigate(KladdeRoute.EntryDetail(it))
                                    }, {}, {}, { _, _ -> }, nav::back),
                                )
                            }

                            is KladdeRoute.EntryDetail -> {
                                EntryDetailScreen(route.entryId, detail, entries, onClose = nav::back, onEdit = {})
                            }

                            else -> {
                                error("Unexpected fixture route")
                            }
                        }
                    }
                }

                fun actualLabel(label: String) =
                    compose.onNode(
                        hasText(label) and !hasSetTextAction() and
                            !hasAnyAncestor(hasSetTextAction()),
                        useUnmergedTree = true,
                    )
                val noMatches = compose.onNodeWithText(context.getString(R.string.search_no_matches))

                fun lookup(
                    query: String,
                    label: String,
                    target: String,
                ) {
                    compose.runOnIdle { state.query(query) }
                    val row = actualLabel(label)
                    compose.waitUntil(8_000) { row.isDisplayed() || noMatches.isDisplayed() }
                    // Old Search resolves a true generic FTS miss but the saved name cannot be retrieved.
                    // Candidate presents the distinct source row; physical tap must be the exact saved entry.
                    row.assertIsDisplayed().performTouchInput { click() }
                    compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.EntryDetail(target) }
                    compose.runOnIdle {
                        assertEquals(listOf(target), opened)
                        opened.clear()
                    }
                    InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.Search && row.isDisplayed() }
                    compose.runOnIdle { assertEquals(SearchRequest(query), state.requests.value) }
                }
                lookup("paperonlyatrium", names[0], exact[0])
                lookup("opalplace", names[1], exact[1])
                lookup("cafébookshop", names[2], exact[2])
                lookup("100%_room", names[3], exact[3])
                compose.runOnIdle { state.query("100XXroom") }
                compose.waitUntil(8_000) { noMatches.isDisplayed() }
                actualLabel(names[3]).assertDoesNotExist() // Punctuation is literal, not wildcard syntax.

                compose.runOnIdle {
                    state.filters(SearchFilters(dates = SearchDates(day.plusDays(1), day.plusDays(1))))
                    state.query("paperonlyatrium")
                }
                val scoped = compose.onNodeWithText(context.getString(R.string.search_active_filters, 1))
                compose.waitUntil(8_000) { scoped.isDisplayed() && noMatches.isDisplayed() }
                actualLabel(names[0]).assertDoesNotExist() // No silent bypass of deliberate ordinary scope.
                compose.runOnIdle {
                    state.filters(SearchFilters())
                    state.query(sharedName)
                }
                val body = compose.onNodeWithText(matchingBody)
                compose.waitUntil(8_000) { body.isDisplayed() }
                actualLabel(sharedName).assertDoesNotExist()
                body.assertIsDisplayed().performTouchInput { click() }
                compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.EntryDetail(matching) }
                compose.runOnIdle { assertEquals(listOf(matching), opened) } // Same entry must not be repeated as a name row.
            }
        }

    @Test
    fun commonLiteralPlaceQueryRetainsOnlyThreeNewestExactSourceRows() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val names = (0..4).map { "atriumrecall $it" }
                val ids =
                    names.mapIndexed { index, label ->
                        publish(entries, "Fictional body $index", DraftPlace(null, null, PlaceSource.MANUAL.code, label), index)
                    }
                val state = SearchUiState(fixture.session)
                state.takeInitialFocus()
                state.query("atriumrecall")
                val opened = mutableListOf<String>()
                val repository = SearchRepository(db, fixture.session)
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({ opened += it }, {}, {}, { _, _ -> }, {}))
                    }
                }
                val first = compose.onNodeWithText(names.last())
                val noMatches = compose.onNodeWithText(context.getString(R.string.search_no_matches))
                compose.waitUntil(8_000) { first.isDisplayed() || noMatches.isDisplayed() }
                for (label in names.takeLast(3).reversed()) compose.onNodeWithText(label).assertIsDisplayed()
                for (label in names.dropLast(3)) compose.onNodeWithText(label).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.search_saved_place_more, 3)).assertIsDisplayed()
                first.performTouchInput { click() }
                compose.runOnIdle { assertEquals(listOf(ids.last()), opened) }
            }
        }

    @Test
    fun placeReadFailureIsNotEmptyRetryKeepsQueryAndVaultCloseRemovesNames() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val label = "PaperOnlyAtrium"
                val query = "paperonlyatrium"
                val body = "An ordinary fictional control body."
                val target = publish(entries, body, DraftPlace(null, null, PlaceSource.MANUAL.code, label), 0)
                val state = SearchUiState(fixture.session)
                state.takeInitialFocus()
                state.query(query)
                val opened = mutableListOf<String>()
                val repository = SearchRepository(db, fixture.session)
                // The unique disposable encrypted fixture owns this table. No production injection hook,
                // no real journal, and no mutation outside this test's isolated database.
                val writer = db.openHelper.writableDatabase
                writer.execSQL("ALTER TABLE entry_place RENAME TO injected_place_read_failure")
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({ opened += it }, {}, {}, { _, _ -> }, {}))
                    }
                }
                val failed = compose.onNodeWithText(context.getString(R.string.search_failed))
                val noMatches = compose.onNodeWithText(context.getString(R.string.search_no_matches))
                val row =
                    compose.onNode(
                        hasText(label) and !hasSetTextAction() and !hasAnyAncestor(hasSetTextAction()),
                        useUnmergedTree = true,
                    )
                compose.waitUntil(8_000) { failed.isDisplayed() }
                noMatches.assertDoesNotExist()
                row.assertDoesNotExist()
                // With the place table still unavailable, invalid and ordinary successful text searches
                // are genuine negatives: neither may attempt the place read and show its failure.
                compose.runOnIdle { state.query("%%%") }
                compose.waitUntil(8_000) { compose.onNodeWithText(context.getString(R.string.search_type_words)).isDisplayed() }
                failed.assertDoesNotExist()
                row.assertDoesNotExist()
                compose.runOnIdle { state.query("ordinary") }
                compose.waitUntil(8_000) { compose.onNodeWithText(body).isDisplayed() }
                failed.assertDoesNotExist()
                row.assertDoesNotExist()
                compose.runOnIdle { state.query(query) }
                compose.waitUntil(8_000) { failed.isDisplayed() }
                writer.execSQL("ALTER TABLE injected_place_read_failure RENAME TO entry_place")
                compose.onNodeWithText(context.getString(R.string.action_retry)).performTouchInput { click() }
                compose.waitUntil(8_000) { row.isDisplayed() }
                failed.assertDoesNotExist()
                noMatches.assertDoesNotExist()
                row.performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(SearchRequest(query), state.requests.value)
                    assertEquals(listOf(target), opened)
                }
                fixture.closeSession()
                compose.waitUntil(8_000) { !state.unlocked.value && !row.isDisplayed() }
                row.assertDoesNotExist()
                compose.runOnIdle { assertEquals(SearchRequest(), state.requests.value) }
            }
        }

    @Test
    fun representativeEncryptedJournalRecordsRareAndMissReadWithoutStaleTyping() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val count = 1_500
                val name = "CedarOldestAtrium"
                val id = UUID.randomUUID().toString()
                db.withTransaction {
                    repeat(count) { index ->
                        val savedDay = day.minusDays((count - index).toLong())
                        val instant = savedDay.atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
                        val key = if (index == 0) id else UUID.randomUUID().toString()
                        db.entryDao().insert(
                            EntryEntity(
                                key,
                                "A fictional journal note number $index.",
                                instant,
                                "UTC",
                                0,
                                savedDay.toString(),
                                720,
                                createdMs = instant,
                                updatedMs = instant,
                                manualPlace = true,
                            ),
                        )
                        db.entryPlaceDao().upsert(
                            EntryPlaceEntity(
                                key,
                                null,
                                null,
                                if (index == 0) name else "Reading room $index",
                                PlaceSource.MANUAL.code,
                            ),
                        )
                    }
                    SearchIndex(db).rebuildAll()
                }
                val repository = SearchRepository(db, fixture.session)
                val rare = "cedaroldestatrium"
                val absent = "noexistingplacefixture"
                assertEquals(emptyList<SearchMatch>(), repository.search(SearchRequest(rare)).matches)
                assertEquals(emptyList<SearchMatch>(), repository.search(SearchRequest(absent)).matches)

                suspend fun measure(
                    term: String,
                    expected: List<String>,
                ): Double {
                    val start = SystemClock.elapsedRealtimeNanos()
                    val result = withTimeout(8_000) { repository.observePlaceNames(term).first() }
                    val ms = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                    assertEquals(expected, result.rows.map(SearchPlaceMatch::entryId))
                    assertEquals(false, result.hasMore)
                    return ms
                }
                val firstRareMs = measure(rare, listOf(id))
                val steadyMissMs = measure(absent, emptyList())
                val steadyRareMs = measure(rare, listOf(id))
                val state = SearchUiState(fixture.session)
                state.takeInitialFocus()
                state.query(rare)
                val opened = mutableListOf<String>()
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({ opened += it }, {}, {}, { _, _ -> }, {}))
                    }
                }
                val row = compose.onNodeWithText(name)
                compose.waitUntil(8_000) { row.isDisplayed() }
                val noMatches = compose.onNodeWithText(context.getString(R.string.search_no_matches))
                compose.runOnIdle { state.query(absent) }
                compose.waitUntil(8_000) { noMatches.isDisplayed() }
                row.assertDoesNotExist()
                val start = SystemClock.elapsedRealtimeNanos()
                // Rapid ordinary request replacements while the fallback is enabled; only final result visible.
                compose.runOnIdle { state.query("reading room") }
                compose.runOnIdle { state.query("anotherabsentname") }
                compose.runOnIdle { state.query(rare) }
                compose.waitUntil(8_000) { row.isDisplayed() }
                compose.onNodeWithText("Reading room 1499").assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.search_no_matches)).assertDoesNotExist()
                row.performTouchInput { click() }
                compose.runOnIdle {
                    assertEquals(listOf(id), opened)
                    assertEquals(SearchRequest(rare), state.requests.value)
                }
                val finalRequestMs = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                InstrumentationRegistry.getInstrumentation().sendStatus(
                    2,
                    Bundle().apply {
                        putString(
                            "stream",
                            "\nPLACE_SEARCH_REPRESENTATIVE rows=$count oldest_rare_first_ms=$firstRareMs " +
                                "steady_absent_ms=$steadyMissMs steady_rare_ms=$steadyRareMs final_typing_and_tap_ms=$finalRequestMs\n",
                        )
                    },
                )
            }
        }

    private suspend fun publish(
        entries: EntriesRepository,
        body: String,
        place: DraftPlace,
        minute: Int,
    ): String {
        val instant = day.atTime(12, minute).toInstant(ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(instant, ZoneOffset.UTC)))
        val stamp =
            checkNotNull(
                entries.autosave(
                    draft.stamp.id,
                    1,
                    draft.payload.copy(body = body, place = place, manualPlace = true),
                ),
            ).stamp
        return (entries.publish(stamp) as PublishResult.Published).entryId
    }
}
