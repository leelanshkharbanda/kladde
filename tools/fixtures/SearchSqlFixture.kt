package com.kladde.app.search

import java.time.LocalDate
import java.util.Base64

fun main() {
    val day = LocalDate.parse("2027-01-02")
    val ana = SearchFilters(personIds = setOf("ana"))
    val tea = SearchFilters(tagIds = setOf("tea"))
    val fixtures =
        mapOf(
            "all" to SearchRequest(),
            "blank" to SearchRequest(" \t"),
            "anaTeaDay" to SearchRequest(filters = ana.copy(tagIds = setOf("tea"), dates = SearchDates(day, day))),
            "overlap" to SearchRequest(filters = ana.copy(tagIds = setOf("tea", "walk"))),
            "sameName" to SearchRequest(filters = SearchFilters(personIds = setOf("ana-other"))),
            "allFacets" to
                SearchRequest(
                    "RÉPOS",
                    ana.copy(
                        tagIds = setOf("tea", "walk"),
                        moods = setOf(2, 4),
                        dates = SearchDates(day, day),
                        bookmarkedOnly = true,
                        media = setOf(SearchMedia.IMAGE, SearchMedia.AUDIO),
                    ),
                ),
            "audio" to SearchRequest(filters = SearchFilters(media = setOf(SearchMedia.AUDIO))),
            "images" to SearchRequest(filters = SearchFilters(media = setOf(SearchMedia.IMAGE))),
            "attachments" to SearchRequest(filters = SearchFilters(media = setOf(SearchMedia.ANY_ATTACHMENT))),
            "prefix" to SearchRequest("stat"),
            "unknown" to SearchRequest("unknown"),
            "station" to SearchRequest("station"),
            "person" to SearchRequest("ana-new"),
            "literal" to SearchRequest("\"OR\" NEAR *"),
            "unicode" to SearchRequest("हिंदी"),
            "punctuation" to SearchRequest("!! \" \\ 📓", tea),
            "privateNote" to SearchRequest("noteprivacyonly"),
            "draft" to SearchRequest("draftprivacyonly"),
            "cancelledTranscript" to SearchRequest("cancelledtranscriptonly"),
            "unsafeIdentifier" to SearchRequest(filters = SearchFilters(personIds = setOf("o'reilly"))),
            "emptyInterval" to SearchRequest(filters = SearchFilters(dates = SearchDates(day.minusDays(1), day.minusDays(1)))),
            "queryTooLarge" to SearchRequest("a".repeat(1025)),
            "manySelections" to SearchRequest(filters = SearchFilters(tagIds = (1..901).map(Int::toString).toSet())),
        )

    fun encoded(value: String) = Base64.getEncoder().encodeToString(value.toByteArray(Charsets.UTF_8))
    fixtures.forEach { (name, request) ->
        val statement = request.statement()
        val args =
            statement.values.map { value ->
                when (value) {
                    is String -> "s:" + encoded(value)
                    is Int -> "i:" + value
                    else -> error("Unexpected binding type")
                }
            }
        println((listOf(name, statement.activeCount, statement.error?.name ?: "ok", encoded(statement.sql)) + args).joinToString("\t"))
    }
}
