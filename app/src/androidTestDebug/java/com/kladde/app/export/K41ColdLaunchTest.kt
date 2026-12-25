package com.kladde.app.export

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Lane 10 two-process cold-launch verification:
 *  1. Run seedDurableFixture in process A.
 *  2. am force-stop com.kladde.app.debug (genuine OS process death).
 *  3. Run exportAfterColdLaunch in process B against the persisted SQLCipher vault.
 */
@RunWith(AndroidJUnit4::class)
class K41ColdLaunchTest {
    @get:Rule
    val compose = createComposeRule()

    private val day = LocalDate.parse("2026-10-21")
    private val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()

    private fun rootDir(): File {
        val app = ApplicationProvider.getApplicationContext<Context>()
        return File(app.noBackupFilesDir, "k41-durable-lane10")
    }

    private fun scratchContext(root: File): Context {
        val app = ApplicationProvider.getApplicationContext<Context>()
        return object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this

            override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

            override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
        }
    }

    @Test
    fun seedDurableFixture(): Unit =
        runBlocking {
            val root = rootDir()
            root.deleteRecursively()
            root.mkdirs()
            val genId = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val parentId = UUID.randomUUID().toString()
            val replyId = UUID.randomUUID().toString()
            val sentinelId = UUID.randomUUID().toString()
            val personId = UUID.randomUUID().toString()
            val wav =
                "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000"
                    .chunked(2)
                    .map { it.toInt(16).toByte() }
                    .toByteArray()
            val session = VaultSession(genId, key.copyOf())
            try {
                val db = KladdeDatabaseFactory.openForSession(scratchContext(root), session, VaultOpenMode.CREATE)
                db.entryDao().insert(
                    EntryEntity(
                        parentId,
                        "HIDDEN-PARENT-SENTINEL",
                        at - 86_400_000,
                        "UTC",
                        0,
                        day.minusDays(1).toString(),
                        540,
                        createdMs = at - 86_400_000,
                        updatedMs = at - 86_400_000,
                    ),
                )
                db.entryDao().insert(
                    EntryEntity(
                        replyId,
                        "Durable cold-launch reply @ana 🦊",
                        at,
                        "UTC",
                        0,
                        day.toString(),
                        540,
                        mood = 4,
                        parentId = parentId,
                        createdMs = at,
                        updatedMs = at,
                    ),
                )
                db.entryDao().insert(
                    EntryEntity(
                        sentinelId,
                        "UNRELATED-SENTINEL-2026-10-22",
                        at + 86_400_000,
                        "UTC",
                        0,
                        day.plusDays(1).toString(),
                        540,
                        mood = 2,
                        createdMs = at + 86_400_000,
                        updatedMs = at + 86_400_000,
                    ),
                )
                db.peopleDao().insertPerson(
                    PersonEntity(
                        id = personId,
                        handle = "ana",
                        handleKey = "ana",
                        displayName = "Ana",
                        createdMs = at,
                        updatedMs = at,
                    ),
                )
                db.peopleDao().insertMentions(listOf(MentionEntity(replyId, 26, 30, personId)))
                db.peopleDao().insertNote(PersonNoteEntity(UUID.randomUUID().toString(), personId, null, "HIDDEN-NOTE-SENTINEL", at, at))
                db.media.importAudio(MediaOwner.Entry(replyId), wav.inputStream(), 1, "audio/wav")

                // Persist synthetic metadata strictly for the second test process.
                File(root, "synthetic-key.bin").writeBytes(key)
                File(root, "meta.txt").writeText(listOf(genId, parentId, sentinelId, Process.myPid().toString()).joinToString("\n"))
                Log.i("K41Lane", "lane10a SEEDED pid=${Process.myPid()} genId=$genId sentinelId=$sentinelId")
            } finally {
                session.close()
                key.fill(0)
            }
        }

    @Test
    fun exportAfterColdLaunch() {
        val root = rootDir()
        val meta = File(root, "meta.txt").readLines()
        val genId = meta[0]
        val parentId = meta[1]
        val sentinelId = meta[2]
        val seedPid = meta[3].toInt()
        val currentPid = Process.myPid()
        assertFalse("Cold-launch test must run in a new OS process (seedPid=$seedPid, currentPid=$currentPid)", seedPid == currentPid)

        val key = File(root, "synthetic-key.bin").readBytes()
        val session = VaultSession(genId, key.copyOf())
        val db = runBlocking { KladdeDatabaseFactory.openForSession(scratchContext(root), session, VaultOpenMode.EXISTING) }
        val uri = Uri.parse("content://com.kladde.fixture.export/k41-lane10.zip")
        val dest = File(root, "k41-lane10.zip")
        val provider = SyntheticDoc(uri, dest)
        val app = ApplicationProvider.getApplicationContext<Context>()
        val documents = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
        try {
            var picked by mutableStateOf<PickedReadableExport?>(null)
            compose.setContent {
                KladdeTheme {
                    ReadableExportScreen(
                        documents = documents,
                        picked = picked,
                        onChoose = { scope ->
                            picked = PickedReadableExport(session.generationId, scope, uri)
                            true
                        },
                        onClearDestination = { picked = null },
                        onClose = {},
                    )
                }
            }
            val startLabel = app.getString(R.string.export_start)
            val endLabel = app.getString(R.string.export_end)
            scrollToText(startLabel)
            compose.onNodeWithText(startLabel).performTextReplacement(day.toString())
            scrollToText(endLabel)
            compose.onNodeWithText(endLabel).performTextReplacement(day.toString())
            Espresso.closeSoftKeyboard()
            waitForText("Entries: 1", substring = true)

            clickText(app.getString(R.string.export_attachments))
            waitForText("Attachments: 1", substring = true)

            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_written))

            ZipFile(dest).use { zip ->
                val names =
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toSet()
                assertTrue(names.any { it.startsWith("media/") })
                assertFalse(names.contains("private_notes.md"))
                val text =
                    names
                        .filterNot { it.startsWith("media/") }
                        .joinToString("\n") { zip.getInputStream(zip.getEntry(it)).reader(Charsets.UTF_8).readText() }
                assertTrue(text.contains("Durable cold-launch reply @ana 🦊"))
                assertTrue(text.contains("*Mood:* 4/5"))
                assertFalse(text.contains("HIDDEN-PARENT-SENTINEL"))
                assertFalse(text.contains("HIDDEN-NOTE-SENTINEL"))
                assertFalse(text.contains("UNRELATED-SENTINEL-2026-10-22"))
                assertFalse(text.contains(parentId))
            }

            // Confirm unrelated sentinel entry is completely unchanged in the persisted DB.
            val sentinel = runBlocking { db.entryDao().getById(sentinelId) }
            assertEquals("UNRELATED-SENTINEL-2026-10-22", sentinel?.body)
            assertEquals(2, sentinel?.mood)
            assertEquals(day.plusDays(1).toString(), sentinel?.localDay)
            Log.i(
                "K41Lane",
                "lane10b PASS seedPid=$seedPid currentPid=$currentPid zipBytes=${dest.length()} sentinelIntact=true",
            )
        } finally {
            session.close()
            key.fill(0)
            root.deleteRecursively()
        }
    }

    private fun scrollToText(
        text: String,
        substring: Boolean = false,
    ) {
        runCatching { compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = substring)) }
    }

    private fun clickText(text: String) {
        scrollToText(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun waitForText(
        text: String,
        substring: Boolean = false,
    ) {
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
        Espresso.closeSoftKeyboard()
        scrollToText(text, substring = substring)
        compose.onNodeWithText(text, substring = substring).assertIsDisplayed()
    }

    private fun waitForEnabled(text: String) {
        compose.waitUntil(8_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() &&
                runCatching {
                    compose.onNodeWithText(text).assertIsEnabled()
                    true
                }.getOrDefault(false)
        }
        scrollToText(text)
    }

    private class SyntheticDoc(
        private val uri: Uri,
        private val file: File,
    ) : ContentProvider() {
        override fun onCreate() = true

        override fun getType(uri: Uri) = "application/zip"

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            require(uri == this.uri && mode == "wt")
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
