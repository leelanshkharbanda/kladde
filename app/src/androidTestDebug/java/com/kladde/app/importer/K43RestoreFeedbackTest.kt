package com.kladde.app.importer

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.backup.BackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.SyntheticBackupDocumentsProvider
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

@RunWith(AndroidJUnit4::class)
class K43RestoreFeedbackTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun validateTapDrawsFeedbackAndCompletesARealPreview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assumeTrue(InstrumentationRegistry.getArguments().getString("k43FeedbackOptIn") == "true")
        val app = ApplicationProvider.getApplicationContext<Context>()
        check(
            Build.VERSION.SDK_INT == 37 && Build.PRODUCT.startsWith("sdk_") &&
                app.packageName == "com.kladde.app.debug" &&
                (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )
        val root = Files.createTempDirectory(app.noBackupFilesDir.toPath(), "k43-feedback-").toFile()
        val target = FixtureContext(app, File(root, "target"))
        val source = FixtureContext(app, File(root, "source"))
        val documentId = "feedback-${UUID.randomUUID()}.pgp"
        val archive = SyntheticBackupDocumentsProvider.fileFor(target, documentId)
        val resolver = SyntheticBackupDocumentsProvider.wrappedContext(target)
        val document =
            checkNotNull(
                RestoreDocument.fromPicker(
                    resolver,
                    SyntheticBackupDocumentsProvider.uriFor(documentId),
                ),
            )
        val stages = File(target.noBackupFilesDir, "restore-staging-v1").apply { check(mkdirs()) }
        val stageObservedAt = AtomicLong()
        val observer =
            object : FileObserver(stages, FileObserver.CREATE) {
                override fun onEvent(
                    event: Int,
                    path: String?,
                ) {
                    if ((event and FileObserver.CREATE) != 0 && path?.startsWith("stage-") == true) {
                        stageObservedAt.compareAndSet(0, SystemClock.elapsedRealtimeNanos())
                    }
                }
            }
        val mounted = mutableStateOf(true)
        try {
            runBlocking { withTimeout(35_000) { prepareVerifiedArchive(source, archive) } }
            observer.startWatching()
            compose.setContent {
                CompositionLocalProvider(LocalContext provides target) {
                    KladdeTheme {
                        if (mounted.value) {
                            RestorePreviewScreen(
                                document,
                                choose = { false },
                                close = { mounted.value = false },
                                isCurrent = { mounted.value },
                            )
                        }
                    }
                }
            }
            val reading = app.getString(R.string.restore_inspect_reading)
            val verified = app.getString(R.string.restore_inspect_verified)
            compose.onNode(hasSetTextAction()).performTextReplacement(PHRASE)
            Espresso.closeSoftKeyboard()
            val validate = compose.onNodeWithText(app.getString(R.string.restore_inspect_validate))
            validate.performScrollTo().assertIsDisplayed()
            var inputAt = 0L
            validate.performTouchInput {
                inputAt = SystemClock.elapsedRealtimeNanos()
                click()
            }
            val feedback = hasText(reading) or hasText(verified)
            compose.waitUntil(10_000) { compose.onAllNodes(feedback).fetchSemanticsNodes().size == 1 }
            val node = compose.onNode(feedback).assertIsDisplayed()
            val state =
                node
                    .fetchSemanticsNode()
                    .config[SemanticsProperties.Text]
                    .single()
                    .text
            val recognizedAt = SystemClock.elapsedRealtimeNanos()
            val captureBegan = SystemClock.elapsedRealtimeNanos()
            val pixels = node.captureToImage()
            val copiedAt = SystemClock.elapsedRealtimeNanos()
            val map = pixels.toPixelMap()
            val background = map[0, 0]
            assertTrue(
                "Displayed feedback must have painted content",
                (0 until map.height).any { y -> (0 until map.width).any { x -> map[x, y] != background } },
            )

            compose.waitUntil(30_000) {
                compose.onAllNodes(hasText(verified)).fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithText(verified).assertIsDisplayed()
            val verifiedAt = SystemClock.elapsedRealtimeNanos()
            compose
                .onNodeWithText(app.resources.getQuantityString(R.plurals.restore_inspect_entries, 1, 1))
                .assertIsDisplayed()
            compose.waitUntil(2_000) { stageObservedAt.get() > 0L }
            assertTrue("A real validation must create its own stage after input", stageObservedAt.get() >= inputAt)
            compose.onNodeWithText(app.getString(R.string.action_close)).performScrollTo().performClick()
            compose.waitUntil(10_000) { stages.list()?.isEmpty() == true }

            val feedbackUpperBound = copiedAt - inputAt
            instrumentation.sendStatus(
                2,
                Bundle().apply {
                    putString(
                        "stream",
                        "\nK43_COMPONENT_FEEDBACK " +
                            "state=${if (state == reading) "READING" else "VERIFIED"} " +
                            "touchToSemanticsNs=${recognizedAt - inputAt} " +
                            "captureOverheadNs=${copiedAt - captureBegan} " +
                            "touchToPixelsUpperBoundNs=$feedbackUpperBound " +
                            "touchToStageCreateObservedNs=${stageObservedAt.get() - inputAt} " +
                            "touchToVerifiedVisibleNs=${verifiedAt - inputAt} " +
                            "budgetEvidence=${if (feedbackUpperBound <= 500_000_000L) "WITHIN" else "INCONCLUSIVE"} " +
                            "verifiedEntries=1 stageRemaining=0\n",
                    )
                },
            )
        } finally {
            compose.runOnUiThread { mounted.value = false }
            observer.stopWatching()
            // On a failed component check, never unlink a stage while its job still owns it.
            if (stages.list()?.isEmpty() == true) root.deleteRecursively()
        }
    }

    private suspend fun prepareVerifiedArchive(
        context: Context,
        path: File,
    ) {
        val key = ByteArray(32).also(SecureRandom()::nextBytes)
        val session =
            try {
                VaultSession(UUID.randomUUID().toString(), key)
            } finally {
                key.fill(0)
            }
        session.use {
            val db = KladdeDatabaseFactory.openForSession(context, it, VaultOpenMode.CREATE)
            val at = 1_709_287_200_000L
            db.entryDao().insert(
                EntryEntity(
                    UUID.randomUUID().toString(),
                    "K43 component synthetic entry",
                    at,
                    "UTC",
                    0,
                    "2024-03-01",
                    10 * 60,
                    createdMs = at,
                    updatedMs = at,
                ),
            )
            val capture =
                object : BackupCaptureBoundary {
                    override val pendingCount = MutableStateFlow<Int?>(0)

                    override suspend fun beginReadySnapshot() = Closeable {}

                    override suspend fun resolvePending() = Unit
                }
            val output =
                object : NewBackupDocument {
                    override fun openNewOutput() = path.outputStream()

                    override fun reopenInput() = path.inputStream()
                }
            val snapshot = RoomBackupSnapshot(db, it, capture) { at }
            assertEquals(
                BackupOutcome.Verified(at),
                VerifyBackup(snapshot, { it.isOpen }) {}.write(output, PHRASE.toCharArray()) {},
            )
        }
    }

    private class FixtureContext(
        base: Context,
        private val root: File,
    ) : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this

        override fun getNoBackupFilesDir() = File(root, "vault").apply { mkdirs() }

        override fun getDatabasePath(name: String) = File(File(root, "db").apply { mkdirs() }, name)
    }

    private companion object {
        const val PHRASE = "synthetic K43 component archive only"
    }
}
