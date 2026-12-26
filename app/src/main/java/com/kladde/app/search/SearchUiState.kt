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
    private var beforeWordChoice: SearchRequest? = null
    private var requestFocus = true

    // Only one ordinary Search is remembered while a report drill-down is active.
    private data class OrdinarySearch(
        val request: SearchRequest,
        val position: SearchPosition,
        val beforeWordChoice: SearchRequest?,
    )

    private var ordinaryBeforeContext: OrdinarySearch? = null
    val requests = current.asStateFlow()
    val unlocked = open.asStateFlow()

    init {
        vault.registerResource {
            synchronized(monitor) {
                open.value = false
                setRequest(SearchRequest())
                beforeWordChoice = null
                ordinaryBeforeContext = null
                requestFocus = false
            }
        }
    }

    fun query(value: String) = update { it.copy(query = value) }

    fun filters(value: SearchFilters) = update { it.copy(filters = value) }

    fun trySingleWord(
        request: SearchRequest,
        word: String,
    ) {
        synchronized(monitor) {
            if (!vault.isOpen || current.value != request || word !in request.singleWordChoices()) return
            beforeWordChoice = request
            setRequest(request.copy(query = word))
        }
    }

    fun canRestoreOriginalQuery(request: SearchRequest): Boolean =
        synchronized(monitor) {
            vault.isOpen && current.value == request && beforeWordChoice != null
        }

    fun restoreOriginalQuery(request: SearchRequest) {
        synchronized(monitor) {
            if (!vault.isOpen || current.value != request) return
            val original = beforeWordChoice ?: return
            beforeWordChoice = null
            setRequest(original)
        }
    }

    fun openWithFilters(value: SearchFilters) {
        synchronized(monitor) {
            if (!vault.isOpen) return
            if (ordinaryBeforeContext == null) {
                ordinaryBeforeContext = OrdinarySearch(current.value, position, beforeWordChoice)
            }
            beforeWordChoice = null
            setRequest(SearchRequest(filters = value))
            requestFocus = false
        }
    }

    /** Explicit Home Search starts the ordinary task, not the previous report's drill-down. */
    fun openJournalSearch() {
        synchronized(monitor) {
            if (!vault.isOpen) return
            ordinaryBeforeContext?.let { ordinary ->
                ordinaryBeforeContext = null
                setRequest(ordinary.request)
                position = ordinary.position
                beforeWordChoice = ordinary.beforeWordChoice
            }
            requestFocus = true
        }
    }

    private fun update(change: (SearchRequest) -> SearchRequest) {
        synchronized(monitor) {
            if (!vault.isOpen) return
            val next = change(current.value)
            if (next != current.value) {
                beforeWordChoice = null
                setRequest(next)
            }
        }
    }

    private fun setRequest(request: SearchRequest) {
        position = SearchPosition()
        current.value = request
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
