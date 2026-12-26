package com.kladde.app.search

import android.database.Cursor
import android.os.CancellationSignal
import androidx.sqlite.db.SimpleSQLiteQuery
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.suspendCancellableCoroutine
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchRepository(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) {
    private val lifetime = Job()

    init {
        vault.registerResource { lifetime.cancel() }
    }

    fun observe(requests: Flow<SearchRequest>): Flow<SearchResult> =
        channelFlow {
            inVault {
                requests.distinctUntilChanged().flatMapLatest(::observe).buffer(Channel.RENDEZVOUS).collect { result ->
                    checkOpen()
                    send(result)
                }
            }
        }.buffer(Channel.RENDEZVOUS)

    fun observe(request: SearchRequest): Flow<SearchResult> =
        channelFlow {
            inVault {
                val statement = request.statement()
                val tables = observedTables(request)
                database.invalidationTracker
                    .createFlow(*tables)
                    .mapLatest { read(statement) }
                    .distinctUntilChanged()
                    .collect {
                        checkOpen()
                        send(it)
                    }
            }
        }.buffer(Channel.RENDEZVOUS)

    suspend fun search(request: SearchRequest): SearchResult = inVault { read(request.statement()) }

    // Only an ordinary resolved text miss asks for these actual saved names. No label directory is kept.
    fun observePlaceNames(query: String): Flow<SearchPlaceMatches> =
        channelFlow {
            inVault {
                require(query.isNotBlank() && SearchRequest(query).statement().error == null)
                val term = query.trim()
                database.invalidationTracker
                    .createFlow("entry", "entry_place")
                    .mapLatest { readPlaceNames(term) }
                    .distinctUntilChanged()
                    .collect {
                        checkOpen()
                        send(it)
                    }
            }
        }.buffer(Channel.RENDEZVOUS)

    private suspend fun readPlaceNames(term: String): SearchPlaceMatches =
        readCursor(
            """SELECT e.id, e.local_day, p.label
           FROM entry e JOIN entry_place p ON p.entry_id = e.id
           WHERE p.label IS NOT NULL AND length(trim(p.label)) > 0
           ORDER BY e.local_day DESC, e.occurred_ms DESC, e.id DESC""",
            emptyList(),
        ) { cursor, cancellation ->
            // Use the same literal, Unicode-aware contains comparison as people/tag shortcuts, not FTS or LIKE syntax.
            // The join has at most one place per saved entry. Retain only three recent hits and one truthful sentinel.
            val matches = ArrayList<SearchPlaceMatch>(4)
            while (cursor.moveToNext()) {
                cancellation.throwIfCanceled()
                val label = cursor.getString(2)
                if (label.contains(term, ignoreCase = true)) {
                    matches.add(SearchPlaceMatch(cursor.getString(0), LocalDate.parse(cursor.getString(1)), label))
                    if (matches.size == 4) break
                }
            }
            SearchPlaceMatches(matches.take(3), matches.size > 3)
        }

    fun observeDirectory(): Flow<SearchDirectory> =
        channelFlow {
            inVault {
                database.invalidationTracker
                    .createFlow("person", "tag")
                    .mapLatest {
                        readCursor(
                            """
                            SELECT 0 AS kind, id, COALESCE(NULLIF(display_name, ''), handle) AS name, handle FROM person
                            UNION ALL SELECT 1, id, name, emoji FROM tag
                            ORDER BY kind, name COLLATE NOCASE, id
                            """.trimIndent(),
                            emptyList(),
                        ) { cursor, cancellation ->
                            val people = mutableListOf<SearchFacetOption>()
                            val tags = mutableListOf<SearchFacetOption>()
                            while (cursor.moveToNext()) {
                                cancellation.throwIfCanceled()
                                val option = SearchFacetOption(cursor.getString(1), cursor.getString(2), cursor.getString(3))
                                if (cursor.getInt(0) == 0) people += option else tags += option
                            }
                            SearchDirectory(people, tags)
                        }
                    }.distinctUntilChanged()
                    .collect { send(it) }
            }
        }.buffer(Channel.RENDEZVOUS)

    fun observeViewport(
        query: String,
        rows: List<SearchMatch>,
    ): Flow<Map<String, List<SearchExcerpt>>> =
        channelFlow {
            require(rows.size <= 32)
            if (rows.isEmpty()) {
                send(emptyMap())
                return@channelFlow
            }
            inVault {
                val tables = if (query.isBlank()) arrayOf("entry") else ALL_SEARCH_TABLES
                database.invalidationTracker
                    .createFlow(*tables)
                    .mapLatest {
                        if (query.isBlank()) bodyPreviews(rows) else excerpts(query, rows)
                    }.distinctUntilChanged()
                    .collect { send(it) }
            }
        }.buffer(Channel.RENDEZVOUS)

    private suspend fun bodyPreviews(rows: List<SearchMatch>): Map<String, List<SearchExcerpt>> {
        val ids = rows.map(SearchMatch::entryId).distinct()
        val parameters = ids.joinToString(",") { "?" }
        return readCursor(
            "SELECT id, substr(body, 1, 160), length(body) > 160 FROM entry WHERE id IN ($parameters)",
            ids,
        ) { cursor, cancellation ->
            buildMap {
                while (cursor.moveToNext()) {
                    cancellation.throwIfCanceled()
                    val text = cursor.getString(1)
                    if (text.isNotBlank()) {
                        put(
                            cursor.getString(0),
                            listOf(SearchExcerpt(SearchExcerptSource.Body, text, emptyList(), false, cursor.getInt(2) != 0)),
                        )
                    }
                }
            }
        }
    }

    suspend fun excerpts(
        query: String,
        visibleRows: List<SearchMatch>,
    ): Map<String, List<SearchExcerpt>> =
        inVault {
            require(visibleRows.size <= 32)
            if (visibleRows.isEmpty() || query.length > 1024) return@inVault emptyMap()
            val match = literalMatch(query) ?: return@inVault emptyMap()
            val ids = visibleRows.map(SearchMatch::entryId).distinct()
            val sql = EXCERPT_ROWS.replace("%IDS%", ids.joinToString(",") { "?" })
            readCursor(sql, listOf(match) + ids) { cursor, cancellation ->
                buildMap<String, List<SearchExcerpt>> {
                    var entryId: String? = null
                    var offsets = ""
                    val segments = mutableListOf<SearchSegment>()

                    fun flush() {
                        val excerpts = searchExcerpts(offsets, segments)
                        if (entryId != null && excerpts.isNotEmpty()) put(checkNotNull(entryId), excerpts)
                        segments.clear()
                    }
                    while (cursor.moveToNext()) {
                        cancellation.throwIfCanceled()
                        val id = cursor.getString(0)
                        if (entryId != id) {
                            flush()
                            entryId = id
                            offsets = cursor.getString(5)
                        }
                        val source =
                            when (cursor.getInt(1)) {
                                0 -> SearchExcerptSource.Body
                                1 -> SearchExcerptSource.Person(cursor.getString(2))
                                2 -> SearchExcerptSource.Tag(cursor.getString(2))
                                3 -> SearchExcerptSource.Recording(cursor.getString(2))
                                else -> error("Unknown search source")
                            }
                        segments += SearchSegment(source, cursor.getString(3), cursor.getInt(4))
                    }
                    flush()
                }
            }
        }

    private suspend fun read(statement: SearchStatement): SearchResult =
        readCursor(statement.sql, statement.values) { cursor, cancellation ->
            val hasRow = cursor.moveToFirst()
            val hasEntries = !hasRow || cursor.getInt(6) != 0
            val matches =
                if (!hasRow) {
                    emptyList()
                } else {
                    buildList {
                        var lastDayText: String? = null
                        var lastDay: LocalDate? = null
                        do {
                            cancellation.throwIfCanceled()
                            if (!cursor.isNull(0)) {
                                val dayText = cursor.getString(1)
                                val day =
                                    if (dayText == lastDayText) {
                                        checkNotNull(lastDay)
                                    } else {
                                        LocalDate.parse(dayText).also {
                                            lastDayText = dayText
                                            lastDay = it
                                        }
                                    }
                                add(
                                    SearchMatch(
                                        cursor.getString(0),
                                        day,
                                        cursor.getLong(2),
                                        cursor.getInt(3),
                                        cursor.getInt(4),
                                        if (cursor.isNull(5)) null else cursor.getInt(5),
                                    ),
                                )
                            }
                        } while (cursor.moveToNext())
                    }
                }
            when {
                statement.error != null -> SearchResult.InvalidQuery(statement.error, hasEntries)
                statement.activeCount == 0 -> SearchResult.Unfiltered(matches)
                else -> SearchResult.Filtered(matches, hasEntries, statement.activeCount)
            }
        }

    private suspend fun <T> readCursor(
        sql: String,
        values: List<Any>,
        decode: (Cursor, CancellationSignal) -> T,
    ): T =
        suspendCancellableCoroutine { continuation ->
            val cancellation = CancellationSignal()
            continuation.invokeOnCancellation { cancellation.cancel() }
            database.queryExecutor.execute {
                if (!continuation.isActive) return@execute
                continuation.resumeWith(
                    runCatching {
                        checkOpen()
                        val query = SimpleSQLiteQuery(sql, values.toTypedArray())
                        database.query(query, cancellation).use { decode(it, cancellation) }.also { checkOpen() }
                    },
                )
            }
        }

    private suspend fun <T> inVault(block: suspend () -> T): T =
        coroutineScope {
            checkOpen()
            val close = lifetime.invokeOnCompletion { cancel() }
            try {
                block().also { checkOpen() }
            } catch (error: Exception) {
                checkOpen()
                throw error
            } finally {
                close.dispose()
            }
        }

    private fun checkOpen() {
        if (!vault.isOpen) throw CancellationException("Vault session is closed")
    }

    private companion object {
        val ALL_SEARCH_TABLES =
            arrayOf(
                "entry",
                "mention",
                "entry_tag",
                "entry_media",
                "media",
                "search_map",
                "person",
                "tag",
                "transcript",
            )

        fun observedTables(request: SearchRequest): Array<String> {
            if (request.query.isNotBlank()) return ALL_SEARCH_TABLES
            val tables = ArrayList<String>(4)
            tables.add("entry")
            if (request.filters.personIds.isNotEmpty()) tables.add("mention")
            if (request.filters.tagIds.isNotEmpty()) tables.add("entry_tag")
            if (request.filters.media.isNotEmpty()) {
                tables.add("entry_media")
                if (SearchMedia.ANY_ATTACHMENT !in request.filters.media) tables.add("media")
            }
            return tables.toTypedArray()
        }
    }
}
