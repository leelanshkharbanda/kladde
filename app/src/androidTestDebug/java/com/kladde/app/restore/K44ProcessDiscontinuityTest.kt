package com.kladde.app.restore

import android.app.KeyguardManager
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserHandle
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.backup.AndroidBackupCaptureBoundary
import com.kladde.app.backup.BackupOutcome
import com.kladde.app.backup.NewBackupDocument
import com.kladde.app.backup.RoomBackupSnapshot
import com.kladde.app.backup.VerifyBackup
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.importer.RestoreOutcome
import com.kladde.app.importer.RoomRestoreStage
import com.kladde.app.importer.ValidateRestore
import com.kladde.app.inbox.AndroidCaptureInboxHost
import com.kladde.app.vault.AndroidDeviceCredential
import com.kladde.app.vault.AndroidKeystoreKeyWrapper
import com.kladde.app.vault.AuthResult
import com.kladde.app.vault.DeviceCredentialStatus
import com.kladde.app.vault.FileVaultMetadataStore
import com.kladde.app.vault.VaultController
import com.kladde.app.vault.VaultFixtureActivity
import com.kladde.app.vault.VaultSession
import com.kladde.app.vault.VaultState
import com.kladde.app.vault.WrappedVaultMetadata
import com.kladde.app.vault.publishMetadataFile
import com.kladde.app.vault.syncDirectory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class K44ProcessDiscontinuityTest {
    @Test fun reachDurableBoundary() =
        runFixture { phase, root, activity ->
            check(root.mkdir()) { "Each process pair needs a fresh synthetic run ID" }
            val source = Journal(File(root, "source"), activity, JournalRole.SOURCE)
            val target = Journal(File(root, "target"), activity, JournalRole.TARGET)
            val archive = File(root, "synthetic-backup.pgp")
            val importedId = source.writeArchive(archive)
            target.create()
            val previousId = target.publishEntry(PREVIOUS_BODY)
            val previous = checkNotNull(target.selection.selected())
            val admission =
                object : ReplacementAdmission {
                    override suspend fun readyCutoff(previous: WrappedVaultMetadata?): ReplacementCutoff? {
                        if (previous?.generationId != target.session.generationId) return null
                        val epoch =
                            AndroidCaptureInboxHost.prepareReplacement(target.context, target.db, target.session)
                                ?: return null
                        return ReplacementCutoff(target.session.generationId, epoch)
                    }

                    override suspend fun withExact(
                        cutoff: ReplacementCutoff,
                        publish: suspend () -> ReplacementResult,
                    ) = AndroidCaptureInboxHost.publishReplacement(target.context, cutoff.generationId, cutoff.captureRevision, publish)
                }
            val replacement =
                RestoreReplacement(
                    target.context,
                    target.selection,
                    target.keys,
                    admission,
                    publishPrepared = { expected, cutoff, commit ->
                        target.controller.whileQuiescedForReplacement(
                            expected,
                            publish = {
                                assertFalse(target.session.isOpen)
                                if (phase == Phase.PREPARED) target.waitForForceStop(root, phase, previous, previousId, importedId)
                                commit()
                            },
                            fence = { publish -> admission.withExact(cutoff, publish) },
                        )
                    },
                    reconcileSelected = { error("Cold recovery belongs in a new process") },
                    retire = target::retireScratchGeneration,
                )
            val staged =
                ValidateRestore({ RoomRestoreStage.open(target.context) }, 3..KladdeDatabase.CURRENT_VERSION)
                    .read(archive::inputStream, ARCHIVE_PASSWORD.toCharArray()) as RestoreOutcome.Preview
            staged.use {
                val review = checkNotNull(replacement.review(it))
                assertEquals(
                    ReplacementResult.SELECTED_AWAITING_COLD_OPEN,
                    replacement.install(review, { true }) { target.authenticate(StockStep.TARGET_REPLACE) },
                )
            }
            target.waitForForceStop(root, phase, previous, previousId, importedId)
        }

    @Test fun reopenInNewProcess() =
        runFixture { phase, root, activity ->
            val target = Journal(File(root, "target"), activity, JournalRole.TARGET)
            val witness = File(root, "boundary.txt").readLines()
            assertEquals(7, witness.size)
            assertEquals(phase.name, witness[0])
            assertNotEquals("Recovery must run in a different Android process", witness[1].toInt(), Process.myPid())
            val plan = checkNotNull(target.selection.plan())
            val previous = checkNotNull(plan.previous)
            assertEquals(witness[2], previous.generationId)
            assertEquals(witness[3], plan.candidate.generationId)
            assertFalse(plan.rollbackInProgress)
            val initial = if (phase == Phase.PREPARED) previous else plan.candidate
            assertEquals(initial, target.selection.selected())
            val initialized = target.controller.initialize()
            stockVaultState(StockStep.TARGET_REOPEN, "initialized", initialized)
            assertEquals(VaultState.Locked(initial.generationId), initialized)
            val oldDb = target.databaseFile(previous.generationId)
            val candidateDb = target.databaseFile(plan.candidate.generationId)
            assertTrue(oldDb.isFile && candidateDb.isFile)
            if (phase == Phase.MISSING) {
                val unavailable = File(candidateDb.parentFile, "${candidateDb.name}.fixture-unavailable")
                check(!unavailable.exists())
                Files.move(candidateDb.toPath(), unavailable.toPath(), ATOMIC_MOVE)
                syncDirectory(checkNotNull(candidateDb.parentFile).toPath())
                assertFalse(candidateDb.exists())
                assertEquals(plan.candidate, target.selection.selected())
            }
            val selected = if (phase == Phase.COMMITTED) plan.candidate else previous
            val expectedId = witness[if (phase == Phase.COMMITTED) 5 else 4]
            val expectedBody = if (phase == Phase.COMMITTED) IMPORTED_BODY else PREVIOUS_BODY
            val expectedRecovery =
                when (phase) {
                    Phase.PREPARED -> GenerationRecovery.KEPT_PREVIOUS
                    Phase.COMMITTED -> GenerationRecovery.RESTORED
                    Phase.MISSING -> GenerationRecovery.ROLLED_BACK
                }
            val unlockRequested = SystemClock.elapsedRealtimeNanos()
            var credentialReturned = 0L
            try {
                val result =
                    target.controller.unlock {
                        target.authenticate(StockStep.TARGET_REOPEN).also {
                            credentialReturned = SystemClock.elapsedRealtimeNanos()
                        }
                    }
                stockVaultState(StockStep.TARGET_REOPEN, "vaultResult", result)
                val opened = result as VaultState.Open
                val reopened = SystemClock.elapsedRealtimeNanos()
                assertTrue(
                    unlockRequested <= credentialReturned && credentialReturned <= target.recoveryFinishedNs &&
                        target.recoveryFinishedNs <= reopened,
                )
                assertEquals(expectedRecovery, target.recovered)
                assertEquals(selected.generationId, opened.session.generationId)
                assertEquals(selected, target.selection.selected())
                assertNull(target.selection.plan())
                assertEquals(
                    listOf(expectedId to expectedBody),
                    target.db
                        .entryDao()
                        .getFeedPage(2)
                        .map { it.id to it.body },
                )
                assertEquals(1, target.db.entryDao().countAll())
                assertTrue(target.databaseFile(selected.generationId).isFile)
                val retired = if (selected == previous) plan.candidate else previous
                assertFalse(target.databaseFile(retired.generationId).exists())
                assertFalse(target.keys.hasKey(retired.keystoreAlias))
                assertTrue(target.keys.hasKey(selected.keystoreAlias))
                report(
                    "K44_RECOVERED phase=$phase result=$expectedRecovery seedPid=${witness[1]} " +
                        "currentPid=${Process.myPid()} generation=${selected.generationId} entry=$expectedId " +
                        "boundaryNs=${witness[6]} unlockRequestedNs=$unlockRequested credentialReturnedNs=$credentialReturned " +
                        "recoveryFinishedNs=${target.recoveryFinishedNs} reopenedNs=$reopened",
                )
            } finally {
                target.controller.lock()
                target.controller.awaitClose()
            }
            target.keys.retireGeneration(selected.generationId)
            check(root.deleteRecursively())
        }

    @Test fun sourceCreateContinueIsVisibleAndWaitsForManualTap() {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("kladdeK44ContinueReadiness") == "disposable")
        val app = fixtureApp()
        assertNotEquals(UserHandle.getUserHandleForUid(0), Process.myUserHandle())
        assertEmptyFixture(app)

        ActivityScenario.launch(VaultFixtureActivity::class.java).use { scenario ->
            lateinit var activity: VaultFixtureActivity
            scenario.onActivity { activity = it }
            runBlocking {
                val step = StockStep.SOURCE_CREATE
                val screen = withContext(Dispatchers.Main.immediate) { renderStockContinue(activity, step) }
                val waiting = launch(Dispatchers.Main.immediate) { awaitStockContinue(activity, step, screen) }
                try {
                    val ready =
                        withTimeout(8_000) {
                            var observed: PromptReadiness? = null
                            while (observed == null) {
                                observed =
                                    withContext(Dispatchers.Main.immediate) {
                                        val state = activity.promptReadiness()
                                        if (state.ready && isOnlyVisibleContinue(screen)) state else null
                                    }
                                if (observed == null) delay(50)
                            }
                            checkNotNull(observed)
                        }
                    stockReadiness(step, "readinessConfirmed", ready)
                    delay(250)
                    assertFalse("The fixture opened the gate without a manual tap", waiting.isCompleted)
                    withContext(Dispatchers.Main.immediate) {
                        assertTrue(activity.promptReadiness().ready && isOnlyVisibleContinue(screen))
                    }
                } finally {
                    waiting.cancelAndJoin()
                }
                withContext(Dispatchers.Main.immediate) {
                    assertFalse(screen.button.isEnabled)
                    assertFalse(screen.button.hasOnClickListeners())
                }
                assertTrue(waiting.isCancelled)
            }
        }
        assertEmptyFixture(app)
        stockStatus(
            "step=SOURCE_CREATE event=readinessPassed title=\"Create synthetic source journal\" " +
                "action=\"Continue\" visibleButtons=1 awaitedManualTap=true",
        )
    }

    private fun isOnlyVisibleContinue(screen: StockContinueScreen): Boolean {
        val visible =
            (0 until screen.root.childCount)
                .map(screen.root::getChildAt)
                .filter { it.isShown && it.getGlobalVisibleRect(Rect()) }
        return visible.filterIsInstance<Button>() == listOf(screen.button) &&
            screen.title in visible && screen.title.text.toString() == "Create synthetic source journal" &&
            screen.button.text.toString() == "Continue" && screen.button.isEnabled && screen.button.hasOnClickListeners()
    }

    private fun fixtureApp(): Context =
        instrumentation.targetContext.applicationContext.also { app ->
            assertEquals("com.kladde.app.debug", app.packageName)
            assertEquals(37, Build.VERSION.SDK_INT)
            assertEquals("ranchu", Build.HARDWARE)
        }

    private fun assertEmptyFixture(app: Context) {
        val actual = File(app.noBackupFilesDir, "vault/metadata.json")
        check(!actual.exists() && !File(actual.path + ".created").exists()) { "Requires an empty synthetic app profile" }
    }

    private fun runFixture(block: suspend (Phase, File, VaultFixtureActivity) -> Unit) {
        val arguments = InstrumentationRegistry.getArguments()
        assumeTrue(arguments.getString("kladdeK44ProcessFixture") == "disposable")
        val app = fixtureApp()
        assertEquals(DeviceCredentialStatus.AVAILABLE, AndroidDeviceCredential.status(app))
        assertEmptyFixture(app)
        val runId = checkNotNull(arguments.getString("kladdeK44ProcessRun"))
        require(UUID.fromString(runId).toString() == runId)
        val phase = Phase.valueOf(checkNotNull(arguments.getString("kladdeK44ProcessPhase")))
        val parent = File(app.noBackupFilesDir, "k44-process-fixtures").apply { mkdirs() }
        ActivityScenario.launch(VaultFixtureActivity::class.java).use { scenario ->
            lateinit var activity: VaultFixtureActivity
            scenario.onActivity { activity = it }
            runBlocking(Dispatchers.IO) { withTimeout(180_000) { block(phase, File(parent, runId), activity) } }
        }
    }

    private enum class Phase { PREPARED, COMMITTED, MISSING }

    private enum class JournalRole { SOURCE, TARGET }

    private enum class StockStep(
        val label: String,
    ) {
        SOURCE_CREATE("Create synthetic source journal"),
        TARGET_CREATE("Create synthetic target journal"),
        TARGET_REPLACE("Confirm synthetic target replacement"),
        TARGET_REOPEN("Reopen synthetic target journal"),
    }

    private data class PromptReadiness(
        val resumed: Boolean,
        val focused: Boolean,
        val interactive: Boolean,
        val keyguardClear: Boolean,
    ) {
        val ready get() = resumed && focused && interactive && keyguardClear
    }

    private fun VaultFixtureActivity.promptReadiness() =
        PromptReadiness(
            resumed = !isFinishing && !isDestroyed && lifecycle.currentState == Lifecycle.State.RESUMED,
            focused = hasWindowFocus(),
            interactive = getSystemService(PowerManager::class.java)?.isInteractive == true,
            keyguardClear = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false,
        )

    private data class StockContinueScreen(
        val root: LinearLayout,
        val title: TextView,
        val status: TextView,
        val button: Button,
    )

    private fun renderStockContinue(
        activity: VaultFixtureActivity,
        step: StockStep,
    ): StockContinueScreen {
        val title =
            TextView(activity).apply {
                text = step.label
                textSize = 22f
                gravity = Gravity.CENTER
            }
        val status =
            TextView(activity).apply {
                text = "Tap Continue to open Android confirmation."
                gravity = Gravity.CENTER
            }
        val button = Button(activity).apply { text = "Continue" }
        val layout =
            LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                addView(title)
                addView(status)
                addView(button)
            }
        activity.setContentView(layout)
        return StockContinueScreen(layout, title, status, button)
    }

    private suspend fun awaitStockContinue(
        activity: VaultFixtureActivity,
        step: StockStep,
        screen: StockContinueScreen,
    ) {
        stockReadiness(step, "waitingForTap", activity.promptReadiness())
        try {
            while (true) {
                val tap = CompletableDeferred<Unit>()
                screen.button.isEnabled = true
                screen.button.setOnClickListener {
                    val atTap = activity.promptReadiness()
                    stockReadiness(step, "tap", atTap)
                    if (atTap.ready) {
                        screen.button.isEnabled = false
                        tap.complete(Unit)
                    } else {
                        screen.status.text = "Return to this visible test window, then tap Continue."
                    }
                }
                tap.await()
                val atRequest = activity.promptReadiness()
                stockReadiness(step, "beforeRequest", atRequest)
                if (atRequest.ready) return
                screen.status.text = "Return to this visible test window, then tap Continue."
            }
        } finally {
            screen.button.setOnClickListener(null)
            screen.button.isEnabled = false
        }
    }

    private suspend fun stockAuthenticate(
        activity: VaultFixtureActivity,
        step: StockStep,
    ): AuthResult =
        withContext(Dispatchers.Main.immediate) {
            val screen = renderStockContinue(activity, step)
            awaitStockContinue(activity, step, screen)
            screen.status.text = "Waiting for Android confirmation."
            val result =
                AndroidDeviceCredential.authenticate(
                    activity,
                    "Kladde K44 process fixture",
                    "Confirm the disposable Android profile",
                )
            val name =
                when (result) {
                    AuthResult.Success -> "SUCCESS"
                    AuthResult.Cancelled -> "CANCELLED"
                    AuthResult.NoCredential -> "NO_CREDENTIAL"
                    AuthResult.Failed -> "FAILED"
                }
            stockStatus("step=${step.name} event=authResult result=$name")
            result
        }

    private fun stockReadiness(
        step: StockStep,
        event: String,
        state: PromptReadiness,
    ) {
        stockStatus(
            "step=${step.name} event=$event resumed=${state.resumed} focused=${state.focused} " +
                "interactive=${state.interactive} keyguardClear=${state.keyguardClear}",
        )
    }

    private fun stockVaultState(
        step: StockStep,
        event: String,
        state: VaultState,
    ) {
        val (kind, reason) =
            when (state) {
                VaultState.New -> "NEW" to "NONE"
                is VaultState.Opening -> "OPENING" to "NONE"
                is VaultState.Open -> "OPEN" to "NONE"
                is VaultState.Locked -> "LOCKED" to (state.lastError?.name ?: "NONE")
                is VaultState.RecoveryRequired -> "RECOVERY_REQUIRED" to state.reason.name
            }
        stockStatus("step=${step.name} event=$event state=$kind reason=$reason")
    }

    private fun stockStatus(line: String) {
        instrumentation.sendStatus(2, Bundle().apply { putString("stream", "\nK44_STOCK $line\n") })
    }

    private inner class Journal(
        dir: File,
        private val activity: VaultFixtureActivity,
        private val role: JournalRole,
    ) {
        val context =
            object : ContextWrapper(activity.applicationContext) {
                override fun getApplicationContext(): Context = this

                override fun getNoBackupFilesDir() = File(dir, "private").apply { mkdirs() }

                override fun getDatabasePath(name: String) = File(File(dir, "db").apply { mkdirs() }, name)

                override fun deleteDatabase(name: String) = SQLiteDatabase.deleteDatabase(getDatabasePath(name))

                override fun getSharedPreferences(
                    name: String,
                    mode: Int,
                ) = super.getSharedPreferences("k44-process-fixture-$name", mode)
            }
        val keys = AndroidKeystoreKeyWrapper()
        private val metadataRoot = File(context.noBackupFilesDir, "vault")
        private val metadata = FileVaultMetadataStore(File(metadataRoot, "metadata.json"))
        val selection = FileGenerationSelection(metadataRoot, metadata)
        lateinit var db: KladdeDatabase
            private set
        lateinit var session: VaultSession
            private set
        var recovered: GenerationRecovery? = null
            private set
        var recoveryFinishedNs: Long = 0
            private set

        private lateinit var recovery: AndroidRestoreCoordinator
        val controller =
            VaultController(
                metadataStore = metadata,
                keyWrapper = keys,
                credentialStatusProvider = { AndroidDeviceCredential.status(activity) },
                afterAuthenticatedExistingSelection = {
                    recovery.verifyAfterDeviceAuthentication {}.also {
                        recovered = it
                        recoveryFinishedNs = SystemClock.elapsedRealtimeNanos()
                    } != GenerationRecovery.NEEDS_RECOVERY
                },
                openGeneration = { opened, mode ->
                    stockStatus("role=${role.name} event=roomOpenStart mode=${mode.name}")
                    db = KladdeDatabaseFactory.openForSession(context, opened, mode)
                    session = opened
                    stockStatus("role=${role.name} event=roomOpenDone mode=${mode.name}")
                },
            )

        init {
            recovery = AndroidRestoreCoordinator(context, keys, metadata, { controller }, { null })
        }

        suspend fun authenticate(step: StockStep): AuthResult = stockAuthenticate(activity, step)

        suspend fun create() {
            val step = if (role == JournalRole.SOURCE) StockStep.SOURCE_CREATE else StockStep.TARGET_CREATE
            val initialized = controller.initialize()
            stockVaultState(step, "initialized", initialized)
            assertEquals(VaultState.New, initialized)
            val created = controller.createVault { authenticate(step) }
            stockVaultState(step, "vaultResult", created)
            assertTrue(created is VaultState.Open)
        }

        suspend fun publishEntry(body: String): String {
            val entries = EntriesRepository(db)
            val draft = checkNotNull(entries.begin(DraftSlot.New))
            val saved = checkNotNull(entries.autosave(draft.stamp.id, draft.stamp.revision + 1, draft.payload.copy(body = body)))
            return (entries.publish(saved.stamp) as PublishResult.Published).entryId
        }

        suspend fun writeArchive(archive: File): String {
            create()
            val generation = session.generationId
            return try {
                val id = publishEntry(IMPORTED_BODY)
                val capture = AndroidBackupCaptureBoundary(context, db, session, { null }, { null })
                val snapshot = RoomBackupSnapshot(db, session, capture) { 1_800_000_000_000L }
                val document =
                    object : NewBackupDocument {
                        override fun openNewOutput() = archive.outputStream()

                        override fun reopenInput() = archive.inputStream()
                    }
                assertEquals(
                    BackupOutcome.Verified(1_800_000_000_000L),
                    VerifyBackup(snapshot, { session.isOpen }) {}.write(document, ARCHIVE_PASSWORD.toCharArray()) {},
                )
                id
            } finally {
                controller.lock()
                controller.awaitClose()
                keys.retireGeneration(generation)
            }
        }

        fun databaseFile(generation: String) = context.getDatabasePath(KladdeDatabase.fileNameForGeneration(generation))

        fun retireScratchGeneration(metadata: WrappedVaultMetadata) {
            check(selection.selected() != metadata)
            context.deleteDatabase(KladdeDatabase.fileNameForGeneration(metadata.generationId))
            check(!databaseFile(metadata.generationId).exists())
            keys.retireGeneration(metadata.generationId)
        }

        suspend fun waitForForceStop(
            root: File,
            phase: Phase,
            previous: WrappedVaultMetadata,
            previousId: String,
            importedId: String,
        ): Nothing {
            val plan = checkNotNull(selection.plan())
            assertEquals(previous, plan.previous)
            assertNotEquals(previousId, importedId)
            assertEquals(if (phase == Phase.PREPARED) previous else plan.candidate, selection.selected())
            assertTrue(databaseFile(previous.generationId).isFile && databaseFile(plan.candidate.generationId).isFile)
            assertFalse(session.isOpen)
            val boundaryNs = SystemClock.elapsedRealtimeNanos()
            val witness =
                listOf(phase.name, Process.myPid(), previous.generationId, plan.candidate.generationId, previousId, importedId, boundaryNs)
            publishMetadataFile(File(root, "boundary.txt").toPath(), witness.joinToString("\n").encodeToByteArray())
            report("K44_FORCE_STOP_READY phase=$phase pid=${Process.myPid()} boundaryNs=$boundaryNs")
            awaitCancellation()
        }
    }

    private companion object {
        const val PREVIOUS_BODY = "K44 synthetic previous journal"
        const val IMPORTED_BODY = "K44 synthetic selected journal"
        const val ARCHIVE_PASSWORD = "K44 disposable process fixture archive"
        val instrumentation get() = InstrumentationRegistry.getInstrumentation()

        fun report(line: String) {
            instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$line\n") })
        }
    }
}
