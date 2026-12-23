package com.kladde.app.export

import androidx.room.PooledConnection
import androidx.room.Transactor
import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteStatement
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.media.MediaReadResult
import com.kladde.app.media.MediaSnapshot
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal class VaultExportApproval internal constructor(
    internal val session: VaultSession,
    internal val scope: ExportApproval,
) {
    val preview get() = scope.preview
    private val consumed = AtomicBoolean()

    internal fun claim(): Boolean = consumed.compareAndSet(false, true)
}

internal sealed interface ConfirmedExport {
    data class Written(
        val entries: Int,
    ) : ConfirmedExport

    data object Empty : ConfirmedExport

    data object SelectionChanged : ConfirmedExport
}

internal class RoomReadableExport(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
) {
    suspend fun preview(selection: ExportSelection): VaultExportApproval {
        val source = RoomExportProjection(database, vault, selection)
        return whileOpen {
            val prepared = source.readScope { PreparedReadableExport.prepare(source, selection) }
            VaultExportApproval(vault, prepared.approval)
        }
    }

    suspend fun confirm(
        approval: VaultExportApproval,
        openDestination: () -> OutputStream,
    ): ConfirmedExport {
        if (approval.session !== vault || !vault.isOpen || !approval.claim()) return ConfirmedExport.SelectionChanged
        if (approval.preview.entryCount == 0) return ConfirmedExport.Empty
        val selection = approval.preview.selection
        val write: suspend (Map<UUID, PinnedExportMedia>) -> ConfirmedExport = { pinned ->
            val source = RoomExportProjection(database, vault, selection, pinned)
            val plannedExport = PreparedReadableExport.fromApproval(source, approval.scope)
            when (val result = plannedExport.writeConfirmed(openDestination)) {
                is ReadableExportResult.Written -> {
                    ConfirmedExport.Written(result.entries)
                }

                ReadableExportResult.Empty -> {
                    ConfirmedExport.Empty
                }

                ReadableExportResult.Cancelled, ReadableExportResult.SelectionChanged -> {
                    ConfirmedExport.SelectionChanged
                }
            }
        }
        return whileOpen {
            if (!selection.attachments) {
                write(emptyMap())
            } else {
                database.media.withPinnedSnapshot(
                    capture = {
                        val planned = RoomExportProjection(database, vault, selection)
                        val chosen =
                            buildMap {
                                planned.visitAttachments(selection.dates) { put(it.ref.id, it.pinnedMetadata) }
                            }
                        MediaSnapshot(chosen, chosen.keys.mapTo(mutableSetOf(), UUID::toString))
                    },
                    consume = { pinned -> write(pinned.data) },
                )
            }
        }
    }

    private suspend fun <T> whileOpen(action: suspend () -> T): T =
        try {
            action()
        } catch (error: IllegalStateException) {
            if (vault.isOpen) throw error
            throw CancellationException("Vault session is closed")
        }
}

private class RoomExportProjection(
    private val database: KladdeDatabase,
    private val vault: VaultSession,
    private val selection: ExportSelection,
    private val pinnedMedia: Map<UUID, PinnedExportMedia> = emptyMap(),
) : ReadableExportSnapshot {
    private var scopeConnection: PooledConnection? = null
    private var scopeMentionedPeople: Set<String>? = null
    private var scopeSelectedAttachments: Set<ExportMediaRef>? = null

    override suspend fun <T> readScope(read: suspend () -> T): T =
        readTransaction {
            scopeConnection = this
            scopeMentionedPeople = null
            scopeSelectedAttachments = null
            try {
                read()
            } finally {
                scopeConnection = null
                scopeMentionedPeople = null
                scopeSelectedAttachments = null
            }
        }

    override suspend fun checkAvailable() {
        currentCoroutineContext().ensureActive()
        if (!vault.isOpen) throw CancellationException("Vault session is closed")
    }

    override suspend fun visitEntries(
        dates: ExportDates,
        visit: suspend (ReadableEntry) -> Unit,
    ) = readTransaction {
        var after = EntryCursor("", Long.MIN_VALUE, "")
        while (true) {
            val page =
                usePrepared(ExportProjectionSql.ENTRIES) { stmt ->
                    stmt.bindDates(dates)
                    stmt.bindText(3, after.day)
                    stmt.bindLong(4, after.instant)
                    stmt.bindText(5, after.id)
                    stmt.page {
                        val parent = textOrNull(6)?.let { ExportParent(it, LocalDate.parse(getText(7))) }
                        ReadableEntry(
                            id = getText(0),
                            day = LocalDate.parse(getText(1)),
                            occurredMs = getLong(2),
                            zoneId = getText(3),
                            body = getText(4),
                            mood = if (isNull(5)) null else getLong(5).toInt(),
                            parent = parent,
                            manualPlaceLabel = textOrNull(8),
                        )
                    }
                }
            if (page.isEmpty()) break
            checkAvailable()
            val ids = page.map(ReadableEntry::id)
            val people =
                entryLabels(ExportProjectionSql.people(ids.size), ids) {
                    val handle = "@${getText(1)}"
                    textOrNull(2)?.takeIf(String::isNotBlank)?.let { "$it ($handle)" } ?: handle
                }
            val tags =
                entryLabels(ExportProjectionSql.tags(ids.size), ids) {
                    val name = "#${getText(1)}"
                    textOrNull(2)?.takeIf(String::isNotBlank)?.let { "$it $name" } ?: name
                }
            val media =
                if (selection.attachments) {
                    entryLabels(ExportProjectionSql.media(ids.size), ids) {
                        ExportMediaRef(UUID.fromString(getText(1)), getText(2), getText(3))
                    }
                } else {
                    emptyMap()
                }
            for (entry in page) {
                checkAvailable()
                visit(
                    entry.copy(
                        people = people[entry.id].orEmpty(),
                        tags = tags[entry.id].orEmpty(),
                        media = media[entry.id].orEmpty(),
                    ),
                )
            }
            val last = page.last()
            after = EntryCursor(last.day.toString(), last.occurredMs, last.id)
        }
    }

    override suspend fun visitNotes(
        dates: ExportDates,
        visit: suspend (ReadableNote) -> Unit,
    ) = readTransaction {
        var after = ""
        while (true) {
            val page =
                usePrepared(ExportProjectionSql.NOTES) { stmt ->
                    stmt.bindDates(dates)
                    stmt.bindText(3, after)
                    stmt.page {
                        val person = getText(1)
                        val handle = "@${getText(2)}"
                        val label = textOrNull(3)?.takeIf(String::isNotBlank) ?: handle
                        getText(0) to ReadableNote(person, label, getText(4))
                    }
                }
            if (page.isEmpty()) break
            for ((_, note) in page) {
                checkAvailable()
                visit(note)
            }
            after = page.last().first
        }
    }

    override suspend fun isMentioned(
        personId: String,
        dates: ExportDates,
    ): Boolean {
        val connection = scopeConnection
        if (connection != null && dates == selection.dates) {
            val cached =
                scopeMentionedPeople ?: connection
                    .usePrepared(ExportProjectionSql.MENTIONED_PEOPLE) { stmt ->
                        stmt.bindDates(dates)
                        buildSet { while (stmt.step()) add(stmt.getText(0)) }
                    }.also { scopeMentionedPeople = it }
            return personId in cached
        }
        return database.useReaderConnection { conn ->
            conn.usePrepared(ExportProjectionSql.IS_MENTIONED) { stmt ->
                stmt.bindDates(dates)
                stmt.bindText(3, personId)
                stmt.step()
            }
        }
    }

    override suspend fun visitAttachments(
        dates: ExportDates,
        visit: suspend (ReadableAttachment) -> Unit,
    ) {
        var after = ""
        while (true) {
            checkAvailable()
            val page =
                database.useReaderConnection { connection ->
                    connection.usePrepared(ExportProjectionSql.ATTACHMENTS) { stmt ->
                        stmt.bindDates(dates)
                        stmt.bindText(3, after)
                        stmt.page {
                            val id = getText(0)
                            val ref = ExportMediaRef(UUID.fromString(id), getText(1), getText(2))
                            val bytes = getLong(3)
                            val linkedDay = LocalDate.parse(getText(4))
                            ReadableAttachment(ref, linkedDay, bytes) {
                                checkAvailable()
                                if (pinnedMedia[ref.id] != PinnedExportMedia(ref, linkedDay, bytes)) {
                                    throw IOException("An export attachment is not pinned or changed.")
                                }
                                when (val result = database.media.openMedia(id)) {
                                    is MediaReadResult.Unavailable -> {
                                        throw IOException("An export attachment is unavailable.")
                                    }

                                    is MediaReadResult.Ready -> {
                                        if (result.byteCount != bytes) {
                                            result.stream.close()
                                            throw IOException("An export attachment changed.")
                                        }
                                        result.stream
                                    }
                                }
                            }
                        }
                    }
                }
            if (page.isEmpty()) break
            page.forEach { visit(it) }
            after =
                page
                    .last()
                    .ref.id
                    .toString()
        }
    }

    override suspend fun isSelectedAttachment(
        ref: ExportMediaRef,
        dates: ExportDates,
    ): Boolean {
        val connection = scopeConnection
        if (connection != null && dates == selection.dates) {
            val cached =
                scopeSelectedAttachments ?: connection
                    .usePrepared(ExportProjectionSql.SELECTED_ATTACHMENTS) { stmt ->
                        stmt.bindDates(dates)
                        buildSet {
                            while (stmt.step()) add(ExportMediaRef(UUID.fromString(stmt.getText(0)), stmt.getText(1), stmt.getText(2)))
                        }
                    }.also { scopeSelectedAttachments = it }
            return ref in cached
        }
        return database.useReaderConnection { conn ->
            conn.usePrepared(ExportProjectionSql.IS_ATTACHMENT) { stmt ->
                stmt.bindDates(dates)
                stmt.bindText(3, ref.id.toString())
                stmt.bindText(4, ref.kind)
                stmt.bindText(5, ref.mime)
                stmt.step()
            }
        }
    }

    private suspend fun <T> readTransaction(read: suspend PooledConnection.() -> T): T {
        checkAvailable()
        scopeConnection?.let { return read(it) }
        return database.useReaderConnection { connection ->
            connection.withTransaction(Transactor.SQLiteTransactionType.DEFERRED) { read(this) }
        }
    }

    private suspend fun <T> PooledConnection.entryLabels(
        query: String,
        ids: List<String>,
        label: SQLiteStatement.() -> T,
    ): Map<String, List<T>> =
        usePrepared(query) { stmt ->
            ids.forEachIndexed { index, id -> stmt.bindText(index + 1, id) }
            buildMap<String, MutableList<T>> {
                while (stmt.step()) {
                    getOrPut(stmt.getText(0)) { mutableListOf() }.add(stmt.label())
                }
            }
        }
}

private data class PinnedExportMedia(
    val ref: ExportMediaRef,
    val linkedDay: LocalDate,
    val bytes: Long,
)

private val ReadableAttachment.pinnedMetadata get() = PinnedExportMedia(ref, linkedDay, byteCount)

private data class EntryCursor(
    val day: String,
    val instant: Long,
    val id: String,
)

private fun SQLiteStatement.bindDates(dates: ExportDates) {
    bindText(1, dates.first.toString())
    bindText(2, dates.last.toString())
}

private inline fun <T> SQLiteStatement.page(row: SQLiteStatement.() -> T): List<T> =
    buildList {
        while (step()) add(row())
    }

private fun SQLiteStatement.textOrNull(index: Int): String? = if (isNull(index)) null else getText(index)
