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
