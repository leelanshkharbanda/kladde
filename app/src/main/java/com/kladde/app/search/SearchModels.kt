package com.kladde.app.search

import com.kladde.app.database.MediaKind
import java.time.LocalDate

internal data class SearchDates(
    val from: LocalDate? = null,
    val through: LocalDate? = null,
) {
    init {
        require(from != null || through != null)
        require(from == null || from.year in 1..9999)
        require(through == null || through.year in 1..9999)
        require(from == null || through == null || from <= through)
    }
}

internal enum class SearchMedia { ANY_ATTACHMENT, IMAGE, AUDIO }

internal data class SearchFilters(
    val personIds: Set<String> = emptySet(),
    val tagIds: Set<String> = emptySet(),
    val moods: Set<Int> = emptySet(),
    val dates: SearchDates? = null,
    val bookmarkedOnly: Boolean = false,
    val media: Set<SearchMedia> = emptySet(),
) {
    init {
        require(moods.all { it in 1..5 })
    }

    val activeCount: Int get() =
        listOf(
            personIds.isNotEmpty(),
            tagIds.isNotEmpty(),
            moods.isNotEmpty(),
            dates != null,
            bookmarkedOnly,
            media.isNotEmpty(),
        ).count { it }
}

internal data class SearchRequest(
    val query: String = "",
    val filters: SearchFilters = SearchFilters(),
) {
    fun clearFilters() = copy(filters = SearchFilters())
}

internal data class SearchMatch(
    val entryId: String,
    val day: LocalDate,
    val occurredMs: Long,
    val offsetSec: Int,
    val minute: Int,
    val mood: Int?,
)

internal data class SearchPlaceMatch(
    val entryId: String,
    val day: LocalDate,
    val label: String,
)

internal data class SearchPlaceMatches(
    val rows: List<SearchPlaceMatch>,
    val hasMore: Boolean,
)

internal enum class SearchInputError { NO_SEARCHABLE_TEXT, TEXT_TOO_LONG, TOO_MANY_SELECTIONS }

internal sealed interface SearchResult {
    val matches: List<SearchMatch>
    val hasEntries: Boolean
    val activeCount: Int

    data class Unfiltered(
        override val matches: List<SearchMatch>,
    ) : SearchResult {
        override val hasEntries get() = matches.isNotEmpty()
        override val activeCount get() = 0
    }

    data class Filtered(
        override val matches: List<SearchMatch>,
        override val hasEntries: Boolean,
        override val activeCount: Int,
    ) : SearchResult

    data class InvalidQuery(
        val reason: SearchInputError,
        override val hasEntries: Boolean,
    ) : SearchResult {
        override val matches = emptyList<SearchMatch>()
        override val activeCount get() = 0
    }
}

internal fun SearchMedia.kindCode(): String? =
    when (this) {
        SearchMedia.ANY_ATTACHMENT -> null
        SearchMedia.IMAGE -> MediaKind.IMAGE.code
        SearchMedia.AUDIO -> MediaKind.AUDIO.code
    }
