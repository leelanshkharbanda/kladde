package com.kladde.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import java.time.LocalDate

class SearchContractTest {
    @Test
    fun userSyntaxIsAlwaysPassedAsLiteralTerms() {
        assertEquals("\"a*\" \"OR*\" \"NEAR*\" \"हिंदी*\" \"café*\"", literalMatch("\"a\" OR NEAR */ हिंदी café"))
        assertEquals("\"élan*\"", literalMatch("élan"))
        assertNull(literalMatch(" /* \" : () 🌱"))
        val statement = SearchRequest("\"RÉPOS\"").statement()
        assertFalse(statement.sql.contains("RÉPOS"))
        assertEquals(listOf("\"RÉPOS*\""), statement.values)
    }

    @Test
    fun clearOnlyRemovesFacetsAndCountsActualGroups() {
        val day = LocalDate.of(2028, 2, 29)
        val filters =
            SearchFilters(
                personIds = setOf("id-one", "id-two"),
                tagIds = setOf("id-three"),
                moods = setOf(1, 4),
                dates = SearchDates(day, day),
                bookmarkedOnly = true,
                media = setOf(SearchMedia.AUDIO),
            )
        assertEquals(6, filters.activeCount)
        val request = SearchRequest("Tea", filters)
        assertEquals(7, request.statement().activeCount)
        assertEquals(SearchRequest("Tea"), request.clearFilters())
        assertEquals(1, request.clearFilters().statement().activeCount)
        assertEquals(0, SearchRequest().statement().activeCount)
        assertThrows(IllegalArgumentException::class.java) { SearchDates(day, day.minusDays(1)) }
    }

    @Test
    fun rejectedInputNeverCreatesAnUnfilteredRead() {
        val filters = SearchFilters(tagIds = setOf("some-tag"))
        assertEquals(SearchInputError.NO_SEARCHABLE_TEXT, SearchRequest("!!!", filters).statement().error)
        assertEquals(SearchInputError.TEXT_TOO_LONG, SearchRequest("a".repeat(1025)).statement().error)
        val tooMany = SearchFilters(personIds = (1..901).map(Int::toString).toSet())
        assertEquals(SearchInputError.TOO_MANY_SELECTIONS, SearchRequest(filters = tooMany).statement().error)
    }
}
