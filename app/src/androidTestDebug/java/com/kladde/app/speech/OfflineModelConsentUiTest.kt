package com.kladde.app.speech

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.MediaRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AndroidJUnit4::class)
class OfflineModelConsentUiTest {
    @get:Rule
    val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun auditedManifestsPresentAndConsentDialogDisclosesSizeAndLaunchesZipPicker() {
        val audits = VoskAuditCatalog(context.assets).auditedModels()
        assertEquals(setOf(VoskPack.English, VoskPack.German), audits.map { it.pack }.toSet())
        val english = audits.first { it.pack == VoskPack.English }
        val sizeMb = ((english.bytes + 999_999L) / 1_000_000).toInt()
        val tempRoot =
            File(context.cacheDir, "k36-consent-ui-test").apply {
                deleteRecursively()
                mkdirs()
            }
        val badZip =
            File(tempRoot, "wrong.zip").apply {
                writeBytes(
                    ByteArrayOutputStream()
                        .also { out ->
                            ZipOutputStream(out).use { zip ->
                                zip.putNextEntry(ZipEntry("unexpected.txt"))
                                zip.write("not a vosk model".toByteArray())
                                zip.closeEntry()
                            }
                        }.toByteArray(),
                )
            }
        try {
            var launchCalls = 0
            var launchSucceeds = false
            var showDialog by mutableStateOf(true)
            var pickedUri by mutableStateOf<Uri?>(null)
            var consumeCalls = 0
            var installed = false
            var dismissed = false

            compose.setContent {
                KladdeTheme {
                    if (showDialog) {
                        OfflineModelConsent(
                            audit = english,
                            importer = VoskModelImport(File(tempRoot, "models")),
                            stillCurrent = { true },
                            onChooseZip = {
                                launchCalls++
                                launchSucceeds
                            },
                            onInstalled = { installed = true },
                            onDismiss = { dismissed = true },
                            pickedUri = pickedUri,
                            onConsumePickedUri = {
                                consumeCalls++
                                pickedUri = null
                            },
                        )
                    }
                }
            }

            val language = context.getString(R.string.speech_english)
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_body, sizeMb)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.speech_model_open_download)).assertIsDisplayed()

            // Launch failure reports storage unavailable and does not install.
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(1, launchCalls)
            compose.onNodeWithText(context.getString(R.string.speech_model_storage_unavailable)).assertIsDisplayed()
            assertFalse(installed)
            assertFalse(dismissed)

            // Cancel from picker across dialog disposal keeps consent dialog open and does not install.
            launchSucceeds = true
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(2, launchCalls)
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = null
                showDialog = true
            }
            compose.waitForIdle()
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertIsDisplayed()
            assertEquals(0, consumeCalls)
            assertFalse(installed)
            assertFalse(dismissed)

            // Selecting an unapproved ZIP after dialog disposal and re-entry shows mismatch error and does not install.
            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            assertEquals(3, launchCalls)
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = Uri.fromFile(badZip)
                showDialog = true
            }
            compose.waitUntil(timeoutMillis = 5_000) {
                try {
                    compose.onNodeWithText(context.getString(R.string.speech_zip_mismatch)).assertIsDisplayed()
                    true
                } catch (_: AssertionError) {
                    false
                }
            }
            assertEquals(1, consumeCalls)
            assertNull(pickedUri)
            assertFalse(installed)

            compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
            assertTrue(dismissed)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun pickedValidArchiveSurvivesDialogDisposalAndInstalls() {
        val tempRoot =
            File(context.cacheDir, "k36-consent-reentry-test").apply {
                deleteRecursively()
                mkdirs()
            }
        val payload = "tiny-audited-vosk-file".toByteArray()
        val zipBytes =
            ByteArrayOutputStream()
                .also { out ->
                    ZipOutputStream(out).use { zip ->
                        zip.putNextEntry(ZipEntry("${VoskPack.English.release}/conf/model.conf"))
                        zip.write(payload)
                        zip.closeEntry()
                    }
                }.toByteArray()
        val validZip = File(tempRoot, "valid.zip").apply { writeBytes(zipBytes) }
        val audit =
            AuditedVoskArchive(
                pack = VoskPack.English,
                bytes = zipBytes.size.toLong(),
                sha256 = sha256Hex(zipBytes),
                files = mapOf("conf/model.conf" to ApprovedModelFile(payload.size.toLong(), sha256Hex(payload))),
            )
        try {
            var showDialog by mutableStateOf(true)
            var pickedUri by mutableStateOf<Uri?>(null)
            var consumeCalls = 0
            var installed = false

            compose.setContent {
                KladdeTheme {
                    if (showDialog) {
                        OfflineModelConsent(
                            audit = audit,
                            importer = VoskModelImport(File(tempRoot, "models")),
                            stillCurrent = { true },
                            onChooseZip = { true },
                            onInstalled = { installed = true },
                            onDismiss = {},
                            pickedUri = pickedUri,
                            onConsumePickedUri = {
                                consumeCalls++
                                pickedUri = null
                            },
                        )
                    }
                }
            }

            compose.onNodeWithText(context.getString(R.string.speech_model_select_zip)).performClick()
            // Simulate onStop() -> PrivacyCurtain() disposing the dialog before the picker returns.
            compose.runOnIdle { showDialog = false }
            compose.waitForIdle()
            compose.runOnIdle {
                pickedUri = Uri.fromFile(validZip)
                showDialog = true
            }
            compose.waitUntil(timeoutMillis = 5_000) { installed }
            assertEquals(1, consumeCalls)
            assertNull(pickedUri)
            assertTrue(installed)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun publishedClipTranscriptConsumesOnlyMatchingExactPickAndPreservesNewerPick() {
        val tempRoot =
            File(context.cacheDir, "k36-published-clip-pick-test-${UUID.randomUUID()}").apply {
                mkdirs()
            }
        val (speechContext, isolatedNoBackupDir) = isolatedNoBackupContext(tempRoot)
        val fixture = createSyntheticEnglishModel(tempRoot)
        val realModelRoot = File(context.noBackupFilesDir, "offline-speech-models")
        val realModelBefore = snapshotModelRoot(realModelRoot)
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val database =
            runBlocking {
                KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
            }
        var showContent by mutableStateOf(true)
        var contentSet = false
        try {
            val speech = VaultSpeech(speechContext, session, database, auditedModels = listOf(fixture.audit))
            val pickState = OfflineModelPickState<Uri>()
            val entryId = "12345678-1234-1234-1234-123456789abc"
            val rec1 = "11111111-1111-1111-1111-111111111111"
            val rec2 = "22222222-2222-2222-2222-222222222222"
            val cleared = mutableListOf<PickedOfflineModel>()
            val routeVisit = 1L
            var mountRec2 by mutableStateOf(false)

            val cancelledPick =
                checkNotNull(
                    pickState.deliver(
                        expectedGeneration = generation,
                        expectedRouteVisit = routeVisit,
                        currentSession = session,
                        currentGeneration = generation,
                        currentRouteVisit = routeVisit,
                        isCurrentRoute = true,
                        entryId = entryId,
                        linkedRecordingId = rec1,
                        pack = VoskPack.English,
                        uri = null,
                    ),
                )
            contentSet = true
            compose.setContent {
                KladdeTheme {
                    if (showContent) {
                        val activePick =
                            pickState.currentFor(
                                session = session,
                                generation = generation,
                                routeVisit = routeVisit,
                                isCurrentRoute = true,
                            )
                        PublishedClipTranscript(
                            speech = speech,
                            entryId = entryId,
                            linkedRecordingId = rec1,
                            pickedOfflineModel = activePick,
                            onClearPickedOfflineModel = { pick ->
                                cleared += pick
                                pickState.clearExact(pick)
                            },
                        )
                        if (mountRec2) {
                            PublishedClipTranscript(
                                speech = speech,
                                entryId = entryId,
                                linkedRecordingId = rec2,
                                pickedOfflineModel = activePick,
                                onClearPickedOfflineModel = { pick ->
                                    cleared += pick
                                    pickState.clearExact(pick)
                                },
                            )
                        }
                    }
                }
            }

            val language = context.getString(R.string.speech_english)
            val consentTitle = context.getString(R.string.speech_model_consent_title, language)
            compose.waitUntil(timeoutMillis = 5_000) { pickState.pending == null }
            compose.onNodeWithText(consentTitle).assertIsDisplayed()
            assertEquals(listOf(cancelledPick), cleared)

            // Delivering a newer pick for rec2 before dismissing rec1's dialog must not be cleared by rec1.
            val newerPick =
                checkNotNull(
                    compose.runOnIdle {
                        pickState.deliver(
                            expectedGeneration = generation,
                            expectedRouteVisit = routeVisit,
                            currentSession = session,
                            currentGeneration = generation,
                            currentRouteVisit = routeVisit,
                            isCurrentRoute = true,
                            entryId = entryId,
                            linkedRecordingId = rec2,
                            pack = VoskPack.English,
                            uri = Uri.fromFile(fixture.validZip),
                        )
                    },
                )
            compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
            compose.waitForIdle()
            assertTrue(pickState.pending === newerPick)
            assertEquals(listOf(cancelledPick), cleared)

            // Mounting rec2 consumes newerPick exactly once and imports only into the isolated root.
            compose.runOnIdle { mountRec2 = true }
            compose.waitUntil(timeoutMillis = 5_000) { pickState.pending == null }
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText(consentTitle).fetchSemanticsNodes().isEmpty()
            }
            assertEquals(2, cleared.size)
            assertTrue(cleared[1] === newerPick)
            val installedModelFile = File(isolatedNoBackupDir, "offline-speech-models/${VoskPack.English.release}/conf/model.conf")
            assertTrue(installedModelFile.isFile)
            assertTrue(installedModelFile.readBytes().contentEquals(fixture.payload))
            assertEquals(realModelBefore, snapshotModelRoot(realModelRoot))
        } finally {
            if (contentSet) {
                compose.runOnIdle { showContent = false }
                compose.waitForIdle()
            }
            session.close()
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            File(context.noBackupFilesDir, "media/$generation").deleteRecursively()
            key.fill(0)
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun entryDetailClearsPendingPickOnlyAfterAsyncLoadResolvesToMissingRecording() =
        verifyPendingPickDuringAsyncDetailLoad(replaceWithNewerPickOnClear = false)

    @Test
    fun entryDetailMissingRecordingClearPreservesNewerRouteVisitPick() =
        verifyPendingPickDuringAsyncDetailLoad(replaceWithNewerPickOnClear = true)

    private fun verifyPendingPickDuringAsyncDetailLoad(replaceWithNewerPickOnClear: Boolean) {
        val tempRoot =
            File(context.cacheDir, "k36-detail-pick-test-${UUID.randomUUID()}").apply {
                mkdirs()
            }
        val (speechContext, isolatedNoBackupDir) = isolatedNoBackupContext(tempRoot)
        val fixture = createSyntheticEnglishModel(tempRoot)
        val realModelRoot = File(context.noBackupFilesDir, "offline-speech-models")
        val realModelBefore = snapshotModelRoot(realModelRoot)
        val query = Executors.newSingleThreadExecutor()
        val transaction = Executors.newSingleThreadExecutor()
        val db =
            Room
                .inMemoryDatabaseBuilder(context, KladdeDatabase::class.java)
                .setQueryExecutor(query)
                .setTransactionExecutor(transaction)
                .build()
        val generation = UUID.randomUUID().toString()
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session = VaultSession(generation, key)
        val entryId = "12345678-1234-1234-1234-123456789abc"
        val otherEntryId = "87654321-4321-4321-4321-cba987654321"
        val missingRec = "11111111-1111-1111-1111-111111111111"
        val otherRec = "22222222-2222-2222-2222-222222222222"
        val body = "Synthetic entry without requested recording"
        val now = 1_796_922_600_000L
        val blockerEntered = CountDownLatch(1)
        val releaseQuery = CountDownLatch(1)
        var showContent by mutableStateOf(true)
        var contentSet = false
        try {
            runBlocking {
                db.media = MediaRepository.openForSession(speechContext, db, session)
                db.entryDao().insert(
                    EntryEntity(
                        id = entryId,
                        body = body,
                        occurredMs = now,
                        zoneId = "Europe/Berlin",
                        offsetSec = 3600,
                        localDay = "2026-12-10",
                        minute = 1090,
                        createdMs = now,
                        updatedMs = now,
                    ),
                )
            }
            val speech = VaultSpeech(speechContext, session, db, auditedModels = listOf(fixture.audit))
            val voiceNotes = VaultVoiceNotes(db.media, session)
            val detail = DetailRepository(db, session)
            val entries = EntriesRepository(db)
            val pickState = OfflineModelPickState<Uri>()
            val cleared = mutableListOf<PickedOfflineModel>()
            val routeVisit = 1L
            var newerPick: PickedOfflineModel? = null

            val oldPick =
                checkNotNull(
                    pickState.deliver(
                        expectedGeneration = generation,
                        expectedRouteVisit = routeVisit,
                        currentSession = session,
                        currentGeneration = generation,
                        currentRouteVisit = routeVisit,
                        isCurrentRoute = true,
                        entryId = entryId,
                        linkedRecordingId = missingRec,
                        pack = VoskPack.English,
                        uri = Uri.fromFile(fixture.validZip),
                    ),
                )

            // Hold Room's single query thread so EntryDetail stays in DetailLoad.Loading.
            query.execute {
                blockerEntered.countDown()
                releaseQuery.await(20, TimeUnit.SECONDS)
            }
            assertTrue("Query gate did not start", blockerEntered.await(5, TimeUnit.SECONDS))

            contentSet = true
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (showContent) {
                        val activePick =
                            pickState.currentFor(
                                session = session,
                                generation = generation,
                                routeVisit = routeVisit,
                                isCurrentRoute = true,
                            )
                        EntryDetailScreen(
                            entryId = entryId,
                            repository = detail,
                            entries = entries,
                            onClose = {},
                            onEdit = {},
                            media = db.media,
                            voiceNotes = voiceNotes,
                            speech = speech,
                            pickedOfflineModel = activePick,
                            onClearPickedOfflineModel = { pick ->
                                if (replaceWithNewerPickOnClear && newerPick == null) {
                                    newerPick =
                                        checkNotNull(
                                            pickState.deliver(
                                                expectedGeneration = generation,
                                                expectedRouteVisit = routeVisit + 1L,
                                                currentSession = session,
                                                currentGeneration = generation,
                                                currentRouteVisit = routeVisit + 1L,
                                                isCurrentRoute = true,
                                                entryId = otherEntryId,
                                                linkedRecordingId = otherRec,
                                                pack = VoskPack.English,
                                                uri = Uri.fromFile(fixture.validZip),
                                            ),
                                        )
                                }
                                cleared += pick
                                pickState.clearExact(pick)
                            },
                        )
                    }
                }
            }

            val progress = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)
            compose.onNode(progress).assertIsDisplayed()
            compose.onNodeWithText(body).assertDoesNotExist()
            compose.waitForIdle()
            assertTrue("Pending pick cleared while EntryDetail was loading", pickState.pending === oldPick)
            assertTrue(cleared.isEmpty())

            releaseQuery.countDown()
            compose.waitUntil(timeoutMillis = 5_000) {
                compose.onAllNodesWithText(body).fetchSemanticsNodes().size == 1
            }
            compose.waitUntil(timeoutMillis = 5_000) { cleared.isNotEmpty() }
            compose.waitForIdle()
            assertEquals(listOf(oldPick), cleared)
            assertTrue(cleared.single() === oldPick)
            if (replaceWithNewerPickOnClear) {
                val expectedNewer = checkNotNull(newerPick)
                assertTrue("Stale clear dropped newer pick", pickState.pending === expectedNewer)
            } else {
                assertNull(pickState.pending)
            }
            val language = context.getString(R.string.speech_english)
            compose.onNodeWithText(context.getString(R.string.speech_model_consent_title, language)).assertDoesNotExist()
            assertFalse(File(isolatedNoBackupDir, "offline-speech-models/${VoskPack.English.release}").exists())
            assertEquals(realModelBefore, snapshotModelRoot(realModelRoot))
        } finally {
            releaseQuery.countDown()
            if (contentSet) {
                compose.runOnIdle { showContent = false }
                compose.waitForIdle()
            }
            session.close()
            db.close()
            query.shutdownNow()
            transaction.shutdownNow()
            query.awaitTermination(5, TimeUnit.SECONDS)
            transaction.awaitTermination(5, TimeUnit.SECONDS)
            key.fill(0)
            tempRoot.deleteRecursively()
        }
    }

    private data class SyntheticModelFixture(
        val audit: AuditedVoskArchive,
        val validZip: File,
        val payload: ByteArray,
    )

    private fun createSyntheticEnglishModel(tempRoot: File): SyntheticModelFixture {
        val payload = "tiny-audited-vosk-file".toByteArray()
        val zipBytes =
            ByteArrayOutputStream()
                .also { out ->
                    ZipOutputStream(out).use { zip ->
                        zip.putNextEntry(ZipEntry("${VoskPack.English.release}/conf/model.conf"))
                        zip.write(payload)
                        zip.closeEntry()
                    }
                }.toByteArray()
        val validZip = File(tempRoot, "valid.zip").apply { writeBytes(zipBytes) }
        val audit =
            AuditedVoskArchive(
                pack = VoskPack.English,
                bytes = zipBytes.size.toLong(),
                sha256 = sha256Hex(zipBytes),
                files = mapOf("conf/model.conf" to ApprovedModelFile(payload.size.toLong(), sha256Hex(payload))),
            )
        return SyntheticModelFixture(audit, validZip, payload)
    }

    private fun isolatedNoBackupContext(tempRoot: File): Pair<Context, File> {
        val isolatedNoBackupDir = File(tempRoot, "no-backup").apply { mkdirs() }
        val wrapped =
            object : ContextWrapper(context) {
                override fun getNoBackupFilesDir(): File = isolatedNoBackupDir
            }
        return wrapped to isolatedNoBackupDir
    }

    private fun snapshotModelRoot(root: File): List<String>? {
        if (!root.exists()) return null
        return root
            .walkTopDown()
            .filter { it != root }
            .map { file ->
                val rel = file.relativeTo(root).path
                val kind = if (file.isDirectory) "d" else "f:${file.length()}"
                "$rel:$kind"
            }.sorted()
            .toList()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
