package com.kladde.app.search

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

class SearchScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun stagedMoodFilterCancelsAndAppliesWithoutClearingTheTypedQuery() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val session = VaultSession(UUID.randomUUID().toString(), ByteArray(32) { 33 })
            try {
                val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(database)
                publish(entries, "Tea near the lake", 4, "2024-02-29T08:00:00Z")
                publish(entries, "Tea in the city", 2, "2024-02-28T08:00:00Z")
                val state = SearchUiState(session)
                val repository = SearchRepository(database, session)
                compose.setContent {
                    KladdeTheme(darkTheme = true, reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({}, {}, {}, { _, _ -> }, {}))
                    }
                }
                compose.onNodeWithContentDescription(context.getString(R.string.search_hint)).performTextInput("Tea")
                waitFor("Tea near the lake")
                waitFor("Tea in the city")

                fun chooseMood() {
                    compose.onNodeWithText(context.getString(R.string.search_filters)).performClick()
                    val good = context.getString(R.string.mood_good)
                    compose.onNodeWithTag("search-filter-items").performScrollToNode(hasText(good))
                    compose.onNodeWithText(good).performClick()
                }
                chooseMood()
                compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
                assertEquals(SearchFilters(), state.requests.value.filters)
                waitFor("Tea in the city")

                chooseMood()
                compose.onNodeWithText(context.getString(R.string.action_apply)).performClick()
                waitFor("Tea near the lake")
                compose.onNodeWithText("Tea in the city").assertDoesNotExist()
                assertEquals(SearchRequest("Tea", SearchFilters(moods = setOf(4))), state.requests.value)

                compose.onNodeWithText(context.getString(R.string.search_clear_filters)).performClick()
                waitFor("Tea in the city")
                compose.onNodeWithText("Tea in the city").assertIsDisplayed()
                assertEquals(SearchRequest("Tea"), state.requests.value)
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(session.generationId))
            }
        }

    @Test
    fun oneWordRecoverySearchesOnlyThatWordAndRestoresTheOriginal(): Unit =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val session = VaultSession(UUID.randomUUID().toString(), ByteArray(32) { 33 })
            try {
                val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(database)
                val state = SearchUiState(session)
                val repository = SearchRepository(database, session)
                val original = "Tea, Rainbow tea"
                val arguments = InstrumentationRegistry.getArguments()
                val captureEvidence = arguments.getString("kladdeSearchEvidence") == "true"
                val dark = !captureEvidence || arguments.getString("kladdeSearchEvidenceTheme") != "light"
                state.takeInitialFocus()
                state.query(original)
                compose.setContent {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({}, {}, {}, { _, _ -> }, {}))
                    }
                }
                val offer = context.getString(R.string.search_try_one_word)
                val restore = context.getString(R.string.search_restore_original_query)
                waitFor(context.getString(R.string.search_no_entries))
                compose.onNodeWithText(offer).assertDoesNotExist()

                publish(entries, "Tea near the lake", 4, "2024-02-29T08:00:00Z")
                publish(entries, "Rain in the city", 2, "2024-02-28T08:00:00Z")
                waitFor(offer)
                compose.onNodeWithText("Rainbow").assertIsDisplayed()
                if (captureEvidence) saveEvidence(context, "search-word-recovery.png")
                compose.onNodeWithText("Tea").performClick()
                assertEquals(SearchRequest("Tea"), state.requests.value)
                waitFor("Tea near the lake")
                compose.onNodeWithText("Rain in the city").assertDoesNotExist()
                compose.onNodeWithText(offer).assertDoesNotExist()

                compose.onNodeWithText(restore).assertIsDisplayed()
                if (captureEvidence) saveEvidence(context, "search-word-result.png")
                compose.onNodeWithText(restore).performClick()
                assertEquals(SearchRequest(original), state.requests.value)
                waitFor(offer)
                compose.onNodeWithText(restore).assertDoesNotExist()

                compose.runOnIdle { state.filters(SearchFilters(bookmarkedOnly = true)) }
                waitFor(context.getString(R.string.search_no_matches))
                compose.onNodeWithText(offer).assertDoesNotExist()
                compose.onNodeWithText(context.getString(R.string.search_clear_filters)).assertIsDisplayed()
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(session.generationId))
            }
        }

    @Test
    fun appliedDateChipsUseOneLocalizedDayOrARealRangeAndKeepExactRemoval() =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val session = VaultSession(UUID.randomUUID().toString(), ByteArray(32) { 33 })
            try {
                val database = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val day = LocalDate.of(2026, 12, 26)
                val earlier = day.minusDays(1)
                val formatter =
                    DateTimeFormatter
                        .ofLocalizedDate(FormatStyle.MEDIUM)
                        .withLocale(context.resources.configuration.locales[0])
                val todayLabel = day.format(formatter)
                val earlierLabel = earlier.format(formatter)
                val state = SearchUiState(session)
                val repository = SearchRepository(database, session)
                state.openWithFilters(SearchFilters(dates = SearchDates(day, day)))
                state.query("redwoodonly")
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        SearchScreen(repository, state, SearchActions({}, {}, {}, { _, _ -> }, {}))
                    }
                }

                fun displayed(label: String) {
                    waitFor("× $label")
                    compose.onNodeWithText("× $label").assertIsDisplayed()
                    compose.onNodeWithContentDescription(context.getString(R.string.search_remove_filter, label)).assertIsDisplayed()
                }
                displayed(todayLabel)
                compose.runOnIdle { state.filters(SearchFilters(dates = SearchDates(earlier, day))) }
                displayed(context.getString(R.string.search_dates_span, earlierLabel, todayLabel))
                compose.runOnIdle { state.filters(SearchFilters(dates = SearchDates(from = day))) }
                displayed(context.getString(R.string.search_from_applied, todayLabel))
                compose.runOnIdle { state.filters(SearchFilters(dates = SearchDates(through = day))) }
                val through = context.getString(R.string.search_through_applied, todayLabel)
                displayed(through)
                compose.onNodeWithContentDescription(context.getString(R.string.search_remove_filter, through)).performClick()
                compose.runOnIdle { assertEquals(SearchRequest("redwoodonly"), state.requests.value) }
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(session.generationId))
            }
        }

    private fun saveEvidence(
        context: Context,
        filename: String,
    ) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun waitFor(body: String) {
        compose.waitUntil(8_000) { compose.onAllNodes(hasText(body)).fetchSemanticsNodes().isNotEmpty() }
    }

    private suspend fun publish(
        entries: EntriesRepository,
        body: String,
        mood: Int,
        instant: String,
    ) {
        val moment = EntryMoment.fromInstant(Instant.parse(instant), ZoneId.of("UTC"))
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val stamp = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body, mood = mood))).stamp
        check(entries.publish(stamp) is PublishResult.Published)
    }
}
