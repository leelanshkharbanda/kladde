package com.kladde.app.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchExcerptTest {
    @Test
    fun utf8OffsetsBecomeUtf16RangesInTheirOriginalSources() {
        val body = SearchSegment(SearchExcerptSource.Body, "😃 café", 10)
        val voice = SearchSegment(SearchExcerptSource.Recording("recording-id"), "é 🚆 station", 15)
        assertEquals(
            listOf(
                SearchExcerpt(body.source, body.text, listOf(SearchHighlight(3, 7)), false, false),
                SearchExcerpt(voice.source, voice.text, listOf(SearchHighlight(5, 12)), false, false),
            ),
            searchExcerpts("0 0 5 5 0 1 19 7 0 2 19 7", listOf(body, voice)),
        )
    }

    @Test
    fun longExcerptClipsContextWithoutSplittingSurrogates() {
        val body = "😃".repeat(80) + "station" + "🚆".repeat(80)
        val excerpt =
            searchExcerpts(
                "0 0 320 7",
                listOf(SearchSegment(SearchExcerptSource.Body, body, 647)),
            ).single()
        val span = excerpt.highlights.single()
        assertEquals("station", excerpt.text.substring(span.start, span.endExclusive))
        assertTrue(excerpt.leadingOmitted && excerpt.trailingOmitted)
        assertTrue(excerpt.text.first().isHighSurrogate())
        assertTrue(excerpt.text.last().isLowSurrogate())
    }

    @Test
    fun anInvalidOrCrossSourceRangeNeverLabelsARecording() {
        val body = SearchSegment(SearchExcerptSource.Body, "ab", 2)
        val voice = SearchSegment(SearchExcerptSource.Recording("recording-id"), "cd", 2)
        assertTrue(searchExcerpts("0 0 1 3 0 1 7 1", listOf(body, voice)).isEmpty())
    }
}
