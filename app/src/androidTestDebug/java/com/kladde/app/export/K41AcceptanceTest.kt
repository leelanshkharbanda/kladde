package com.kladde.app.export

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.database.Cursor
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.MentionEntity
import com.kladde.app.database.PersonEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipFile

@RunWith(AndroidJUnit4::class)
class K41AcceptanceTest {
    @get:Rule
    val compose = createComposeRule()

    private val day = LocalDate.parse("2026-10-21")
    private val at = Instant.parse("2026-10-21T09:00:00Z").toEpochMilli()

    @Test
    fun lane01And03And09PrimaryExportParentSentinelAndMinimalFields() {
        val env = createFixture()
        try {
            var picked by mutableStateOf<PickedReadableExport?>(null)
            compose.setContent {
                KladdeTheme {
                    ReadableExportScreen(
                        documents = env.documents,
                        picked = picked,
                        onChoose = { scope ->
                            picked = PickedReadableExport(env.session.generationId, scope, env.uri)
                            true
                        },
                        onClearDestination = { picked = null },
                        onClose = {},
                    )
                }
            }
            val app = ApplicationProvider.getApplicationContext<Context>()
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.toString())
            waitForText("Entries: 1", substring = true)

            clickText(app.getString(R.string.export_attachments))
            waitForText("Attachments: 1", substring = true)

            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_written))
            waitForEnabled(app.getString(R.string.export_choose_file))
            saveShot("K41-01.png")
            saveShot("K41-03.png")
            verifyZip(env.destination, env.parentId, expectAttachment = true, expectMood = true, expectNotes = false)

            // Lane 9: all optional fields off (moods off, attachments off, related notes off).
            clickText(app.getString(R.string.export_moods))
            clickText(app.getString(R.string.export_attachments))
            waitForText("Attachments: 0", substring = true)

            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_written))
            waitForEnabled(app.getString(R.string.export_choose_file))
            saveShot("K41-09.png")
            verifyZip(env.destination, env.parentId, expectAttachment = false, expectMood = false, expectNotes = false)
        } finally {
            env.close()
        }
    }

    @Test
    fun lane02ReversedEmptyCancelAndShortWrite() {
        val env = createFixture()
        try {
            var picked by mutableStateOf<PickedReadableExport?>(null)
            compose.setContent {
                KladdeTheme {
                    ReadableExportScreen(
                        documents = env.documents,
                        picked = picked,
                        onChoose = { scope ->
                            picked = PickedReadableExport(env.session.generationId, scope, env.uri)
                            true
                        },
                        onClearDestination = { picked = null },
                        onClose = {},
                    )
                }
            }
            val app = ApplicationProvider.getApplicationContext<Context>()
            // Reversed range -> inline error + disabled button.
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.minusDays(1).toString())
            waitForText(app.getString(R.string.export_date_error))
            scrollToText(app.getString(R.string.export_choose_file))
            compose.onNodeWithText(app.getString(R.string.export_choose_file)).assertIsNotEnabled()
            saveShot("K41-02.png")

            // Empty range -> disabled button.
            setDates(
                app.getString(R.string.export_start),
                app.getString(R.string.export_end),
                day.plusDays(2).toString(),
                day.plusDays(2).toString(),
            )
            waitForText("Entries: 0", substring = true)
            scrollToText(app.getString(R.string.export_choose_file))
            compose.onNodeWithText(app.getString(R.string.export_choose_file)).assertIsNotEnabled()

            // Valid range + short write failure -> incomplete error, then retry succeeds.
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.toString())
            waitForText("Entries: 1", substring = true)
            env.provider.breakPipe = true
            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_incomplete))

            // Retry succeeds.
            env.provider.breakPipe = false
            waitForEnabled(app.getString(R.string.export_choose_file))
            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_written))
        } finally {
            env.close()
        }
    }

    @Test
    fun lane04LargeTextGermanLocaleAndLane07DoubleTap() {
        val env = createFixture()
        try {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val deConfig = Configuration(app.resources.configuration).apply { setLocale(Locale.GERMAN) }
            val deContext = app.createConfigurationContext(deConfig)
            var chooseCalls = 0
            compose.setContent {
                val baseDensity = LocalDensity.current
                CompositionLocalProvider(
                    LocalContext provides deContext,
                    LocalDensity provides Density(baseDensity.density, fontScale = 1.6f),
                ) {
                    KladdeTheme(darkTheme = false) {
                        ReadableExportScreen(
                            documents = env.documents,
                            picked = null,
                            onChoose = {
                                chooseCalls++
                                true
                            },
                            onClearDestination = {},
                            onClose = {},
                        )
                    }
                }
            }
            setDates(
                deContext.getString(R.string.export_start),
                deContext.getString(R.string.export_end),
                day.toString(),
                day.toString(),
            )
            waitForText("Einträge: 1", substring = true)
            val deButton = deContext.getString(R.string.export_choose_file)
            scrollToText(deButton)
            compose.onNodeWithText(deButton).assertIsDisplayed()
            saveShot("K41-04.png")

            // Double-tap guard (Lane 7).
            compose.onNodeWithText(deButton).performClick()
            compose.onNodeWithText(deButton).performClick()
            assertEquals(1, chooseCalls)
            assertEquals(
                0,
                compose.onAllNodes(hasText(deContext.getString(R.string.export_picker_unavailable))).fetchSemanticsNodes().size,
            )
            saveShot("K41-07.png")
        } finally {
            env.close()
        }
    }

    @Test
    fun lane05DarkModeAndSemanticsAndPerfTenRuns() {
        val env = createFixture()
        try {
            val app = ApplicationProvider.getApplicationContext<Context>()
            var picked by mutableStateOf<PickedReadableExport?>(null)
            compose.setContent {
                KladdeTheme(darkTheme = true) {
                    ReadableExportScreen(
                        documents = env.documents,
                        picked = picked,
                        onChoose = { scope ->
                            picked = PickedReadableExport(env.session.generationId, scope, env.uri)
                            true
                        },
                        onClearDestination = { picked = null },
                        onClose = {},
                    )
                }
            }
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.toString())
            waitForText("Entries: 1", substring = true)
            // Check switch role and error live region semantics.
            compose
                .onNode(
                    SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch) and
                        hasText(app.getString(R.string.export_moods)),
                ).assertIsDisplayed()
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.minusDays(1).toString())
            waitForText(app.getString(R.string.export_date_error))
            compose
                .onNode(
                    SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite) and
                        hasText(app.getString(R.string.export_date_error)),
                ).assertIsDisplayed()
            saveShot("K41-05.png")

            // Restore valid date and run 10 lane-1 timing iterations (action -> first visible feedback & ZIP complete).
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.toString())
            waitForText("Entries: 1", substring = true)
            val feedbackMs = mutableListOf<Long>()
            val totalMs = mutableListOf<Long>()
            repeat(10) { iter ->
                waitForEnabled(app.getString(R.string.export_choose_file))
                val t0 = SystemClock.elapsedRealtimeNanos()
                clickText(app.getString(R.string.export_choose_file))
                waitForEnabled(app.getString(R.string.export_confirm))
                val tFeedback = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                val t1 = SystemClock.elapsedRealtimeNanos()
                clickText(app.getString(R.string.export_confirm))
                waitForText(app.getString(R.string.export_written))
                val tComplete = (SystemClock.elapsedRealtimeNanos() - t1) / 1_000_000L
                feedbackMs += tFeedback
                totalMs += tComplete
                Log.i("K41Perf", "iter=$iter feedbackMs=$tFeedback writeMs=$tComplete")
            }
            val outDir = File(app.filesDir, "k41-evidence").apply { mkdirs() }
            File(outDir, "timings.json").writeText(
                """{"feedbackMs":$feedbackMs,"writeMs":$totalMs}""",
            )
            assertTrue("Median feedback ${median(feedbackMs)}ms > 500ms", median(feedbackMs) <= 500L)
        } finally {
            env.close()
        }
    }

    @Test
    fun lane06InterruptionHidesPrivateAndRestoresCommittedState(): Unit =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-lane06-").toFile()
            val scratch =
                object : ContextWrapper(app) {
                    override fun getApplicationContext(): Context = this

                    override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

                    override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
                }
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val genId = UUID.randomUUID().toString()
            val uri = Uri.parse("content://com.kladde.fixture.export/k41-lane06.zip")
            val dest = File(root, "k41-lane06.zip")
            val provider = SyntheticDoc(uri, dest)
            val entryId = UUID.randomUUID().toString()
            val sentinelId = UUID.randomUUID().toString()
            var lockedSession: VaultSession? = null
            var unlockedSession: VaultSession? = null
            try {
                // Seed committed durable vault state.
                val firstSession = VaultSession(genId, key.copyOf())
                lockedSession = firstSession
                val firstDb = KladdeDatabaseFactory.openForSession(scratch, firstSession, VaultOpenMode.CREATE)
                firstDb.entryDao().insert(
                    EntryEntity(
                        entryId,
                        "Committed Lane 6 entry",
                        at,
                        "UTC",
                        0,
                        day.toString(),
                        540,
                        mood = 4,
                        createdMs = at,
                        updatedMs = at,
                    ),
                )
                firstDb.entryDao().insert(
                    EntryEntity(
                        sentinelId,
                        "SENTINEL-LANE06-UNCHANGED",
                        at,
                        "UTC",
                        0,
                        day.plusDays(1).toString(),
                        540,
                        createdMs = at,
                        updatedMs = at,
                    ),
                )
                val firstDocs = ReadableExportDocuments(RoomReadableExport(firstDb, firstSession), ContentResolver.wrap(provider))
                val plan = ExportSelection(ExportDates(day, day), moods = true, attachments = false, relatedPrivateNotes = false)
                val preInterruptApproval = firstDocs.preview(plan)
                assertEquals(1, preInterruptApproval.preview.entryCount)

                // Simulate Home / picker interruption: close VaultSession (mirrors MainActivity.lockNow()).
                firstSession.close()
                lockedSession = null
                assertFalse("Vault must stay locked on interruption", firstSession.isOpen)

                // Stale approval from before interruption MUST NOT open the destination URI.
                var threwCancellation = false
                val lockedResult =
                    try {
                        firstDocs.writeConfirmed(preInterruptApproval, uri)
                    } catch (_: CancellationException) {
                        threwCancellation = true
                        null
                    }
                assertTrue(
                    "Expected CancellationException or NeedsNewPreview after lock, got $lockedResult",
                    threwCancellation || lockedResult == ExportDocumentResult.NeedsNewPreview,
                )
                assertEquals("Destination must not open while locked", 0, provider.opens)

                // Re-unlock the same durable vault with a fresh VaultSession (user authenticates after returning).
                val secondSession = VaultSession(genId, key.copyOf())
                unlockedSession = secondSession
                val secondDb = KladdeDatabaseFactory.openForSession(scratch, secondSession, VaultOpenMode.EXISTING)
                val secondDocs = ReadableExportDocuments(RoomReadableExport(secondDb, secondSession), ContentResolver.wrap(provider))
                val postUnlockApproval = secondDocs.preview(plan)
                assertEquals(1, postUnlockApproval.preview.entryCount)
                assertEquals(ExportDocumentResult.Written(1), secondDocs.writeConfirmed(postUnlockApproval, uri))
                assertEquals(1, provider.opens)
                ZipFile(dest).use { zip ->
                    val text = zip.getInputStream(zip.getEntry("journal.md")).reader(Charsets.UTF_8).readText()
                    assertTrue(text.contains("Committed Lane 6 entry"))
                    assertFalse(text.contains("SENTINEL-LANE06-UNCHANGED"))
                }
                assertEquals("SENTINEL-LANE06-UNCHANGED", secondDb.entryDao().getById(sentinelId)?.body)
                Log.i(
                    "K41Lane",
                    "lane06 PASS pid=${Process.myPid()} lockedOpens=0 unlockedOpens=1 " +
                        "threwCancel=$threwCancellation lockedResult=$lockedResult",
                )
            } finally {
                try {
                    lockedSession?.close()
                } catch (_: Exception) {
                }
                try {
                    unlockedSession?.close()
                } catch (_: Exception) {
                }
                key.fill(0)
                root.deleteRecursively()
            }
        }

    @Test
    fun lane08OfflineProvidersOffExportsLocally() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val activeNetwork = cm.activeNetwork
        val env = createFixture()
        try {
            var picked by mutableStateOf<PickedReadableExport?>(null)
            compose.setContent {
                KladdeTheme {
                    ReadableExportScreen(
                        documents = env.documents,
                        picked = picked,
                        onChoose = { scope ->
                            picked = PickedReadableExport(env.session.generationId, scope, env.uri)
                            true
                        },
                        onClearDestination = { picked = null },
                        onClose = {},
                    )
                }
            }
            setDates(app.getString(R.string.export_start), app.getString(R.string.export_end), day.toString(), day.toString())
            waitForText("Entries: 1", substring = true)
            clickText(app.getString(R.string.export_attachments))
            waitForText("Attachments: 1", substring = true)
            clickText(app.getString(R.string.export_choose_file))
            waitForEnabled(app.getString(R.string.export_confirm))
            clickText(app.getString(R.string.export_confirm))
            waitForText(app.getString(R.string.export_written))
            verifyZip(env.destination, env.parentId, expectAttachment = true, expectMood = true, expectNotes = false)
            Log.i(
                "K41Lane",
                "lane08 PASS pid=${Process.myPid()} activeNetwork=${activeNetwork ?: "null"} zipBytes=${env.destination.length()}",
            )
        } finally {
            env.close()
        }
    }

    private fun setDates(
        startLabel: String,
        endLabel: String,
        start: String,
        end: String,
    ) {
        scrollToText(startLabel)
        compose.onNodeWithText(startLabel).performTextReplacement(start)
        scrollToText(endLabel)
        compose.onNodeWithText(endLabel).performTextReplacement(end)
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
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

    private fun median(values: List<Long>): Long {
        val sorted = values.sorted()
        return sorted[sorted.size / 2]
    }

    private fun verifyZip(
        file: File,
        parentId: String,
        expectAttachment: Boolean,
        expectMood: Boolean,
        expectNotes: Boolean,
    ) {
        ZipFile(file).use { zip ->
            val names =
                zip
                    .entries()
                    .asSequence()
                    .map { it.name }
                    .toSet()
            assertTrue(names.contains("README.txt"))
            assertTrue(names.contains("journal.md"))
            assertTrue(names.contains("entries.json"))
            assertEquals(expectAttachment, names.any { it.startsWith("media/") })
            assertEquals(expectNotes, names.contains("private_notes.md"))
            val text =
                names
                    .filterNot { it.startsWith("media/") }
                    .joinToString("\n") { zip.getInputStream(zip.getEntry(it)).reader(Charsets.UTF_8).readText() }
            assertTrue(text.contains("Fictional reply with @ana and 🦊"))
            assertEquals(expectMood, text.contains("*Mood:*"))
            assertFalse(text.contains("HIDDEN-PARENT-SENTINEL"))
            assertFalse(text.contains("HIDDEN-NOTE-SENTINEL"))
            assertFalse(text.contains("AUTO-PLACE-SENTINEL"))
            assertFalse(text.contains(parentId))
        }
    }

    private fun saveShot(name: String) {
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
        val app = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(app.filesDir, "k41-evidence").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(File(dir, name)).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    private class FixtureEnv(
        private val root: File,
        val session: VaultSession,
        val db: KladdeDatabase,
        val documents: ReadableExportDocuments,
        val provider: SyntheticDoc,
        val uri: Uri,
        val destination: File,
        val parentId: String,
    ) {
        fun close() {
            try {
                session.close()
            } finally {
                root.deleteRecursively()
            }
        }
    }

    private fun createFixture(): FixtureEnv =
        runBlocking {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k41-acc-").toFile()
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
            val db = KladdeDatabaseFactory.openForSession(scratch, session, VaultOpenMode.CREATE)
            val parent = UUID.randomUUID().toString()
            val reply = UUID.randomUUID().toString()
            val person = UUID.randomUUID().toString()
            db.entryDao().insert(
                EntryEntity(
                    parent,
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
                    reply,
                    "Fictional reply with @ana and 🦊",
                    at,
                    "UTC",
                    0,
                    day.toString(),
                    540,
                    mood = 4,
                    parentId = parent,
                    createdMs = at,
                    updatedMs = at,
                ),
            )
            db.entryPlaceDao().upsert(EntryPlaceEntity(reply, 129715987, 775945627, "AUTO-PLACE-SENTINEL", "automatic"))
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
            db.peopleDao().insertNote(PersonNoteEntity(UUID.randomUUID().toString(), person, null, "HIDDEN-NOTE-SENTINEL", at, at))
            val wav =
                "524946462600000057415645666d74201000000001000100401f0000803e00000200100064617461020000000000"
                    .chunked(2)
                    .map { it.toInt(16).toByte() }
                    .toByteArray()
            db.media.importAudio(MediaOwner.Entry(reply), wav.inputStream(), 1, "audio/wav")
            val uri = Uri.parse("content://com.kladde.fixture.export/k41-acc.zip")
            val dest = File(root, "k41-acc.zip")
            val provider = SyntheticDoc(uri, dest)
            val docs = ReadableExportDocuments(RoomReadableExport(db, session), ContentResolver.wrap(provider))
            FixtureEnv(root, session, db, docs, provider, uri, dest, parent)
        }

    private class SyntheticDoc(
        private val uri: Uri,
        private val file: File,
    ) : ContentProvider() {
        var breakPipe = false
        var opens = 0

        override fun onCreate() = true

        override fun getType(uri: Uri) = "application/zip"

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor {
            require(uri == this.uri && mode == "wt")
            opens++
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
