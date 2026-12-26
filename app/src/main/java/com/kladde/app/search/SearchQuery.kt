package com.kladde.app.search

import java.text.Normalizer

internal data class SearchStatement(
    val sql: String,
    val values: List<Any>,
    val activeCount: Int = 0,
    val error: SearchInputError? = null,
)

private val literalTerms = Regex("""[\p{L}\p{N}\p{Co}][\p{L}\p{N}\p{Co}\p{M}]*""")

private const val MAX_QUERY_LENGTH = 1_024
private const val MAX_CHOICE_LENGTH = 32

private fun searchTerms(raw: String): Sequence<String> = literalTerms.findAll(raw).map { it.value }

internal fun literalMatch(raw: String): String? =
    searchTerms(raw)
        .joinToString(" ") { "\"$it*\"" }
        .ifEmpty { null }

internal fun SearchRequest.singleWordChoices(): List<String> {
    if (filters.activeCount != 0 || query.length > MAX_QUERY_LENGTH) return emptyList()
    return searchTerms(query)
        .filter { it.length <= MAX_CHOICE_LENGTH }
        .distinctBy { Normalizer.normalize(it, Normalizer.Form.NFC).lowercase() }
        .take(3)
        .toList()
        .takeIf { it.size >= 2 }
        .orEmpty()
}

internal fun SearchRequest.statement(): SearchStatement {
    fun rejected(reason: SearchInputError) =
        SearchStatement(
            SEARCH_ROWS.replace("%JOIN%", "").replace("%WHERE%", "WHERE 0"),
            emptyList(),
            error = reason,
        )

    if (query.length > MAX_QUERY_LENGTH) return rejected(SearchInputError.TEXT_TOO_LONG)
    val hasText = query.isNotBlank()
    val expression =
        if (hasText) {
            literalMatch(query) ?: return rejected(SearchInputError.NO_SEARCHABLE_TEXT)
        } else {
            null
        }
    if (filters.personIds.size.toLong() + filters.tagIds.size > 900) {
        return rejected(SearchInputError.TOO_MANY_SELECTIONS)
    }

    val values = mutableListOf<Any>()
    val conditions = mutableListOf<String>()

    fun add(
        condition: String,
        vararg arguments: Any,
    ) {
        conditions += condition
        values.addAll(arguments)
    }

    fun select(
        group: Collection<Any>,
        condition: (String) -> String,
    ) {
        if (group.isNotEmpty()) add(condition(group.joinToString(",") { "?" }), *group.toTypedArray())
    }

    expression?.let { add("entry_fts MATCH ?", it) }
    select(filters.personIds.sorted()) {
        "e.id IN (SELECT m.entry_id FROM mention AS m WHERE m.person_id IN ($it))"
    }
    select(filters.tagIds.sorted()) {
        "e.id IN (SELECT t.entry_id FROM entry_tag AS t WHERE t.tag_id IN ($it))"
    }
    select(filters.moods.sorted()) { "e.mood IN ($it)" }
    filters.dates?.from?.let { add("e.local_day >= ?", it.toString()) }
    filters.dates?.through?.let { add("e.local_day <= ?", it.toString()) }
    if (filters.bookmarkedOnly) {
        add("e.id IN (SELECT b.id FROM entry AS b WHERE b.bookmarked_ms IS NOT NULL)")
    }
    if (SearchMedia.ANY_ATTACHMENT in filters.media) {
        add("EXISTS (SELECT 1 FROM entry_media AS a WHERE a.entry_id = e.id)")
    } else {
        select(filters.media.mapNotNull(SearchMedia::kindCode).sorted()) {
            "EXISTS (SELECT 1 FROM entry_media AS a JOIN media AS m ON m.id = a.media_id " +
                "WHERE a.entry_id = e.id AND m.kind IN ($it))"
        }
    }

    val join =
        if (expression == null) {
            ""
        } else {
            "JOIN search_map AS s ON s.entry_id = e.id " +
                "JOIN entry_fts ON entry_fts.rowid = s.rowid"
        }
    val where = if (conditions.isEmpty()) "" else conditions.joinToString(" AND ", prefix = "WHERE ")
    return SearchStatement(
        SEARCH_ROWS.replace("%JOIN%", join).replace("%WHERE%", where),
        values,
        filters.activeCount + if (hasText) 1 else 0,
    )
}

// The direct ordered scan can use the saved-date index. An empty journal alone emits a sentinel;
// when matches are absent and there is no sentinel, the same SQL snapshot contains other entries.
private const val SEARCH_ROWS = """
    SELECT e.id, e.local_day, e.occurred_ms, e.offset_sec, e.minute, e.mood, 1 AS has_entries
    FROM entry AS e
    %JOIN%
    %WHERE%
    UNION ALL
    SELECT NULL, NULL, NULL, NULL, NULL, NULL, 0
    WHERE NOT EXISTS(SELECT 1 FROM entry)
    ORDER BY local_day DESC, occurred_ms DESC, id DESC
"""
