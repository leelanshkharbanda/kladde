package com.kladde.app.search

import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.time.LocalDate

internal data class SearchFacetOption(
    val id: String,
    val label: String,
    val detail: String?,
)

internal data class SearchDirectory(
    val people: List<SearchFacetOption>,
    val tags: List<SearchFacetOption>,
)

internal data class SearchPosition(
    val index: Int = 0,
    val offset: Int = 0,
)

internal class SearchUiState(
    private val vault: VaultSession,
) {
    private val monitor = Any()
    private val current = MutableStateFlow(SearchRequest())
    private val open = MutableStateFlow(vault.isOpen)
    private var position = SearchPosition()
    private var requestFocus = true
    val requests = current.asStateFlow()
    val unlocked = open.asStateFlow()

    init {
        vault.registerResource {
            synchronized(monitor) {
                open.value = false
                current.value = SearchRequest()
                position = SearchPosition()
                requestFocus = false
            }
        }
    }

    fun query(value: String) = update { it.copy(query = value) }

    fun filters(value: SearchFilters) = update { it.copy(filters = value) }

    fun openWithFilters(value: SearchFilters) {
        synchronized(monitor) {
            if (!vault.isOpen) return
            position = SearchPosition()
            current.value = SearchRequest(filters = value)
            requestFocus = false
        }
    }

    private fun update(change: (SearchRequest) -> SearchRequest) {
        synchronized(monitor) {
            if (!vault.isOpen) return
            val next = change(current.value)
            if (next != current.value) {
                position = SearchPosition()
                current.value = next
            }
        }
    }

    fun position(request: SearchRequest): SearchPosition =
        synchronized(monitor) {
            if (vault.isOpen && current.value == request) position else SearchPosition()
        }

    fun position(
        request: SearchRequest,
        value: SearchPosition,
    ) {
        synchronized(monitor) {
            if (vault.isOpen && current.value == request) position = value
        }
    }

    fun takeInitialFocus(): Boolean =
        synchronized(monitor) {
            (vault.isOpen && requestFocus).also { requestFocus = false }
        }

    fun leavingSearch() {
        synchronized(monitor) { if (vault.isOpen) requestFocus = true }
    }
}

internal fun parseSearchDates(
    from: String,
    through: String,
): Result<SearchDates?> =
    runCatching {
        fun date(input: String): LocalDate? = input.trim().takeUnless(String::isEmpty)?.let { LocalDate.parse(it) }
        val start = date(from)
        val end = date(through)
        if (start == null && end == null) null else SearchDates(start, end)
    }

internal fun SearchFilters.toggleMedia(kind: SearchMedia): SearchFilters =
    copy(
        media =
            when {
                kind in media -> media - kind
                kind == SearchMedia.ANY_ATTACHMENT -> setOf(kind)
                else -> media - SearchMedia.ANY_ATTACHMENT + kind
            },
    )
