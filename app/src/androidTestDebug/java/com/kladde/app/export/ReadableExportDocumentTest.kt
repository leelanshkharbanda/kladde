package com.kladde.app.export

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class ReadableExportDocumentTest {
    @Test fun oneDayWrittenThroughContentResolverContainsOnlyApprovedTextAndVoice() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-synthetic-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session =
                try {
                    VaultSession(UUID.randomUUID().toString(), key)
                } finally {
                    key.fill(0)
                }
            val authority = Uri.parse("content://com.kladde.fixture.export/readable.zip")
            val destination = File(root, "readable.zip")
            val provider = SyntheticDocument(authority, destination)
            try {
                withTimeout(35_000) {
                    val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
                    val parent = uuid()
                    val reply = uuid()
                    val person = uuid()
                    val day = LocalDate.parse("2026-10-21")
                    val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                    db.entryDao().insert(entry(parent, "HIDDEN-PARENT-SENTINEL", day.minusDays(1), at - 86_400_000))
                    db.entryDao().insert(entry(reply, "Fictional reply with @ana and 🦊", day, at).copy(parentId = parent, mood = 4))
                    db.peopleDao().insertPerson(
                        PersonEntity(
                            id = person,
                            handle = "ana",
                            handleKey = "ana",
                            displayName = "Ana",
                            createdMs = at,
                            updatedMs = at,
                        ),
                    )
                    db.peopleDao().insertMentions(listOf(MentionEntity(reply, 21, 25, person)))
                    db.peopleDao().insertNote(PersonNoteEntity(uuid(), person, null, "HIDDEN-NOTE-SENTINEL", at, at))
                    val wav =
                        "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000"
                            .chunked(2)
                            .map { it.toInt(16).toByte() }
                            .toByteArray()
                    val voice = db.media.importAudio(MediaOwner.Entry(reply), wav.inputStream(), 1, "audio/wav")
                    val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
                    val plan = ExportSelection(ExportDates(day, day), moods = true, attachments = true, relatedPrivateNotes = false)
                    val approval = docs.preview(plan)
                    assertEquals(1, approval.preview.entryCount)
                    assertEquals(1, approval.preview.attachmentCount)
                    assertEquals(wav.size.toLong(), approval.preview.attachmentBytes)
                    assertEquals(0, approval.preview.privateNoteCount)
                    val create =
                        ReadableExportDocuments.createDocument.createIntent(
                            app,
                            ReadableExportDocuments.suggestedName(approval.scope),
                        )
                    assertEquals(Intent.ACTION_CREATE_DOCUMENT, create.action)
                    assertEquals("application/zip", create.type)
                    assertEquals(ExportDocumentResult.Cancelled, docs.writeConfirmed(approval, null))
                    assertEquals(0, provider.opens)
                    assertEquals(ExportDocumentResult.Written(1), docs.writeConfirmed(approval, authority))
                    assertEquals(1, provider.opens)
                    val kept = destination.readBytes()
                    ZipFile(destination).use { zip ->
                        val archived = zip.entries().asSequence().toList()
                        assertEquals(4, archived.size)
                        assertArrayEquals(wav, zip.getInputStream(archived.single { it.name.contains(voice.id) }).readBytes())
                        val plaintext =
                            archived
                                .filterNot { it.name.contains(voice.id) }
                                .joinToString("\n") { zip.getInputStream(it).reader(Charsets.UTF_8).readText() }
                        assertTrue(plaintext.contains("Fictional reply with @ana and 🦊"))
                        assertTrue(plaintext.contains("4/5"))
                        assertFalse(plaintext.contains("HIDDEN-PARENT-SENTINEL"))
                        assertFalse(plaintext.contains("HIDDEN-NOTE-SENTINEL"))
                        assertFalse(plaintext.contains(parent))
                    }
                    val rejectedDestination = docs.preview(plan)
                    provider.rejectOpen = true
                    assertEquals(ExportDocumentResult.Failed(false), docs.writeConfirmed(rejectedDestination, authority))
                    assertArrayEquals(kept, destination.readBytes())
                    assertEquals("HIDDEN-PARENT-SENTINEL", db.entryDao().getById(parent)?.body)
                }
            } finally {
                try {
                    session.close()
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    @Test fun optionalFieldsOffOmitMediaNotesMoodsAndAutomaticPlaceData() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-minimal-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session =
                try {
                    VaultSession(UUID.randomUUID().toString(), key)
                } finally {
                    key.fill(0)
                }
            val authority = Uri.parse("content://com.kladde.fixture.export/minimal.zip")
            val destination = File(root, "minimal.zip")
            val provider = SyntheticDocument(authority, destination)
            try {
                withTimeout(35_000) {
                    val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
                    val entryId = uuid()
                    val person = uuid()
                    val day = LocalDate.parse("2026-10-21")
                    val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                    db.entryDao().insert(entry(entryId, "Minimal day text with @ana", day, at).copy(mood = 5, manualPlace = false))
                    db.entryPlaceDao().upsert(EntryPlaceEntity(entryId, 129715987, 775945627, "AUTO-PLACE-SENTINEL", "automatic"))
                    db.peopleDao().insertPerson(
                        PersonEntity(
                            id = person,
                            handle = "ana",
                            handleKey = "ana",
                            displayName = "Ana",
                            createdMs = at,
                            updatedMs = at,
                        ),
                    )
                    db.peopleDao().insertMentions(listOf(MentionEntity(entryId, 22, 26, person)))
                    db.peopleDao().insertNote(PersonNoteEntity(uuid(), person, null, "PRIVATE-NOTE-SENTINEL", at, at))
                    val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
                    val approval =
                        docs.preview(
                            ExportSelection(
                                ExportDates(day, day),
                                moods = false,
                                attachments = false,
                                relatedPrivateNotes = false,
                            ),
                        )
                    assertEquals(1, approval.preview.entryCount)
                    assertEquals(0, approval.preview.attachmentCount)
                    assertEquals(0, approval.preview.privateNoteCount)
                    assertEquals(ExportDocumentResult.Written(1), docs.writeConfirmed(approval, authority))
                    ZipFile(destination).use { zip ->
                        val names =
                            zip
                                .entries()
                                .asSequence()
                                .map { it.name }
                                .toSet()
                        assertEquals(setOf("README.txt", "journal.md", "entries.json"), names)
                        val allText =
                            names.joinToString("\n") { name ->
                                zip.getInputStream(zip.getEntry(name)).reader(Charsets.UTF_8).readText()
                            }
                        assertTrue(allText.contains("Minimal day text with @ana"))
                        assertFalse(allText.contains("*Mood:*"))
                        assertFalse(allText.contains("AUTO-PLACE-SENTINEL"))
                        assertFalse(allText.contains("129715987"))
                        assertFalse(allText.contains("PRIVATE-NOTE-SENTINEL"))
                    }
                }
            } finally {
                try {
                    session.close()
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    @Test fun shortWriteReportsIncompleteFailureAndNextValidExportSucceeds() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-short-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session =
                try {
                    VaultSession(UUID.randomUUID().toString(), key)
                } finally {
                    key.fill(0)
                }
            val authority = Uri.parse("content://com.kladde.fixture.export/short.zip")
            val destination = File(root, "short.zip")
            val provider = SyntheticDocument(authority, destination)
            try {
                withTimeout(35_000) {
                    val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
                    val entryId = uuid()
                    val day = LocalDate.parse("2026-10-21")
                    val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                    db.entryDao().insert(entry(entryId, "Intact journal entry", day, at))
                    val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
                    val plan = ExportSelection(ExportDates(day, day), moods = false, attachments = false, relatedPrivateNotes = false)
                    val failedApproval = docs.preview(plan)
                    provider.breakPipe = true
                    assertEquals(ExportDocumentResult.Failed(true), docs.writeConfirmed(failedApproval, authority))
                    assertEquals("Intact journal entry", db.entryDao().getById(entryId)?.body)
                    provider.breakPipe = false
                    val retryApproval = docs.preview(plan)
                    assertEquals(ExportDocumentResult.Written(1), docs.writeConfirmed(retryApproval, authority))
                    ZipFile(destination).use { zip ->
                        val text = zip.getInputStream(zip.getEntry("journal.md")).reader(Charsets.UTF_8).readText()
                        assertTrue(text.contains("Intact journal entry"))
                    }
                }
            } finally {
                try {
                    session.close()
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    @Test fun relatedNotesIncludeOnlyMentionedPeopleAndEmptyRangeSkipsDestination() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-notes-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session =
                try {
                    VaultSession(UUID.randomUUID().toString(), key)
                } finally {
                    key.fill(0)
                }
            val authority = Uri.parse("content://com.kladde.fixture.export/notes.zip")
            val destination = File(root, "notes.zip")
            val provider = SyntheticDocument(authority, destination)
            try {
                withTimeout(35_000) {
                    val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
                    val entryId = uuid()
                    val mentioned = uuid()
                    val unrelated = uuid()
                    val day = LocalDate.parse("2026-10-21")
                    val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                    db.entryDao().insert(entry(entryId, "Met @iris today", day, at))
                    db.peopleDao().insertPerson(
                        PersonEntity(
                            id = mentioned,
                            handle = "iris",
                            handleKey = "iris",
                            displayName = "Iris",
                            createdMs = at,
                            updatedMs = at,
                        ),
                    )
                    db.peopleDao().insertPerson(
                        PersonEntity(
                            id = unrelated,
                            handle = "west",
                            handleKey = "west",
                            displayName = "West",
                            createdMs = at,
                            updatedMs = at,
                        ),
                    )
                    db.peopleDao().insertMentions(listOf(MentionEntity(entryId, 4, 9, mentioned)))
                    db.peopleDao().insertNote(PersonNoteEntity(uuid(), mentioned, null, "INCLUDED-NOTE-SENTINEL", at, at))
                    db.peopleDao().insertNote(PersonNoteEntity(uuid(), unrelated, null, "EXCLUDED-NOTE-SENTINEL", at, at))
                    val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
                    val emptyApproval =
                        docs.preview(
                            ExportSelection(ExportDates(day.plusDays(1), day.plusDays(1)), relatedPrivateNotes = true),
                        )
                    assertEquals(ExportDocumentResult.Empty, docs.writeConfirmed(emptyApproval, authority))
                    assertEquals(0, provider.opens)
                    val approval = docs.preview(ExportSelection(ExportDates(day, day), relatedPrivateNotes = true))
                    assertEquals(1, approval.preview.privateNoteCount)
                    assertEquals(ExportDocumentResult.Written(1), docs.writeConfirmed(approval, authority))
                    ZipFile(destination).use { zip ->
                        val notes = zip.getInputStream(zip.getEntry("private_notes.md")).reader(Charsets.UTF_8).readText()
                        assertTrue(notes.contains("INCLUDED-NOTE-SENTINEL"))
                        assertFalse(notes.contains("EXCLUDED-NOTE-SENTINEL"))
                    }
                }
            } finally {
                try {
                    session.close()
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    @Test fun peopleAndTagsKeepEntryOrderAcrossProjectionPages() =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-label-pages-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session =
                try {
                    VaultSession(UUID.randomUUID().toString(), key)
                } finally {
                    key.fill(0)
                }
            val authority = Uri.parse("content://com.kladde.fixture.export/labels.zip")
            val destination = File(root, "labels.zip")
            try {
                withTimeout(35_000) {
                    val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
                    val day = LocalDate.parse("2026-10-21")
                    val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()
                    val ids = List(50) { uuid() }
                    val zoe = uuid()
                    val ana = uuid()
                    val zeta = uuid()
                    val alpha = uuid()
                    db.withTransaction {
                        ids.forEachIndexed { index, id ->
                            val body =
                                when (index) {
                                    0 -> "Met @zoe then @ana and @zoe"
                                    48 -> "Met @ana"
                                    else -> "Entry ${index + 1}"
                                }
                            db.entryDao().insert(entry(id, body, day, at + index))
                        }
                        db.peopleDao().insertPerson(PersonEntity(zoe, "zoe", "zoe", null, createdMs = at, updatedMs = at))
                        db.peopleDao().insertPerson(PersonEntity(ana, "ana", "ana", "Ana", createdMs = at, updatedMs = at))
                        db.peopleDao().insertMentions(
                            listOf(
                                MentionEntity(ids[0], 4, 8, zoe),
                                MentionEntity(ids[0], 14, 18, ana),
                                MentionEntity(ids[0], 23, 27, zoe),
                                MentionEntity(ids[48], 4, 8, ana),
                            ),
                        )
                        db.tagDao().insertTag(TagEntity(zeta, "zeta", "zeta", null, at, at))
                        db.tagDao().insertTag(TagEntity(alpha, "alpha", "alpha", "📘", at, at))
                        db.tagDao().insertEntryTags(
                            listOf(
                                EntryTagEntity(ids[0], alpha, 1, 1),
                                EntryTagEntity(ids[0], zeta, 0, 1),
                                EntryTagEntity(ids[48], alpha, 0, 1),
                            ),
                        )
                    }
                    val provider = SyntheticDocument(authority, destination)
                    val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
                    val approval = docs.preview(ExportSelection(ExportDates(day, day), moods = false, attachments = false))
                    assertEquals(50, approval.preview.entryCount)
                    assertEquals(ExportDocumentResult.Written(50), docs.writeConfirmed(approval, authority))
                    ZipFile(destination).use { zip ->
                        val rows =
                            Json
                                .parseToJsonElement(
                                    zip.getInputStream(zip.getEntry("entries.json")).reader(Charsets.UTF_8).use { it.readText() },
                                ).jsonArray
                        assertEquals(
                            ids,
                            rows.map {
                                it.jsonObject
                                    .getValue("id")
                                    .jsonPrimitive.content
                            },
                        )

                        fun labels(
                            index: Int,
                            field: String,
                        ) = rows[index]
                            .jsonObject
                            .getValue(field)
                            .jsonArray
                            .map { it.jsonPrimitive.content }

                        assertEquals(listOf("@zoe", "Ana (@ana)"), labels(0, "mentions"))
                        assertEquals(listOf("#zeta", "📘 #alpha"), labels(0, "tags"))
                        assertEquals(emptyList<String>(), labels(47, "mentions"))
                        assertEquals(emptyList<String>(), labels(47, "tags"))
                        assertEquals(listOf("Ana (@ana)"), labels(48, "mentions"))
                        assertEquals(listOf("📘 #alpha"), labels(48, "tags"))
                        assertEquals(emptyList<String>(), labels(49, "mentions"))
                        assertEquals(emptyList<String>(), labels(49, "tags"))
                    }
                }
            } finally {
                try {
                    session.close()
                } finally {
                    root.deleteRecursively()
                }
            }
        }

    private fun entry(
        id: String,
        body: String,
        day: LocalDate,
        ms: Long,
    ) = EntryEntity(id, body, ms, "UTC", 0, day.toString(), 540, createdMs = ms, updatedMs = ms)

    private fun uuid() = UUID.randomUUID().toString()

    private class SyntheticDocument(
        private val uri: Uri,
        private val file: File,
    ) : ContentProvider() {
        var opens = 0
        var rejectOpen = false
        var breakPipe = false

        override fun onCreate() = true

        override fun getType(uri: Uri) = "application/zip"

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            require(uri == this.uri && mode == "wt")
            opens++
            if (rejectOpen) throw FileNotFoundException()
            if (breakPipe) {
                val pipe = ParcelFileDescriptor.createPipe()
                pipe[0].close()
                return pipe[1]
            }
            return ParcelFileDescriptor.open(
                file,
                ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_WRITE_ONLY,
            )
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = error("No second document")

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = error("No deletion")

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ) = error("No extra write")
    }
}
