package com.kladde.app.search

import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.RouteSanitizer
import com.kladde.app.vault.VaultSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class SearchUiContractTest {
    @Test
    fun inclusiveLeapDateOpenEndpointsAndInvalidOrderAreDistinct() {
        assertNull(parseSearchDates("", " ").getOrThrow())
        assertEquals(SearchDates(through = LocalDate.of(2024, 2, 29)), parseSearchDates("", "2024-02-29").getOrThrow())
        assertTrue(parseSearchDates("2023-02-29", "").isFailure)
        assertTrue(parseSearchDates("2024-03-01", "2024-02-29").isFailure)
    }

    @Test
    fun anyAttachmentAndSpecificKindsNeverCompete() {
        val any = SearchFilters().toggleMedia(SearchMedia.ANY_ATTACHMENT)
        val image = any.toggleMedia(SearchMedia.IMAGE)
        assertEquals(setOf(SearchMedia.ANY_ATTACHMENT), any.media)
        assertEquals(setOf(SearchMedia.IMAGE), image.media)
        assertEquals(setOf(SearchMedia.IMAGE, SearchMedia.AUDIO), image.toggleMedia(SearchMedia.AUDIO).media)
        assertEquals(setOf(SearchMedia.ANY_ATTACHMENT), image.toggleMedia(SearchMedia.ANY_ATTACHMENT).media)
    }

    @Test
    fun aRecordingResultKeepsItsStableEntryAndRecordingIdsOnAnInternalRoute() {
        val entry = "10000000-0000-0000-0000-000000000001"
        val recording = "10000000-0000-0000-0000-000000000002"
        assertTrue(RouteSanitizer.isValid(KladdeRoute.EntryRecording(entry, recording)))
        assertFalse(RouteSanitizer.isValid(KladdeRoute.EntryRecording(entry, "bad recording")))
        assertFalse(RouteSanitizer.isValid(KladdeRoute.EntryRecording("bad entry", recording)))
        assertNull(RouteSanitizer.fromExternalAction("com.kladde.app.action.OPEN_RECORDING", entry))
    }

    @Test
    fun pendingScrolledSearchAvoidsTopControlsButFreshAndResolvedStatesKeepThem() {
        val request = SearchRequest("Field")
        val sameRequestRead = SearchRead(request)
        val scrolled = SearchPosition(4, 19)
        assertFalse(sameRequestRead.showControls(scrolled))
        assertFalse(sameRequestRead.showControls(SearchPosition(0, 40)))
        assertTrue(sameRequestRead.showControls(SearchPosition()))

        assertTrue(SearchRead(request, failed = true).showControls(scrolled))
        assertTrue(SearchRead(request, SearchResult.Unfiltered(emptyList())).showControls(scrolled))
        assertTrue(
            SearchRead(request, SearchResult.Filtered(emptyList(), hasEntries = true, activeCount = 1))
                .showControls(scrolled),
        )
        assertTrue(
            SearchRead(request, SearchResult.InvalidQuery(SearchInputError.NO_SEARCHABLE_TEXT, true))
                .showControls(scrolled),
        )
    }

    @Test
    fun onlyAResolvedTextOnlyMissOffersOriginalDistinctWords() {
        val request = SearchRequest("Tea tea, हिंदी CAFÉ café OR fourth")
        val miss = SearchResult.Filtered(emptyList(), hasEntries = true, activeCount = 1)

        assertEquals(listOf("Tea", "हिंदी", "CAFÉ"), SearchRead(request, miss).singleWordChoices())
        assertEquals(listOf("Tea", "OR"), SearchRead(SearchRequest("Tea OR tea"), miss).singleWordChoices())
        assertEquals(listOf("CAFÉ", "हिंदी"), SearchRead(SearchRequest("CAFÉ café हिंदी"), miss).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(SearchRequest("Tea tEA"), miss).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(SearchRequest("🌿 !!!"), miss).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(SearchRequest("a".repeat(33) + " Tea"), miss).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(SearchRequest("a ".repeat(520)), miss).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(request).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(request, failed = true).singleWordChoices())
        assertEquals(emptyList<String>(), SearchRead(request, miss.copy(hasEntries = false)).singleWordChoices())
        assertEquals(
            emptyList<String>(),
            SearchRead(
                request.copy(filters = SearchFilters(bookmarkedOnly = true)),
                miss.copy(activeCount = 2),
            ).singleWordChoices(),
        )
        assertEquals(
            emptyList<String>(),
            SearchRead(
                request,
                SearchResult.InvalidQuery(SearchInputError.TEXT_TOO_LONG, hasEntries = true),
            ).singleWordChoices(),
        )

        val entry = SearchMatch("fixture", LocalDate.of(2024, 1, 1), 0L, 0, 0, null)
        assertEquals(emptyList<String>(), SearchRead(request, miss.copy(matches = listOf(entry))).singleWordChoices())
    }

    @Test
    fun sharedPrefixChoicesKeepTheirDistinguishingEndings() {
        val prefix = "W".repeat(30)
        val words = listOf(prefix + "in", prefix + "us")
        val miss = SearchResult.Filtered(emptyList(), hasEntries = true, activeCount = 1)

        assertEquals(words, SearchRead(SearchRequest(words.joinToString(" ")), miss).singleWordChoices())
    }

    @Test
    fun aWordChoiceKeepsOnlyTheExactPriorQueryAndCannotOutliveEditsOrVaultLock() {
        val vault = VaultSession("synthetic-search-word-choice", ByteArray(32))
        val ui = SearchUiState(vault)
        val original = SearchRequest(" Tea, Hindi tea ")
        ui.query(original.query)
        ui.trySingleWord(original, "tea")
        assertEquals(original, ui.requests.value)

        ui.trySingleWord(original, "Tea")
        val selected = SearchRequest("Tea")
        assertEquals(selected, ui.requests.value)
        assertTrue(ui.canRestoreOriginalQuery(selected))
        ui.trySingleWord(original, "Hindi")
        assertEquals(selected, ui.requests.value)
        ui.restoreOriginalQuery(selected)
        assertEquals(original, ui.requests.value)
        assertFalse(ui.canRestoreOriginalQuery(original))

        ui.trySingleWord(original, "Hindi")
        ui.query("Tea and a new word")
        ui.restoreOriginalQuery(ui.requests.value)
        assertEquals(SearchRequest("Tea and a new word"), ui.requests.value)

        ui.query(original.query)
        ui.trySingleWord(original, "Tea")
        ui.filters(SearchFilters(bookmarkedOnly = true))
        val filtered = selected.copy(filters = SearchFilters(bookmarkedOnly = true))
        ui.restoreOriginalQuery(filtered)
        assertEquals(filtered, ui.requests.value)
        assertFalse(ui.canRestoreOriginalQuery(filtered))

        ui.openWithFilters(SearchFilters())
        ui.query(original.query)
        ui.trySingleWord(original, "Tea")
        vault.close()
        ui.restoreOriginalQuery(selected)
        assertEquals(SearchRequest(), ui.requests.value)
        assertFalse(ui.canRestoreOriginalQuery(selected))
    }

    @Test
    fun reportDrillDownNeverNarrowsAFirstIndependentJournalSearch() {
        val vault = VaultSession("synthetic-context", ByteArray(32))
        try {
            val ui = SearchUiState(vault)
            val day = LocalDate.of(2026, 12, 26)
            val filter = SearchFilters(dates = SearchDates(day, day))
            ui.openWithFilters(filter)
            assertFalse(ui.takeInitialFocus())
            ui.query("context only")
            val contextual = SearchRequest("context only", filter)
            ui.position(contextual, SearchPosition(3, 7))
            ui.leavingSearch()
            assertEquals(contextual, ui.requests.value)
            assertEquals(SearchPosition(3, 7), ui.position(contextual))

            ui.openJournalSearch()
            assertEquals(SearchRequest(), ui.requests.value)
            assertEquals(SearchPosition(), ui.position(ui.requests.value))
            assertTrue(ui.takeInitialFocus())
        } finally {
            vault.close()
        }
    }

    @Test
    fun deliberateJournalCriteriaAndPositionSurviveSeveralReportDrillDownsUntilLock() {
        val vault = VaultSession("synthetic-ordinary-search", ByteArray(32))
        val ui = SearchUiState(vault)
        val date = LocalDate.of(2026, 12, 25)
        val ordinary = SearchRequest("redwoodonly", SearchFilters(bookmarkedOnly = true, dates = SearchDates(date, date)))
        val position = SearchPosition(4, 15)
        ui.openJournalSearch()
        ui.query(ordinary.query)
        ui.filters(ordinary.filters)
        ui.position(ordinary, position)
        ui.openWithFilters(SearchFilters(moods = setOf(4)))
        ui.query("temporary mood history")
        ui.openWithFilters(SearchFilters(personIds = setOf("synthetic-person")))
        assertEquals(SearchRequest(filters = SearchFilters(personIds = setOf("synthetic-person"))), ui.requests.value)
        ui.openJournalSearch()
        assertEquals(ordinary, ui.requests.value)
        assertEquals(position, ui.position(ordinary))
        ui.openJournalSearch()
        assertEquals(ordinary, ui.requests.value)
        assertEquals(position, ui.position(ordinary))

        ui.openWithFilters(SearchFilters(dates = SearchDates(date.plusDays(1))))
        vault.close()
        ui.openJournalSearch()
        assertEquals(SearchRequest(), ui.requests.value)
        assertEquals(SearchPosition(), ui.position(ordinary))
        assertFalse(ui.takeInitialFocus())
    }

    @Test
    fun ordinaryWordChoiceCanStillRestoreItsExactQueryAfterAReportDetour() {
        val vault = VaultSession("synthetic-context-word-choice", ByteArray(32))
        try {
            val ui = SearchUiState(vault)
            val original = SearchRequest("Tea, Rainbow tea")
            ui.query(original.query)
            ui.trySingleWord(original, "Tea")
            val selected = SearchRequest("Tea")
            assertTrue(ui.canRestoreOriginalQuery(selected))
            ui.openWithFilters(SearchFilters(bookmarkedOnly = true))
            assertFalse(ui.canRestoreOriginalQuery(ui.requests.value))
            ui.openJournalSearch()
            assertEquals(selected, ui.requests.value)
            assertTrue(ui.canRestoreOriginalQuery(selected))
            ui.restoreOriginalQuery(selected)
            assertEquals(original, ui.requests.value)
        } finally {
            vault.close()
        }
    }

    @Test
    fun unlockedPositionBelongsToOneRequestAndLockClearsEveryCriterion() {
        val vault = VaultSession("synthetic-session", ByteArray(32))
        val ui = SearchUiState(vault)
        assertTrue(ui.takeInitialFocus())
        assertFalse(ui.takeInitialFocus())
        ui.query("synthetic")
        ui.filters(SearchFilters(personIds = setOf("fixture-id")))
        val request = ui.requests.value
        ui.position(request, SearchPosition(2, 17))
        assertEquals(SearchPosition(2, 17), ui.position(request))
        ui.filters(SearchFilters())
        assertEquals("synthetic", ui.requests.value.query)
        assertEquals(SearchPosition(), ui.position(ui.requests.value))
        ui.position(request, SearchPosition(9, 19))
        assertEquals(SearchPosition(), ui.position(ui.requests.value))
        vault.close()
        assertFalse(ui.unlocked.value)
        ui.query("must stay cleared")
        assertEquals(SearchRequest(), ui.requests.value)
        assertEquals(SearchPosition(), ui.position(request))
        assertFalse(ui.takeInitialFocus())
    }
}
