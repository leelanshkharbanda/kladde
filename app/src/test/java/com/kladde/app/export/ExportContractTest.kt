package com.kladde.app.export

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipInputStream

class ExportContractTest {
    private val oct21 = LocalDate.parse("2026-10-21")
    private val oneDay = ExportDates(oct21, oct21)
    private val before = oct21.minusDays(1)

    @Test
    fun onlySavedLocalDaysAndInRangeRelationshipsAppearByDefault() =
        runBlocking<Unit> {
            val fixture =
                Fixture(
                    entries =
                        listOf(
                            row("hidden-parent-id", before, body = "HIDDEN_PARENT_BODY"),
                            row("reply", oct21, body = "Chai 😀", parent = ExportParent("hidden-parent-id", before)),
                            row("followup", oct21, body = "See you", parent = ExportParent("reply", oct21), instant = 2),
                        ),
                    notes = listOf(ReadableNote("iris", "Iris", "PRIVATE_NOTE_SENTINEL")),
                )
            val prepared = PreparedReadableExport.prepare(fixture, ExportSelection(oneDay, moods = false))
            val (result, contents) = archive(prepared)
            assertEquals(ExportPreview(ExportSelection(oneDay, moods = false), 2, 0, 0, 0), prepared.preview)
            assertEquals(ReadableExportResult.Written(2), result)
            assertEquals(setOf("README.txt", "journal.md", "entries.json"), contents.keys)
            val text = contents.values.joinToString("\n") { it.toString(Charsets.UTF_8) }
            assertTrue(text.contains("Chai 😀"))
            assertTrue(contents.getValue("README.txt").toString(Charsets.UTF_8).contains("CANNOT restore"))
            assertTrue(contents.getValue("journal.md").toString(Charsets.UTF_8).contains("*Reply to:* `reply`"))
            for (hidden in listOf("hidden-parent-id", "HIDDEN_PARENT_BODY", "PRIVATE_NOTE_SENTINEL", "*Mood:*")) {
                assertFalse(hidden, text.contains(hidden))
            }
            val items = Json.parseToJsonElement(contents.getValue("entries.json").toString(Charsets.UTF_8)).jsonArray
            assertEquals(JsonNull, items[0].jsonObject["parentIdInRange"])
            assertEquals(
                "reply",
                items[1]
                    .jsonObject
                    .getValue("parentIdInRange")
                    .jsonPrimitive.content,
            )
            assertEquals(0, fixture.noteReads)
            assertEquals(0, fixture.attachmentReads)
        }

    @Test
    fun explicitOptionsOnlyReadRelatedNotesAndStableSelectedMedia() =
        runBlocking<Unit> {
            val photo = media(1, "image", "image/png")
            val other = media(2, "audio", "audio/ogg")
            var skippedOpens = 0
            val fixture =
                Fixture(
                    entries =
                        listOf(
                            row("a", oct21, "one", media = listOf(photo), place = "Manual label"),
                            row("b", oct21, "two", media = listOf(photo), instant = 2),
                        ),
                    notes =
                        listOf(
                            ReadableNote("iris", "Iris", "RELATED_NOTE"),
                            ReadableNote("west", "West", "UNRELATED_NOTE"),
                        ),
                    attachments =
                        listOf(
                            ReadableAttachment(photo, oct21, 4) { ByteArrayInputStream(byteArrayOf(4, 3, 2, 1)) },
                            ReadableAttachment(other, before, 11) {
                                skippedOpens++
                                error("outside range")
                            },
                        ),
                    mentioned = setOf("iris"),
                )
            val selection = ExportSelection(oneDay, attachments = true, relatedPrivateNotes = true)
            val prepared = PreparedReadableExport.prepare(fixture, selection)
            assertEquals(ExportPreview(selection, 2, 1, 4, 1), prepared.preview)
            val (result, contents) = archive(prepared)
            assertEquals(ReadableExportResult.Written(2), result)
            assertEquals(0, skippedOpens)
            assertEquals(listOf<Byte>(4, 3, 2, 1), contents.getValue(photo.archivePath).toList())
            assertFalse(contents.containsKey(other.archivePath))
            assertEquals("# Private Notes\n\n- **Iris:** RELATED_NOTE\n", contents.getValue("private_notes.md").toString(Charsets.UTF_8))
            assertTrue(
                contents.getValue("journal.md").toString(Charsets.UTF_8).let {
                    it.contains("*Mood:* 4/5") && it.contains("*Place:* Manual label") &&
                        it.contains("*People:* @iris") && it.contains("*Tags:* #travel") && it.contains(photo.archivePath)
                },
            )
        }

    @Test
    fun reversedEmptyAndCancelledSelectionsDoNotWriteAnything() =
        runBlocking<Unit> {
            assertThrows(IllegalArgumentException::class.java) { ExportDates(oct21, before) }
            val selection = ExportSelection(oneDay, attachments = true, relatedPrivateNotes = true)
            val empty = Fixture(entries = listOf(row("old", before, "outside")))
            assertEquals(
                ReadableExportResult.Empty,
                PreparedReadableExport.prepare(empty, selection).writeConfirmed {
                    error("Empty exports must not open a destination.")
                },
            )
            assertEquals(0, empty.attachmentReads)
            assertEquals(0, empty.noteReads)

            var openedMedia = false
            val photo = media(1, "image", "image/jpeg")
            val cancelled =
                Fixture(
                    entries = listOf(row("p", oct21, "body", media = listOf(photo))),
                    attachments =
                        listOf(
                            ReadableAttachment(photo, oct21, 1) {
                                openedMedia = true
                                error("Cancellation must not open media.")
                            },
                        ),
                )
            assertEquals(ReadableExportResult.Cancelled, PreparedReadableExport.prepare(cancelled, selection).writeConfirmed { null })
            assertFalse(openedMedia)
        }

    @Test
    fun shortMediaMissingMediaAndBrokenDestinationCannotReportWritten() =
        runBlocking<Unit> {
            val photo = media(2, "image", "image/png")
            val selection = ExportSelection(oneDay, attachments = true)
            val entries = listOf(row("selected", oct21, "story", media = listOf(photo)))
            val short =
                Fixture(
                    entries = entries,
                    attachments = listOf(ReadableAttachment(photo, oct21, 9) { ByteArrayInputStream(byteArrayOf(1, 2)) }),
                )
            expectIOException { archive(PreparedReadableExport.prepare(short, selection)) }
            val missing = Fixture(entries = entries)
            expectIOException { archive(PreparedReadableExport.prepare(missing, selection)) }

            val prepared = PreparedReadableExport.prepare(Fixture(entries), ExportSelection(oneDay))
            val output =
                object : OutputStream() {
                    private var remaining = 97

                    override fun write(b: Int) {
                        if (--remaining < 0) throw IOException("Synthetic destination stopped accepting bytes.")
                    }
                }
            expectIOException { prepared.writeConfirmed { output } }
            expectIOException {
                prepared.writeConfirmed {
                    object : ByteArrayOutputStream() {
                        override fun close(): Unit = throw IOException("Synthetic close failure.")
                    }
                }
            }
        }

    @Test
    fun boundedWriterHandlesMoreTextThanTheFixturesHeapWithoutStagingOneLargeBuffer() =
        runBlocking<Unit> {
            val entries = 28_000
            val text = "😀 fixed synthetic sequence ".repeat(132)
            val snapshot =
                object : ReadableExportSnapshot {
                    override suspend fun visitEntries(
                        dates: ExportDates,
                        visit: suspend (ReadableEntry) -> Unit,
                    ) {
                        repeat(entries) { i -> visit(row("record-$i", oct21, "$i $text", instant = i.toLong())) }
                    }

                    override suspend fun visitAttachments(
                        dates: ExportDates,
                        visit: suspend (ReadableAttachment) -> Unit,
                    ) = error("Not selected.")

                    override suspend fun isSelectedAttachment(
                        ref: ExportMediaRef,
                        dates: ExportDates,
                    ): Boolean = error("Not selected.")

                    override suspend fun visitNotes(
                        dates: ExportDates,
                        visit: suspend (ReadableNote) -> Unit,
                    ) = error("Not selected.")

                    override suspend fun isMentioned(
                        personId: String,
                        dates: ExportDates,
                    ): Boolean = error("Not selected.")
                }
            val prepared = PreparedReadableExport.prepare(snapshot, ExportSelection(oneDay))
            assertEquals(entries, prepared.preview.entryCount)
            assertEquals(ReadableExportResult.Written(entries), prepared.writeConfirmed { OutputStream.nullOutputStream() })
        }

    @Test
    fun editWithTheSameCountInvalidatesTheExactPreviewScope() =
        runBlocking<Unit> {
            val entries = mutableListOf(row("one", oct21, "Approved body"))
            val fixture = Fixture(entries)
            val selection = ExportSelection(oneDay)
            val reviewed = PreparedReadableExport.prepare(fixture, selection)
            entries[0] = entries[0].copy(body = "Changed body")
            val newer = PreparedReadableExport.prepare(fixture, selection)
            assertEquals(reviewed.preview, newer.preview)
            assertFalse(reviewed.approval.scope.entries == newer.approval.scope.entries)
            assertEquals(
                ReadableExportResult.SelectionChanged,
                reviewed.writeConfirmed {
                    error("A changed scope must not open the destination.")
                },
            )
        }

    @Test
    fun concurrentEditAfterOpeningDocumentCannotReplaceTheApprovedBody() =
        runBlocking<Unit> {
            val entries = mutableListOf(row("one", oct21, "Approved story"))
            val fixture = Fixture(entries)
            val prepared = PreparedReadableExport.prepare(fixture, ExportSelection(oneDay))
            val output = ByteArrayOutputStream()
            assertEquals(
                ReadableExportResult.Written(1),
                prepared.writeConfirmed {
                    entries[0] = entries[0].copy(body = "Unapproved edit")
                    output
                },
            )
            val archive = contents(output)
            for (member in listOf("journal.md", "entries.json")) {
                val text = archive.getValue(member).toString(Charsets.UTF_8)
                assertTrue(text.contains("Approved story"))
                assertFalse(text.contains("Unapproved edit"))
            }
        }

    @Test
    fun closingTheVaultAfterPreviewDoesNotOpenThePlaintextDestination() =
        runBlocking<Unit> {
            val fixture = Fixture(entries = listOf(row("one", oct21, "Scoped body")))
            val reviewed = PreparedReadableExport.prepare(fixture, ExportSelection(oneDay))
            fixture.vaultAvailable = false
            var opened = false
            try {
                reviewed.writeConfirmed {
                    opened = true
                    ByteArrayOutputStream()
                }
                throw AssertionError("Expected cancellation after the vault closed.")
            } catch (_: CancellationException) {
                assertFalse(opened)
            }
        }

    @Test
    fun multiDayInclusiveRangePreservesStableOrderAndOmitsEmptyPrivateNotesFile() =
        runBlocking<Unit> {
            val oct20 = oct21.minusDays(1)
            val oct22 = oct21.plusDays(1)
            val oct23 = oct21.plusDays(2)
            val range = ExportDates(oct20, oct22)
            val fixture =
                Fixture(
                    entries =
                        listOf(
                            row("before", oct20.minusDays(1), "EXCLUDED_BEFORE"),
                            row("start-a", oct20, "Start day", instant = 1),
                            row("mid-b", oct21, "Middle day", instant = 2),
                            row("end-c", oct22, "End day", instant = 3),
                            row("after", oct23, "EXCLUDED_AFTER"),
                        ),
                    notes = listOf(ReadableNote("unmentioned", "Other", "UNMENTIONED_NOTE")),
                    mentioned = emptySet(),
                )
            val selection = ExportSelection(range, moods = true, attachments = false, relatedPrivateNotes = true)
            val prepared = PreparedReadableExport.prepare(fixture, selection)
            assertEquals(ExportPreview(selection, 3, 0, 0, 0), prepared.preview)
            val (result, contents) = archive(prepared)
            assertEquals(ReadableExportResult.Written(3), result)
            assertEquals(setOf("README.txt", "journal.md", "entries.json"), contents.keys)
            val items = Json.parseToJsonElement(contents.getValue("entries.json").toString(Charsets.UTF_8)).jsonArray
            assertEquals(
                listOf("start-a", "mid-b", "end-c"),
                items.map {
                    it.jsonObject
                        .getValue("id")
                        .jsonPrimitive.content
                },
            )
            val allText = contents.values.joinToString("\n") { it.toString(Charsets.UTF_8) }
            assertFalse(allText.contains("EXCLUDED_BEFORE"))
            assertFalse(allText.contains("EXCLUDED_AFTER"))
            assertFalse(allText.contains("UNMENTIONED_NOTE"))
        }

    @Test
    fun oversizedAndVanishedAttachmentsFailClosed() =
        runBlocking<Unit> {
            val photo = media(7, "image", "image/jpeg")
            val selection = ExportSelection(oneDay, attachments = true)
            val entries = listOf(row("one", oct21, "story", media = listOf(photo)))
            val oversized =
                Fixture(
                    entries = entries,
                    attachments = listOf(ReadableAttachment(photo, oct21, 2) { ByteArrayInputStream(byteArrayOf(1, 2, 3)) }),
                )
            expectIOException { archive(PreparedReadableExport.prepare(oversized, selection)) }

            var available = true
            val vanished =
                object : ReadableExportSnapshot {
                    override suspend fun visitEntries(
                        dates: ExportDates,
                        visit: suspend (ReadableEntry) -> Unit,
                    ) {
                        entries.forEach { visit(it) }
                    }

                    override suspend fun visitAttachments(
                        dates: ExportDates,
                        visit: suspend (ReadableAttachment) -> Unit,
                    ) {
                        visit(ReadableAttachment(photo, oct21, 2) { ByteArrayInputStream(byteArrayOf(1, 2)) })
                    }

                    override suspend fun isSelectedAttachment(
                        ref: ExportMediaRef,
                        dates: ExportDates,
                    ) = available

                    override suspend fun visitNotes(
                        dates: ExportDates,
                        visit: suspend (ReadableNote) -> Unit,
                    ) = Unit

                    override suspend fun isMentioned(
                        personId: String,
                        dates: ExportDates,
                    ) = false
                }
            val prepared = PreparedReadableExport.prepare(vanished, selection)
            available = false
            expectIOException { archive(prepared) }
        }

    @Test
    fun repeatedExportProducesIdenticalArchivePathsAndBytes() =
        runBlocking<Unit> {
            val photo = media(9, "image", "image/webp")
            val fixture =
                Fixture(
                    entries = listOf(row("entry-1", oct21, "Repeatable 😀", media = listOf(photo))),
                    attachments = listOf(ReadableAttachment(photo, oct21, 3) { ByteArrayInputStream(byteArrayOf(9, 8, 7)) }),
                )
            val selection = ExportSelection(oneDay, moods = true, attachments = true, relatedPrivateNotes = false)
            val first = ByteArrayOutputStream().also { out -> PreparedReadableExport.prepare(fixture, selection).writeConfirmed { out } }
            val second = ByteArrayOutputStream().also { out -> PreparedReadableExport.prepare(fixture, selection).writeConfirmed { out } }
            assertTrue(first.toByteArray().contentEquals(second.toByteArray()))
        }

    private suspend fun expectIOException(run: suspend () -> Unit) {
        try {
            run()
        } catch (_: IOException) {
            return
        }
        throw AssertionError("Expected an export failure.")
    }

    private suspend fun archive(prepared: PreparedReadableExport): Pair<ReadableExportResult, Map<String, ByteArray>> {
        val out = ByteArrayOutputStream()
        val result = prepared.writeConfirmed { out }
        return result to contents(out)
    }

    private fun contents(out: ByteArrayOutputStream) =
        ZipInputStream(ByteArrayInputStream(out.toByteArray()), Charsets.UTF_8).use { zip ->
            buildMap {
                while (true) {
                    val e = zip.nextEntry ?: break
                    check(put(e.name, zip.readBytes()) == null)
                }
            }
        }

    private fun row(
        id: String,
        day: LocalDate,
        body: String,
        parent: ExportParent? = null,
        instant: Long = 1,
        media: List<ExportMediaRef> = emptyList(),
        place: String? = null,
    ) = ReadableEntry(
        id,
        day,
        instant,
        "Asia/Kolkata",
        body,
        4,
        parent,
        listOf("@iris"),
        listOf("#travel"),
        place,
        media,
    )

    private fun media(
        id: Long,
        kind: String,
        mime: String,
    ) = ExportMediaRef(UUID(0, id), kind, mime)

    private class Fixture(
        private val entries: List<ReadableEntry>,
        private val notes: List<ReadableNote> = emptyList(),
        private val attachments: List<ReadableAttachment> = emptyList(),
        private val mentioned: Set<String> = emptySet(),
    ) : ReadableExportSnapshot {
        var noteReads = 0
        var attachmentReads = 0
        var vaultAvailable = true
        private var scopedEntries: List<ReadableEntry>? = null

        override suspend fun <T> readScope(read: suspend () -> T): T {
            val previous = scopedEntries
            if (previous == null) scopedEntries = entries.toList()
            return try {
                read()
            } finally {
                scopedEntries = previous
            }
        }

        override suspend fun checkAvailable() {
            if (!vaultAvailable) throw CancellationException("Synthetic vault closed.")
        }

        override suspend fun visitEntries(
            dates: ExportDates,
            visit: suspend (ReadableEntry) -> Unit,
        ) {
            (scopedEntries ?: entries).forEach { visit(it) }
        }

        override suspend fun visitAttachments(
            dates: ExportDates,
            visit: suspend (ReadableAttachment) -> Unit,
        ) {
            attachmentReads++
            attachments.forEach { visit(it) }
        }

        override suspend fun visitNotes(
            dates: ExportDates,
            visit: suspend (ReadableNote) -> Unit,
        ) {
            noteReads++
            notes.forEach { visit(it) }
        }

        override suspend fun isMentioned(
            personId: String,
            dates: ExportDates,
        ) = personId in mentioned

        override suspend fun isSelectedAttachment(
            ref: ExportMediaRef,
            dates: ExportDates,
        ) = attachments.any { it.ref == ref && it.linkedDay in dates }
    }
}
