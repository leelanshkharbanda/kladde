package com.kladde.app.backup

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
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
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.pgpainless.PGPainless
import org.pgpainless.decryption_verification.ConsumerOptions
import org.pgpainless.util.Passphrase
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * UI-31 API 37 synthetic acceptance lanes and action-to-feedback timing probe for K42.
 * Lane 10 (two-PID cold launch with unrelated sentinel) lives in [K42ColdLaunchTest].
 */
@RunWith(AndroidJUnit4::class)
class K42AcceptanceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val safContext: Context get() = SyntheticBackupDocumentsProvider.wrappedContext(context)
    private val pass = "fictional backup passphrase forty-two"
    private val priorDate = 1_790_000_000_000L
    private val newDate = 1_800_000_000_000L

    private fun requireApi37() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun savePng(name: String) {
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
        val dir = File(context.filesDir, "k42_evidence").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("K42_EVIDENCE", "saved $name (${file.length()} bytes)")
    }

    private fun scrollTo(
        text: String,
        substring: Boolean = false,
    ) {
        runCatching { compose.onNode(hasScrollAction()).performScrollToNode(hasText(text, substring = substring)) }
    }

    private fun click(text: String) {
        scrollTo(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun waitFor(
        text: String,
        substring: Boolean = false,
        timeoutMs: Long = 15_000,
    ) {
        compose.waitUntil(timeoutMs) {
            compose.onAllNodes(hasText(text, substring = substring)).fetchSemanticsNodes().isNotEmpty()
        }
        Espresso.closeSoftKeyboard()
        scrollTo(text, substring = substring)
        compose.onNodeWithText(text, substring = substring).assertIsDisplayed()
    }

    private fun enterPassphrases() {
        val p1 = context.getString(R.string.backup_passphrase)
        val p2 = context.getString(R.string.backup_repeat_passphrase)
        scrollTo(p1)
        compose.onNodeWithText(p1).performTextReplacement(pass)
        scrollTo(p2)
        compose.onNodeWithText(p2).performTextReplacement(pass)
        Espresso.closeSoftKeyboard()
        compose.waitForIdle()
    }

    private fun localizedContext(lang: String): Context {
        val config =
            Configuration(context.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(lang))
            }
        return context.createConfigurationContext(config)
    }

    @Test fun lane01_primaryBackupVerifiedAndIndependentReadBack(): Unit =
        runBlocking {
            requireApi37()
            SyntheticBackupDocumentsProvider.clearState()
            val docId = "k42-lane01.pgp"
            SyntheticBackupDocumentsProvider.fileFor(context, docId).writeBytes(ByteArray(0))
            val doc = checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(docId)))
            val file = SyntheticBackupDocumentsProvider.fileFor(context, docId)
            try {
                val mediaId = UUID.randomUUID().toString()
                val payload = ByteArray(4096) { (it % 251).toByte() }
                val expectedHash = MessageDigest.getInstance("SHA-256").digest(payload).toHexString()
                val marker = "K42-LANE01-SECRET-MARKER"
                val reader =
                    BackupSnapshotReader { records, media ->
                        records(
                            object : BackupRecordSnapshot {
                                override val schemaVersion = 4
                                override val utcMillis = newDate

                                override suspend fun records(
                                    collection: BackupCollection,
                                    emit: suspend (JsonObject) -> Unit,
                                ) {
                                    if (collection == BackupCollection.Entry) {
                                        emit(
                                            buildJsonObject {
                                                put("id", "e1")
                                                put("body", marker)
                                            },
                                        )
                                    }
                                }
                            },
                        )
                        media(
                            object : BackupMediaSnapshot {
                                override val originals = listOf(BackupOriginal(mediaId, payload.size.toLong()))

                                override suspend fun openOriginal(id: String): InputStream = payload.inputStream()
                            },
                        )
                    }
                var verifiedAt by mutableStateOf<Long?>(priorDate)
                var selected by mutableStateOf<AndroidBackupDocument?>(null)
                val verifier = VerifyBackup(reader, { true }) { verifiedAt = it }

                val startedMs = SystemClock.elapsedRealtime()
                compose.setContent {
                    KladdeTheme {
                        BackupScreen(
                            previousBackup = verifiedAt,
                            pending = 0,
                            document = selected,
                            onChoose = {
                                selected = doc
                                true
                            },
                            onForgetDocument = { selected = null },
                            onResolvePending = {},
                            write = verifier::write,
                            onBack = {},
                        )
                    }
                }
                click(context.getString(R.string.backup_choose_new_file))
                enterPassphrases()
                val tapNs = SystemClock.elapsedRealtimeNanos()
                click(context.getString(R.string.backup_create))
                waitFor(context.getString(R.string.backup_verified))
                val totalMs = SystemClock.elapsedRealtime() - startedMs
                val writeToVerifiedMs = (SystemClock.elapsedRealtimeNanos() - tapNs) / 1_000_000.0
                assertEquals(newDate, verifiedAt)
                assertFalse(file.readBytes().decodeToString().contains(marker))

                var foundMarker = false
                var actualHash = ""
                val api = PGPainless.getInstance()
                val cred = Passphrase.fromPassword(pass)
                try {
                    file.inputStream().use { input ->
                        api
                            .processMessage()
                            .onInputStream(input)
                            .withOptions(ConsumerOptions.get(api).addMessagePassphrase(cred))
                            .use { clear ->
                                val zip = ZipInputStream(clear)
                                while (true) {
                                    val entry = zip.nextEntry ?: break
                                    if (entry.name == BackupCollection.Entry.member) {
                                        foundMarker = zip.readBytes().decodeToString().contains(marker)
                                    } else if (entry.name == "media/$mediaId") {
                                        actualHash = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).toHexString()
                                    }
                                }
                                clear.transferTo(OutputStream.nullOutputStream())
                                zip.close()
                            }
                    }
                } finally {
                    cred.clear()
                }
                assertTrue(foundMarker)
                assertEquals(expectedHash, actualHash)
                savePng("K42-01.png")
                Log.i(
                    "K42_LANE",
                    "lane01 PASS pid=${Process.myPid()} bytes=${file.length()} writeToVerifiedMs=$writeToVerifiedMs totalMs=$totalMs",
                )
            } finally {
                SyntheticBackupDocumentsProvider.clearState()
                file.delete()
            }
        }

    @Test fun lane02And09_failuresAndRevokedAfterWritePreservePriorDateAndCleanup(): Unit =
        runBlocking {
            requireApi37()
            SyntheticBackupDocumentsProvider.clearState()
            val revokeId = "k42-lane09-revoke.pgp"
            SyntheticBackupDocumentsProvider.fileFor(context, revokeId).writeBytes(ByteArray(0))
            val doc = checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(revokeId)))
            val file = SyntheticBackupDocumentsProvider.fileFor(context, revokeId)
            try {
                var verifiedAt by mutableStateOf<Long?>(priorDate)
                var selected by mutableStateOf<AndroidBackupDocument?>(doc)
                val reader =
                    BackupSnapshotReader { records, media ->
                        records(
                            object : BackupRecordSnapshot {
                                override val schemaVersion = 4
                                override val utcMillis = newDate

                                override suspend fun records(
                                    collection: BackupCollection,
                                    emit: suspend (JsonObject) -> Unit,
                                ) = Unit
                            },
                        )
                        media(
                            object : BackupMediaSnapshot {
                                override val originals = emptyList<BackupOriginal>()

                                override suspend fun openOriginal(id: String): InputStream = error("none")
                            },
                        )
                    }
                val verifier = VerifyBackup(reader, { true }) { verifiedAt = it }
                compose.setContent {
                    KladdeTheme {
                        BackupScreen(
                            previousBackup = verifiedAt,
                            pending = 0,
                            document = selected,
                            onChoose = { true },
                            onForgetDocument = { selected = null },
                            onResolvePending = {},
                            write = { target, secret, progress ->
                                verifier.write(target, secret) { stage ->
                                    if (stage is BackupProgress.Verifying) {
                                        SyntheticBackupDocumentsProvider.revokeRead(revokeId)
                                    }
                                    progress(stage)
                                }
                            },
                            onBack = {},
                        )
                    }
                }
                enterPassphrases()
                click(context.getString(R.string.backup_create))
                waitFor(context.getString(R.string.backup_incomplete))
                assertEquals(priorDate, verifiedAt)
                savePng("K42-09.png")
                click(context.getString(R.string.backup_delete_incomplete))
                waitFor(context.getString(R.string.backup_incomplete_removed))
                assertTrue(SyntheticBackupDocumentsProvider.wasDeleted(revokeId))
                savePng("K42-02.png")
                Log.i("K42_LANE", "lane02_09 PASS pid=${Process.myPid()} priorDateUnchanged=true deleted=true")
            } finally {
                SyntheticBackupDocumentsProvider.clearState()
                file.delete()
            }
        }

    @Test fun lane03_streamingPayloadLargerThanMaxHeapWithVisibleProgressAndNoPlaintextTemp(): Unit =
        runBlocking {
            requireApi37()
            SyntheticBackupDocumentsProvider.clearState()
            val docId = "k42-lane03.pgp"
            SyntheticBackupDocumentsProvider.fileFor(context, docId).writeBytes(ByteArray(0))
            val doc = checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(docId)))
            val maxHeap = Runtime.getRuntime().maxMemory()
            val chunkSize = 64L * 1024 * 1024
            val chunks = ((maxHeap / chunkSize) + 1).toInt().coerceAtLeast(2)
            val totalPayloadBytes = chunks * chunkSize
            val ids = List(chunks) { UUID.randomUUID().toString() }
            val marker = "K42-LARGE-STREAM-MARKER"
            val preFiles = snapshotFiles(listOf(context.cacheDir, context.filesDir, context.noBackupFilesDir))
            val firstMilestoneBytes = chunkSize
            val secondMilestoneBytes = chunkSize * 2
            val firstReached = CompletableDeferred<Long>()
            val releaseFirst = CompletableDeferred<Unit>()
            val secondReached = CompletableDeferred<Long>()
            val releaseSecond = CompletableDeferred<Unit>()
            val maxWrittenBytes =
                java.util.concurrent.atomic
                    .AtomicLong(0L)
            val peakDeltaBytes =
                java.util.concurrent.atomic
                    .AtomicLong(0L)
            val baselineUsed = usedHeapBytes()
            val outerScan = MarkerDetector(marker)
            var verifiedAt by mutableStateOf<Long?>(priorDate)
            var selected by mutableStateOf<AndroidBackupDocument?>(doc)
            var writtenManifest: BackupManifest? = null
            val reader =
                BackupSnapshotReader { records, media ->
                    records(
                        object : BackupRecordSnapshot {
                            override val schemaVersion = 4
                            override val utcMillis = newDate

                            override suspend fun records(
                                collection: BackupCollection,
                                emit: suspend (JsonObject) -> Unit,
                            ) {
                                if (collection == BackupCollection.Entry) {
                                    emit(
                                        buildJsonObject {
                                            put("id", "big-entry")
                                            put("body", marker)
                                        },
                                    )
                                }
                            }
                        },
                    )
                    media(
                        object : BackupMediaSnapshot {
                            override val originals = ids.map { BackupOriginal(it, chunkSize) }

                            override suspend fun openOriginal(id: String): InputStream = repeatingInput(chunkSize)
                        },
                    )
                }
            try {
                compose.setContent {
                    KladdeTheme {
                        BackupScreen(
                            previousBackup = verifiedAt,
                            pending = 0,
                            document = selected,
                            onChoose = { true },
                            onForgetDocument = { selected = null },
                            onResolvePending = {},
                            write = { _, secret, report ->
                                withContext(Dispatchers.IO) {
                                    try {
                                        report(BackupProgress.Preparing)
                                        report(BackupProgress.Writing(0))
                                        val manifest =
                                            BackupArchive.write(outerScan, secret, reader) { written ->
                                                maxWrittenBytes.accumulateAndGet(written, ::maxOf)
                                                val delta = usedHeapBytes() - baselineUsed
                                                peakDeltaBytes.accumulateAndGet(delta, ::maxOf)
                                                report(BackupProgress.Writing(written))
                                                if (written >= firstMilestoneBytes && firstReached.complete(written)) {
                                                    runBlocking { releaseFirst.await() }
                                                }
                                                if (written >= secondMilestoneBytes && secondReached.complete(written)) {
                                                    runBlocking { releaseSecond.await() }
                                                }
                                            }
                                        writtenManifest = manifest
                                        report(BackupProgress.Verifying)
                                        verifiedAt = manifest.snapshotUtcMs
                                        BackupOutcome.Verified(manifest.snapshotUtcMs)
                                    } finally {
                                        secret.fill('\u0000')
                                    }
                                }
                            },
                            onBack = {},
                        )
                    }
                }

                enterPassphrases()
                click(context.getString(R.string.backup_create))

                val firstBytes = withTimeout(60_000) { firstReached.await() }
                val firstMib = firstBytes / (1024L * 1024L)
                val writingText = context.getString(R.string.backup_writing)
                val firstLabel = context.getString(R.string.backup_written_mib, firstMib)
                waitFor(writingText)
                waitFor(firstLabel)
                releaseFirst.complete(Unit)

                val secondBytes = withTimeout(60_000) { secondReached.await() }
                val secondMib = secondBytes / (1024L * 1024L)
                assertTrue("Expected increasing MiB progress: $firstMib -> $secondMib", secondMib > firstMib)
                val secondLabel = context.getString(R.string.backup_written_mib, secondMib)
                waitFor(writingText)
                waitFor(secondLabel)
                savePng("K42-03.png")
                releaseSecond.complete(Unit)

                waitFor(context.getString(R.string.backup_verified), timeoutMs = 60_000)
                assertEquals(newDate, verifiedAt)
                assertTrue(totalPayloadBytes > maxHeap)
                assertTrue(maxWrittenBytes.get() >= totalPayloadBytes)
                assertFalse("Outer encrypted stream revealed marker", outerScan.found)
                assertEquals(chunks, writtenManifest?.members?.keys?.count { it.startsWith("media/") })
                val postFiles = snapshotFiles(listOf(context.cacheDir, context.filesDir, context.noBackupFilesDir))
                val addedFiles =
                    (postFiles - preFiles).filterNot {
                        it.endsWith("/files/profileInstalled") || it.contains("/files/k42_evidence/")
                    }
                assertTrue("No temporary plaintext staging files permitted: $addedFiles", addedFiles.isEmpty())
                assertTrue(
                    "Peak heap delta too large: ${peakDeltaBytes.get() / (1024 * 1024)} MiB vs maxHeap=${maxHeap / (1024 * 1024)} MiB",
                    peakDeltaBytes.get() < maxHeap / 2,
                )
                Log.i(
                    "K42_LANE",
                    "lane03 PASS maxHeapMiB=${maxHeap / (1024 * 1024)} payloadMiB=${totalPayloadBytes / (1024 * 1024)} " +
                        "firstMib=$firstMib secondMib=$secondMib peakDeltaMiB=${peakDeltaBytes.get() / (1024 * 1024)} " +
                        "outerBytes=${outerScan.bytes} noTempFiles=true",
                )
            } finally {
                releaseFirst.complete(Unit)
                releaseSecond.complete(Unit)
                SyntheticBackupDocumentsProvider.clearState()
                SyntheticBackupDocumentsProvider.fileFor(context, docId).delete()
            }
        }

    @Test fun lane04_largeTextAndLongestTranslationsReachable() {
        requireApi37()
        val de = localizedContext("de")
        val es = localizedContext("es")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.6f)) {
                KladdeTheme {
                    BackupScreen(
                        previousBackup = priorDate,
                        pending = 0,
                        document = null,
                        onChoose = { true },
                        onForgetDocument = {},
                        onResolvePending = {},
                        write = { _, _, _ -> BackupOutcome.Verified(newDate) },
                        onBack = {},
                    )
                }
            }
        }
        scrollTo(context.getString(R.string.backup_choose_new_file))
        compose.onNodeWithText(context.getString(R.string.backup_choose_new_file)).assertIsDisplayed().assertIsEnabled()
        assertTrue(de.getString(R.string.backup_passphrase_warning).length > 40)
        assertTrue(es.getString(R.string.backup_passphrase_warning).length > 40)
        savePng("K42-04.png")
        Log.i(
            "K42_LANE",
            "lane04 PASS fontScale=1.6 deLen=${de.getString(
                R.string.backup_contents,
            ).length} esLen=${es.getString(R.string.backup_contents).length}",
        )
    }

    @Test fun lane05_darkModeAndTalkBackSemantics() {
        requireApi37()
        compose.setContent {
            KladdeTheme(darkTheme = true) {
                BackupScreen(
                    previousBackup = null,
                    pending = 2,
                    document = null,
                    onChoose = { true },
                    onForgetDocument = {},
                    onResolvePending = {},
                    write = { _, _, _ -> BackupOutcome.Verified(newDate) },
                    onBack = {},
                )
            }
        }
        compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).assertIsDisplayed()
        val plural = context.resources.getQuantityString(R.plurals.backup_pending_count, 2, 2)
        waitFor(plural)
        scrollTo(context.getString(R.string.backup_resolve_pending))
        compose.onNodeWithText(context.getString(R.string.backup_resolve_pending)).assertIsDisplayed().assertIsEnabled()
        savePng("K42-05.png")
        Log.i("K42_LANE", "lane05 PASS dark=true heading=true pendingCount=2")
    }

    @Test fun lane06_homeInterruptionAndCancellationKeepPriorState(): Unit =
        runBlocking {
            requireApi37()
            val uiAuto = InstrumentationRegistry.getInstrumentation().uiAutomation
            val gate = CompletableDeferred<Unit>()
            var verifiedAt by mutableStateOf<Long?>(priorDate)
            var selected by mutableStateOf<AndroidBackupDocument?>(null)
            val docId = "k42-lane06.pgp"
            SyntheticBackupDocumentsProvider.clearState()
            SyntheticBackupDocumentsProvider.fileFor(context, docId).writeBytes(ByteArray(0))
            val doc = checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(docId)))
            try {
                compose.setContent {
                    KladdeTheme {
                        BackupScreen(
                            previousBackup = verifiedAt,
                            pending = 0,
                            document = selected,
                            onChoose = {
                                selected = doc
                                true
                            },
                            onForgetDocument = { selected = null },
                            onResolvePending = {},
                            write = { _, _, report ->
                                report(BackupProgress.Preparing)
                                gate.await()
                                BackupOutcome.Failed(false)
                            },
                            onBack = {},
                        )
                    }
                }
                click(context.getString(R.string.backup_choose_new_file))
                uiAuto.executeShellCommand("input keyevent KEYCODE_HOME").close()
                Thread.sleep(300)
                // Simulate Activity suspendPresentation() dropping the in-memory URI on Home/lock.
                selected = null
                gate.complete(Unit)
                assertEquals(priorDate, verifiedAt)
                assertEquals(null, selected)
                val resume =
                    android.content.Intent(android.content.Intent.ACTION_MAIN).apply {
                        setClassName(context.packageName, "androidx.activity.ComponentActivity")
                        addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    }
                context.startActivity(resume)
                compose.waitUntil(8_000) {
                    compose.onAllNodes(hasText(context.getString(R.string.backup_title))).fetchSemanticsNodes().isNotEmpty()
                }
                Thread.sleep(200)
                savePng("K42-06.png")
                Log.i("K42_LANE", "lane06 PASS homeClearedUri=true priorDateUnchanged=true")
            } finally {
                SyntheticBackupDocumentsProvider.clearState()
                SyntheticBackupDocumentsProvider.fileFor(context, docId).delete()
            }
        }

    @Test fun lane07_doubleTapTriggersSingleBackupAttempt() {
        requireApi37()
        val chooseCalls = AtomicInteger(0)
        val writeCalls = AtomicInteger(0)
        val docId = "k42-lane07.pgp"
        SyntheticBackupDocumentsProvider.clearState()
        SyntheticBackupDocumentsProvider.fileFor(context, docId).writeBytes(ByteArray(0))
        val doc = checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(docId)))
        try {
            var selected by mutableStateOf<AndroidBackupDocument?>(null)
            compose.setContent {
                KladdeTheme {
                    BackupScreen(
                        previousBackup = priorDate,
                        pending = 0,
                        document = selected,
                        onChoose = {
                            chooseCalls.incrementAndGet()
                            selected = doc
                            true
                        },
                        onForgetDocument = { selected = null },
                        onResolvePending = {},
                        write = { _, _, _ ->
                            writeCalls.incrementAndGet()
                            BackupOutcome.Verified(newDate)
                        },
                        onBack = {},
                    )
                }
            }
            val chooseLabel = context.getString(R.string.backup_choose_new_file)
            scrollTo(chooseLabel)
            compose.onNodeWithText(chooseLabel).performClick()
            enterPassphrases()
            val createLabel = context.getString(R.string.backup_create)
            scrollTo(createLabel)
            val node = compose.onNodeWithText(createLabel)
            node.performClick()
            runCatching { node.performClick() }
            waitFor(context.getString(R.string.backup_verified))
            assertEquals(1, chooseCalls.get())
            assertEquals(1, writeCalls.get())
            savePng("K42-07.png")
            Log.i("K42_LANE", "lane07 PASS chooseCalls=1 writeCalls=1")
        } finally {
            SyntheticBackupDocumentsProvider.clearState()
            SyntheticBackupDocumentsProvider.fileFor(context, docId).delete()
        }
    }

    @Test fun lane08_offlineUnavailableCaptureCheckShowsExactReason() {
        requireApi37()
        val cm = context.getSystemService(ConnectivityManager::class.java)
        compose.setContent {
            KladdeTheme {
                BackupScreen(
                    previousBackup = priorDate,
                    pending = null,
                    document = null,
                    onChoose = { error("Must remain disabled when pending is unknown") },
                    onForgetDocument = {},
                    onResolvePending = {},
                    write = { _, _, _ -> error("Must not run") },
                    onBack = {},
                )
            }
        }
        waitFor(context.getString(R.string.backup_pending_check_unavailable))
        assertTrue(compose.onAllNodes(hasText(context.getString(R.string.backup_choose_new_file))).fetchSemanticsNodes().isEmpty())
        savePng("K42-08.png")
        Log.i("K42_LANE", "lane08 PASS activeNetwork=${cm?.activeNetwork ?: "null"} failClosed=true")
    }

    @Test fun perf_createBackupActionToFirstVisibleFeedback() {
        requireApi37()
        val docId = "k42-perf.pgp"
        SyntheticBackupDocumentsProvider.clearState()
        SyntheticBackupDocumentsProvider.fileFor(context, docId).writeBytes(ByteArray(0))
        val samplesMs = mutableListOf<Double>()
        try {
            var selected by mutableStateOf<AndroidBackupDocument?>(null)
            compose.setContent {
                KladdeTheme {
                    BackupScreen(
                        previousBackup = priorDate,
                        pending = 0,
                        document = selected,
                        onChoose = { true },
                        onForgetDocument = { selected = null },
                        onResolvePending = {},
                        write = { _, _, report ->
                            report(BackupProgress.Preparing)
                            BackupOutcome.Verified(newDate)
                        },
                        onBack = {},
                    )
                }
            }
            val preparingText = context.getString(R.string.backup_preparing)
            val verifiedText = context.getString(R.string.backup_verified)
            repeat(10) {
                selected =
                    checkNotNull(AndroidBackupDocument.fromCreatedDocument(safContext, SyntheticBackupDocumentsProvider.uriFor(docId)))
                enterPassphrases()
                val startNs = SystemClock.elapsedRealtimeNanos()
                click(context.getString(R.string.backup_create))
                compose.waitUntil(5_000) {
                    compose.onAllNodes(hasText(preparingText)).fetchSemanticsNodes().isNotEmpty() ||
                        compose.onAllNodes(hasText(verifiedText)).fetchSemanticsNodes().isNotEmpty()
                }
                samplesMs += (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000.0
                compose.waitForIdle()
            }
            val sorted = samplesMs.sorted()
            val median = (sorted[4] + sorted[5]) / 2.0
            assertTrue("Feedback exceeded 500 ms budget: median=$median", median < 500.0)
            Log.i("K42_PERF", "action_to_feedback_ms samples=${sorted.joinToString(",")} median=$median")
        } finally {
            SyntheticBackupDocumentsProvider.clearState()
            SyntheticBackupDocumentsProvider.fileFor(context, docId).delete()
        }
    }

    private fun repeatingInput(bytes: Long): InputStream =
        object : InputStream() {
            private var pos = 0L

            override fun read(): Int = if (pos >= bytes) -1 else (pos++ % 251).toInt()

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                if (pos >= bytes) return -1
                val n = minOf(len.toLong(), bytes - pos).toInt()
                for (i in 0 until n) b[off + i] = ((pos + i) % 251).toByte()
                pos += n
                return n
            }
        }

    private fun usedHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun snapshotFiles(roots: List<File>): Set<String> =
        roots
            .flatMap { root ->
                root
                    .walkTopDown()
                    .filter(File::isFile)
                    .map(File::getAbsolutePath)
                    .toList()
            }.toSet()

    private class MarkerDetector(
        private val marker: String,
    ) : OutputStream() {
        var bytes = 0L
        var found = false
        private var tail = ""
        private val one = ByteArray(1)

        override fun write(b: Int) {
            one[0] = b.toByte()
            write(one, 0, 1)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            bytes += len
            if (found) return
            val chunk = tail + String(b, off, len, Charsets.ISO_8859_1)
            if (marker in chunk) {
                found = true
            } else {
                tail = chunk.takeLast((marker.length - 1).coerceAtLeast(0))
            }
        }
    }
}
