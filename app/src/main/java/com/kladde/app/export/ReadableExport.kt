package com.kladde.app.export

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.util.HexFormat
import java.util.UUID
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class ExportDates(
    val first: LocalDate,
    val last: LocalDate,
) {
    init {
        require(first <= last) { "Start date must be on or before end date." }
    }

    operator fun contains(day: LocalDate): Boolean = day in first..last
}

internal data class ExportSelection(
    val dates: ExportDates,
    val moods: Boolean = true,
    val attachments: Boolean = false,
    val relatedPrivateNotes: Boolean = false,
)

internal data class ExportParent(
    val id: String,
    val day: LocalDate,
)

internal data class ReadableEntry(
    val id: String,
    val day: LocalDate,
    val occurredMs: Long,
    val zoneId: String,
    val body: String,
    val mood: Int? = null,
    val parent: ExportParent? = null,
    val people: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val manualPlaceLabel: String? = null,
    val media: List<ExportMediaRef> = emptyList(),
)

internal data class ReadableNote(
    val personId: String,
    val personLabel: String,
    val body: String,
)

internal data class ExportMediaRef(
    val id: UUID,
    val kind: String,
    val mime: String,
) {
    val archivePath: String get() =
        "media/$id" +
            when (mime.lowercase()) {
                "image/jpeg" -> ".jpg"
                "image/png" -> ".png"
                "image/webp" -> ".webp"
                "image/heic", "image/heif" -> ".heic"
                "audio/ogg" -> ".ogg"
                "audio/wav" -> ".wav"
                "audio/mp4", "audio/m4a" -> ".m4a"
                else -> ".bin"
            }
}

internal data class ReadableAttachment(
    val ref: ExportMediaRef,
    val linkedDay: LocalDate,
    val byteCount: Long,
    val open: suspend () -> InputStream,
)

/**
 * Visits bounded, repeatable rows from the active vault. SQL adapters visit one read transaction
 * per projection; the scope stamps forbid writing or completing a different logical snapshot.
 */
internal interface ReadableExportSnapshot {
    suspend fun <T> readScope(read: suspend () -> T): T = read()

    suspend fun visitEntries(
        dates: ExportDates,
        visit: suspend (ReadableEntry) -> Unit,
    )

    suspend fun visitAttachments(
        dates: ExportDates,
        visit: suspend (ReadableAttachment) -> Unit,
    )

    suspend fun isSelectedAttachment(
        ref: ExportMediaRef,
        dates: ExportDates,
    ): Boolean

    suspend fun visitNotes(
        dates: ExportDates,
        visit: suspend (ReadableNote) -> Unit,
    )

    suspend fun isMentioned(
        personId: String,
        dates: ExportDates,
    ): Boolean

    suspend fun checkAvailable() {
        currentCoroutineContext().ensureActive()
    }
}

internal data class ExportPreview(
    val selection: ExportSelection,
    val entryCount: Int,
    val attachmentCount: Int,
    val attachmentBytes: Long,
    val privateNoteCount: Int,
)

internal data class ExportScopeStamp(
    val entries: String,
    val notes: String,
    val attachments: String,
)

internal data class ExportApproval(
    val preview: ExportPreview,
    val scope: ExportScopeStamp,
)

internal sealed interface ReadableExportResult {
    data object Empty : ReadableExportResult

    data object Cancelled : ReadableExportResult

    data object SelectionChanged : ReadableExportResult

    data class Written(
        val entries: Int,
    ) : ReadableExportResult
}

internal class PreparedReadableExport private constructor(
    private val snapshot: ReadableExportSnapshot,
    val approval: ExportApproval,
) {
    val preview get() = approval.preview
    private val selection get() = preview.selection

    suspend fun writeConfirmed(openDestination: () -> OutputStream?): ReadableExportResult {
        if (preview.entryCount == 0) return ReadableExportResult.Empty
        ExportOutput(openDestination).use { output ->
            val skipped =
                snapshot.readScope {
                    snapshot.checkAvailable()
                    if (prepare(snapshot, selection).approval != approval) return@readScope ReadableExportResult.SelectionChanged
                    val zip = output.open() ?: return@readScope ReadableExportResult.Cancelled
                    zip.writeTextMembers()
                    null
                }
            if (skipped != null) return skipped
            if (selection.attachments) checkNotNull(output.zip).writeAttachments()
        }
        snapshot.checkAvailable()
        return ReadableExportResult.Written(preview.entryCount)
    }

    private suspend fun ZipOutputStream.writeTextMembers() {
        val heading = "Kladde Journal Export (${selection.dates.first} to ${selection.dates.last})"
        textMember("README.txt") {
            line(
                "Kladde readable export (${selection.dates.first} to ${selection.dates.last}). This archive is plaintext and CANNOT restore a vault.",
            )
        }
        textMember("journal.md") {
            line("# $heading")
            line()
            line("> Readable export only. This file cannot be used to restore Kladde.")
            line()
            var previousDay: LocalDate? = null
            writeRows { e, _ ->
                if (e.localDay != previousDay?.toString()) {
                    previousDay = LocalDate.parse(e.localDay)
                    line("## ${e.localDay}")
                    line()
                }
                e.mood?.let { line("*Mood:* $it/5") }
                e.parentIdInRange?.let { line("*Reply to:* `$it`") }
                e.place?.let { line("*Place:* ${it.label}") }
                if (e.mentions.isNotEmpty()) line("*People:* ${e.mentions.joinToString(", ")}")
                if (e.tags.isNotEmpty()) line("*Tags:* ${e.tags.joinToString(" ")}")
                if (e.body.isNotBlank()) line(e.body)
                for (media in e.media) {
                    if (media.kind == "image") {
                        line("![attachment](${media.archivePath})")
                    } else {
                        line("[audio attachment](${media.archivePath})")
                    }
                }
                line()
            }
        }
        textMember("entries.json") {
            line("[")
            var first = true
            writeRows { _, encoded ->
                if (!first) line(",")
                append(encoded)
                first = false
            }
            line()
            line("]")
        }
        if (selection.relatedPrivateNotes) writeNotes()
    }

    private suspend fun writeRows(write: (ExportedEntry, String) -> Unit) {
        val fingerprint = ScopeDigest()
        var count = 0
        snapshot.projectEntries(selection) { row ->
            val encoded = exportJson.encodeToString(row)
            fingerprint.add(encoded)
            write(row, encoded)
            count = Math.incrementExact(count)
        }
        if (count != preview.entryCount || fingerprint.finish() != approval.scope.entries) {
            throw IOException("The requested export entries changed.")
        }
    }

    private suspend fun ZipOutputStream.writeNotes() {
        if (preview.privateNoteCount == 0) return
        textMember("private_notes.md") {
            line("# Private Notes")
            line()
            val fingerprint = ScopeDigest()
            var count = 0
            snapshot.selectedNotes(selection) { note ->
                fingerprint.note(note)
                line("- **${note.personLabel}:** ${note.body}")
                count = Math.incrementExact(count)
            }
            if (count != preview.privateNoteCount || fingerprint.finish() != approval.scope.notes) {
                throw IOException("The requested private notes changed.")
            }
        }
    }

    private suspend fun ZipOutputStream.writeAttachments() {
        val fingerprint = ScopeDigest()
        val buffer = ByteArray(32 * 1024)
        var count = 0
        var bytes = 0L
        snapshot.selectedAttachments(selection) { media ->
            fingerprint.attachment(media)
            val precompressed = !media.ref.mime.equals("audio/wav", ignoreCase = true)
            setLevel(if (precompressed) Deflater.NO_COMPRESSION else Deflater.DEFAULT_COMPRESSION)
            media.open().use { input ->
                putNextEntry(archiveMember(media.ref.archivePath))
                var remaining = media.byteCount
                while (remaining > 0) {
                    snapshot.checkAvailable()
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
                    if (n <= 0) throw IOException("Export attachment ended before the expected size.")
                    write(buffer, 0, n)
                    remaining -= n
                }
                if (input.read() != -1) throw IOException("Export attachment exceeded the expected size.")
                closeEntry()
            }
            count = Math.incrementExact(count)
            bytes = Math.addExact(bytes, media.byteCount)
        }
        setLevel(Deflater.DEFAULT_COMPRESSION)
        if (count != preview.attachmentCount || bytes != preview.attachmentBytes ||
            fingerprint.finish() != approval.scope.attachments
        ) {
            throw IOException("The requested attachments changed.")
        }
    }

    companion object {
        fun fromApproval(
            snapshot: ReadableExportSnapshot,
            approval: ExportApproval,
        ) = PreparedReadableExport(snapshot, approval)

        suspend fun prepare(
            snapshot: ReadableExportSnapshot,
            selection: ExportSelection,
        ): PreparedReadableExport {
            val entriesStamp = ScopeDigest()
            val attachmentsStamp = ScopeDigest()
            val notesStamp = ScopeDigest()
            var entries = 0
            var attachments = 0
            var bytes = 0L
            var notes = 0
            snapshot.projectEntries(selection) { row ->
                entriesStamp.add(exportJson.encodeToString(row))
                entries = Math.incrementExact(entries)
            }
            if (entries > 0 && selection.attachments) {
                snapshot.selectedAttachments(selection) { media ->
                    attachmentsStamp.attachment(media)
                    attachments = Math.incrementExact(attachments)
                    bytes = Math.addExact(bytes, media.byteCount)
                }
            }
            if (entries > 0 && selection.relatedPrivateNotes) {
                snapshot.selectedNotes(selection) { note ->
                    notesStamp.note(note)
                    notes = Math.incrementExact(notes)
                }
            }
            val preview = ExportPreview(selection, entries, attachments, bytes, notes)
            val scope = ExportScopeStamp(entriesStamp.finish(), notesStamp.finish(), attachmentsStamp.finish())
            return PreparedReadableExport(snapshot, ExportApproval(preview, scope))
        }
    }
}

private class ExportOutput(
    private val destination: () -> OutputStream?,
) : Closeable {
    var zip: ZipOutputStream? = null
        private set

    fun open(): ZipOutputStream? =
        destination()?.let {
            ZipOutputStream(BufferedOutputStream(it, 64 * 1024)).also { stream -> zip = stream }
        }

    override fun close() {
        zip?.close()
    }
}

private val exportJson = Json { encodeDefaults = true }
private val entryOrder = compareBy(ReadableEntry::day, ReadableEntry::occurredMs, ReadableEntry::id)

private suspend fun ReadableExportSnapshot.projectEntries(
    selection: ExportSelection,
    visit: suspend (ExportedEntry) -> Unit,
) {
    var previous: ReadableEntry? = null
    visitEntries(selection.dates) { entry ->
        checkAvailable()
        if (entry.day !in selection.dates) return@visitEntries
        if (previous?.let { entryOrder.compare(it, entry) >= 0 } == true) {
            throw IOException("Export rows are not in stable order.")
        }
        previous = entry
        visit(
            ExportedEntry(
                entry.id,
                entry.day.toString(),
                entry.occurredMs,
                entry.zoneId,
                entry.body,
                entry.mood.takeIf { selection.moods },
                entry.parent?.takeIf { it.day in selection.dates }?.id,
                entry.people,
                entry.tags,
                entry.manualPlaceLabel?.let { ExportedPlace(it) },
                if (selection.attachments) {
                    entry.media.map {
                        if (!isSelectedAttachment(it, selection.dates)) {
                            throw IOException("A requested attachment is no longer available.")
                        }
                        ExportedMediaRef(it.id.toString(), it.kind, it.mime, it.archivePath)
                    }
                } else {
                    emptyList()
                },
            ),
        )
    }
}

private suspend fun ReadableExportSnapshot.selectedAttachments(
    selection: ExportSelection,
    visit: suspend (ReadableAttachment) -> Unit,
) {
    var previous: String? = null
    visitAttachments(selection.dates) { media ->
        checkAvailable()
        if (media.linkedDay !in selection.dates) return@visitAttachments
        val path = media.ref.archivePath
        if (previous?.let { path <= it } == true || media.byteCount < 0 ||
            !isSelectedAttachment(media.ref, selection.dates)
        ) {
            throw IOException("Export attachment metadata is invalid or out of order.")
        }
        previous = path
        visit(media)
    }
}

private suspend fun ReadableExportSnapshot.selectedNotes(
    selection: ExportSelection,
    visit: suspend (ReadableNote) -> Unit,
) {
    visitNotes(selection.dates) { note ->
        checkAvailable()
        if (isMentioned(note.personId, selection.dates)) visit(note)
    }
}

private class ScopeDigest {
    private val digest = MessageDigest.getInstance("SHA-256")
    private val length = ByteBuffer.allocate(Int.SIZE_BYTES)

    fun add(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        length.clear()
        length.putInt(bytes.size)
        digest.update(length.array())
        digest.update(bytes)
    }

    fun note(note: ReadableNote) {
        add(note.personId)
        add(note.personLabel)
        add(note.body)
    }

    fun attachment(media: ReadableAttachment) {
        add(media.ref.archivePath)
        add(media.ref.kind)
        add(media.ref.mime)
        add(media.byteCount.toString())
    }

    fun finish(): String = HexFormat.of().formatHex(digest.digest())
}

private inline fun ZipOutputStream.textMember(
    name: String,
    write: java.io.Writer.() -> Unit,
) {
    putNextEntry(archiveMember(name))
    val writer = writer(Charsets.UTF_8).buffered()
    write(writer)
    writer.flush()
    closeEntry()
}

private fun archiveMember(name: String) = ZipEntry(name).apply { time = 0L }

private fun java.io.Writer.line(text: String = "") {
    append(text)
    append('\n')
}

@Serializable
private data class ExportedPlace(
    val label: String,
    val source: String = "manual",
)

@Serializable
private data class ExportedMediaRef(
    val id: String,
    val kind: String,
    val mime: String,
    val archivePath: String,
)

@Serializable
private data class ExportedEntry(
    val id: String,
    val localDay: String,
    val occurredMs: Long,
    val zoneId: String,
    val body: String,
    val mood: Int?,
    val parentIdInRange: String?,
    val mentions: List<String>,
    val tags: List<String>,
    val place: ExportedPlace?,
    val media: List<ExportedMediaRef>,
)
