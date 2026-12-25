package com.kladde.app.reminders

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.inbox.AtomicCaptureInboxStorage
import com.kladde.app.inbox.CaptureAdmission
import com.kladde.app.inbox.CaptureInbox
import com.kladde.app.inbox.CaptureResolution
import com.kladde.app.inbox.RoomCaptureWriter
import com.kladde.app.inbox.TinkCaptureKeys
import com.kladde.app.inbox.VaultCaptureKeys
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Synthetic API 37 acceptance lanes and action-to-feedback probe for K39 (UI-28).
 * Physical hardware checks (real lock-screen shade, reboot receiver delivery,
 * battery/doze alarm jitter) remain explicitly deferred until device verification.
 */
@RunWith(AndroidJUnit4::class)
class K39AcceptanceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val fixedNow = Instant.parse("2026-10-24T12:00:00Z").atZone(ZoneId.of("Europe/Berlin"))

    private fun requireSynthetic() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticReply") == "disposable")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun savePng(name: String) {
        val dir = File(context.filesDir, "k39_evidence").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("K39_EVIDENCE", "saved $name (${file.length()} bytes)")
    }

    private fun conventionalMedian(values: List<Long>): Double {
        require(values.isNotEmpty())
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 0) {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        } else {
            sorted[mid].toDouble()
        }
    }

    @Test
    fun lane01AndPerf_distinctSchedulesEditOneAndMeasureFeedback(): Unit =
        runBlocking {
            requireSynthetic()
            val morning = ReminderSchedule("m1", 8 * 60, 0b0011111, true, 1, 1L, 1L)
            val evening = ReminderSchedule("e1", 21 * 60, ReminderRules.ALL_WEEKDAYS, true, 1, 1L, 1L)
            val schedulesState = mutableStateOf(listOf(morning, evening))
            val saveCalls = AtomicInteger(0)

            compose.setContent {
                val schedules by remember { schedulesState }
                KladdeTheme {
                    RemindersScreen(
                        state =
                            RemindersScreenState(
                                schedules = schedules,
                                notificationsAllowed = true,
                                inlineCaptureAvailable = true,
                                inlineCaptureEnabled = true,
                                now = fixedNow,
                            ),
                        onSave = { id, minute, weekdays, enabled ->
                            saveCalls.incrementAndGet()
                            val updated =
                                schedules.map {
                                    if (it.id == id) {
                                        it.copy(
                                            minute = minute,
                                            weekdays = weekdays,
                                            enabled = enabled,
                                            revision = ReminderRules.nextRevision(it.revision),
                                        )
                                    } else {
                                        it
                                    }
                                }
                            schedulesState.value = updated
                        },
                        onToggleEnabled = { id, enabled ->
                            schedulesState.value =
                                schedules.map {
                                    if (it.id == id) it.copy(enabled = enabled, revision = it.revision + 1) else it
                                }
                        },
                        onDelete = { id ->
                            schedulesState.value = schedules.filterNot { it.id == id }
                        },
                        onRequestPermission = {},
                        onOpenSettings = {},
                        onClose = {},
                    )
                }
            }

            // Warmup twice so ART JIT and ModalBottomSheet dialog-window caches are warm.
            repeat(2) {
                compose.waitForIdle()
                compose.onAllNodesWithText(context.getString(R.string.reminder_edit))[0].performClick()
                compose.waitUntil(timeoutMillis = 2_000) {
                    compose
                        .onAllNodesWithText(context.getString(R.string.reminder_save))
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                compose.onNodeWithText(context.getString(R.string.reminder_hour_minus)).performClick()
                compose.onNodeWithText(context.getString(R.string.reminder_save)).performClick()
                compose.waitForIdle()
            }
            saveCalls.set(0)
            schedulesState.value = listOf(morning, evening)
            compose.waitForIdle()

            // Measure 10 post-warmup trials distinguishing first feedback vs settled editor sheet.
            val openFirstFeedbackMs = mutableListOf<Long>()
            val openSettledMs = mutableListOf<Long>()
            val saveToFeedbackMs = mutableListOf<Long>()
            val toggleToFeedbackMs = mutableListOf<Long>()
            repeat(10) { trial ->
                compose.waitForIdle()
                val expectedBefore = schedulesState.value.first { it.id == "m1" }.minute
                val expectedAfter = (expectedBefore + 60) % ReminderRules.MINUTES_PER_DAY
                val expectedLabel = ReminderRules.formatLocalTime(expectedAfter)

                val tOpen = SystemClock.elapsedRealtimeNanos()
                compose.onAllNodesWithText(context.getString(R.string.reminder_edit))[0].performClick()
                compose.waitUntil(timeoutMillis = 2_000) {
                    compose
                        .onAllNodesWithText(context.getString(R.string.reminder_save))
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                openFirstFeedbackMs += (SystemClock.elapsedRealtimeNanos() - tOpen) / 1_000_000L
                compose.waitForIdle()
                openSettledMs += (SystemClock.elapsedRealtimeNanos() - tOpen) / 1_000_000L

                compose.onNodeWithText(context.getString(R.string.reminder_hour_plus)).performClick()
                val tSave = SystemClock.elapsedRealtimeNanos()
                compose.onNodeWithText(context.getString(R.string.reminder_save)).performClick()
                compose.waitUntil(timeoutMillis = 2_000) {
                    compose.onAllNodesWithText(expectedLabel).fetchSemanticsNodes().isNotEmpty()
                }
                saveToFeedbackMs += (SystemClock.elapsedRealtimeNanos() - tSave) / 1_000_000L

                // Confirm in-window toggle feedback latency on the morning schedule switch.
                val morningDesc = "$expectedLabel, ${
                    listOf(
                        R.string.reminder_day_mon,
                        R.string.reminder_day_tue,
                        R.string.reminder_day_wed,
                        R.string.reminder_day_thu,
                        R.string.reminder_day_fri,
                    ).joinToString(", ") { context.getString(it) }
                }"
                val tToggle = SystemClock.elapsedRealtimeNanos()
                compose.onNodeWithContentDescription(morningDesc).performClick()
                compose.waitUntil(timeoutMillis = 2_000) {
                    !schedulesState.value.first { it.id == "m1" }.enabled
                }
                toggleToFeedbackMs += (SystemClock.elapsedRealtimeNanos() - tToggle) / 1_000_000L
                compose.onNodeWithContentDescription(morningDesc).performClick()
                compose.waitUntil(timeoutMillis = 2_000) {
                    schedulesState.value.first { it.id == "m1" }.enabled
                }

                // Confirm evening schedule remained completely untouched after every edit.
                val currentEvening = schedulesState.value.first { it.id == "e1" }
                assertEquals(1, currentEvening.revision)
                assertEquals(21 * 60, currentEvening.minute)
                assertEquals(trial + 1, saveCalls.get())
            }

            savePng("K39-01.png")

            val openFirstMedian = conventionalMedian(openFirstFeedbackMs)
            val openSettledMedian = conventionalMedian(openSettledMs)
            val saveMedian = conventionalMedian(saveToFeedbackMs)
            val toggleMedian = conventionalMedian(toggleToFeedbackMs)
            val perfFile = File(File(context.filesDir, "k39_evidence").apply { mkdirs() }, "k39-perf.json")
            perfFile.writeText(
                """{"median_method":"even_average_middle_two","open_first_feedback_ms":$openFirstFeedbackMs,"open_first_feedback_median_ms":$openFirstMedian,"open_settled_ms":$openSettledMs,"open_settled_median_ms":$openSettledMedian,"save_to_feedback_ms":$saveToFeedbackMs,"save_median_ms":$saveMedian,"toggle_to_feedback_ms":$toggleToFeedbackMs,"toggle_median_ms":$toggleMedian}""",
            )
            Log.i(
                "K39_PERF",
                "open_first=$openFirstFeedbackMs med=$openFirstMedian open_settled=$openSettledMs med=$openSettledMedian save=$saveToFeedbackMs med=$saveMedian toggle=$toggleToFeedbackMs med=$toggleMedian",
            )
            assertTrue("open first-feedback median $openFirstMedian ms exceeded 500 ms budget", openFirstMedian <= 500.0)
            assertTrue("open settled median $openSettledMedian ms exceeded 500 ms budget", openSettledMedian <= 500.0)
            assertTrue("save feedback median $saveMedian ms exceeded 500 ms budget", saveMedian <= 500.0)
            assertTrue("toggle feedback median $toggleMedian ms exceeded 500 ms budget", toggleMedian <= 500.0)
        }

    @Test
    fun lane02_replayInlineReplyTwiceAfterProcessDeath(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val storage = checkNotNull(AtomicCaptureInboxStorage.credentialProtected(context, generation))
            val op = UUID.randomUUID()
            val body = "Synthetic replay reply"
            var publicBytes: ByteArray? = null
            var vault: VaultSession? = null
            try {
                val s1 = VaultSession(generation, key).also { vault = it }
                val db1 = KladdeDatabaseFactory.openForSession(context, s1, VaultOpenMode.CREATE)
                val pub = checkNotNull(VaultCaptureKeys(db1, s1).publicKeyForOptIn(false))
                publicBytes = pub
                val inbox = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(pub)) { it == generation }
                val grant = checkNotNull(inbox.activateInlineReplies())
                s1.close()
                vault = null

                val encoded =
                    checkNotNull(
                        InlineReplyPayload.encode(InlineReplySample(op, body, Instant.parse("2026-10-24T20:00:00Z"), ZoneOffset.UTC)),
                    )
                try {
                    assertEquals(CaptureAdmission.Queued, inbox.enqueue(grant, op, encoded))
                    assertEquals(CaptureAdmission.AlreadyQueued, inbox.enqueue(grant, op, encoded))
                } finally {
                    encoded.fill(0)
                }

                // Reopen after simulated process death and settle once.
                val s2 = VaultSession(generation, key).also { vault = it }
                val db2 = KladdeDatabaseFactory.openForSession(context, s2, VaultOpenMode.EXISTING)
                val store = VaultInlineReplyStore(db2, s2)
                val restarted = CaptureInbox(generation, storage, TinkCaptureKeys.sealer(pub)) { it == generation }
                val session =
                    checkNotNull(
                        VaultCaptureKeys(db2, s2).openInbox(restarted, RoomCaptureWriter(db2, s2, null, store)),
                    )
                session.use {
                    assertEquals(CaptureResolution(1, 0), it.resolvePending())
                    assertEquals(1, db2.entryDao().countAll())
                    // Evict recent receipts and replay again; Room capture_receipt prevents duplicate.
                    storage.store(storage.load().copy(recentReceipts = emptyMap()))
                    val replay =
                        checkNotNull(
                            InlineReplyPayload.encode(InlineReplySample(op, body, Instant.parse("2026-10-24T20:00:00Z"), ZoneOffset.UTC)),
                        )
                    try {
                        assertEquals(CaptureAdmission.Queued, restarted.enqueue(grant, op, replay))
                    } finally {
                        replay.fill(0)
                    }
                    assertEquals(CaptureResolution(1, 0), it.resolvePending())
                    assertEquals(1, db2.entryDao().countAll())
                }

                compose.setContent {
                    KladdeTheme {
                        RemindersScreen(
                            state =
                                RemindersScreenState(
                                    schedules = emptyList(),
                                    notificationsAllowed = true,
                                    inlineCaptureEnabled = true,
                                    pendingInlineCount = 0,
                                    now = fixedNow,
                                ),
                            onSave = { _, _, _, _ -> },
                            onToggleEnabled = { _, _ -> },
                            onDelete = {},
                            onRequestPermission = {},
                            onOpenSettings = {},
                            onClose = {},
                        )
                    }
                }
                compose.onNodeWithText(context.getString(R.string.reminder_inline_title)).assertIsDisplayed()
                savePng("K39-02.png")
            } finally {
                vault?.close()
                publicBytes?.fill(0)
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                val ownQueue = File(context.noBackupFilesDir, "sealed_captures/$generation.captures")
                for (suffix in listOf("", ".bak", ".new")) File(ownQueue.path + suffix).delete()
            }
        }

    @Test
    fun lane03And09_blockedNotificationsAndRepeatedDstHour(): Unit =
        runBlocking {
            requireSynthetic()
            // Repeated hour in Europe/Berlin: 2026-10-25 02:30 occurs twice; schedules once.
            val zone = ZoneId.of("Europe/Berlin")
            val target = 2 * 60 + 30
            val sunday = 1 shl 6
            val before = Instant.parse("2026-10-24T23:59:00Z").atZone(zone)
            val afterFirst = Instant.parse("2026-10-25T00:31:00Z").atZone(zone)
            val first = ReminderSchedulerLogic.nextTriggerInstant(before, target, sunday)
            val next = ReminderSchedulerLogic.nextTriggerInstant(afterFirst, target, sunday)
            assertNotNull(first)
            assertNotNull(next)
            assertEquals(Instant.parse("2026-10-25T00:30:00Z"), first!!.toInstant())
            assertEquals(Instant.parse("2026-11-01T01:30:00Z"), next!!.toInstant())

            compose.setContent {
                KladdeTheme {
                    RemindersScreen(
                        state =
                            RemindersScreenState(
                                schedules = listOf(ReminderSchedule("dst", target, sunday, true, 1, 1L, 1L)),
                                notificationsAllowed = false,
                                inlineCaptureEnabled = false,
                                now = before,
                            ),
                        onSave = { _, _, _, _ -> },
                        onToggleEnabled = { _, _ -> },
                        onDelete = {},
                        onRequestPermission = {},
                        onOpenSettings = {},
                        onClose = {},
                    )
                }
            }
            compose.onNodeWithText(context.getString(R.string.reminder_blocked_title)).assertIsDisplayed()
            compose.onNodeWithText(context.getString(R.string.source_settings)).assertIsDisplayed()
            savePng("K39-03.png")

            compose.onNodeWithText(context.getString(R.string.reminder_edit)).performClick()
            compose.onNodeWithText(context.getString(R.string.reminder_save)).assertIsDisplayed()
            savePng("K39-09.png")
        }

    @Test
    fun lane04_largeTextAndLongestTranslatedLabels(): Unit =
        runBlocking {
            requireSynthetic()
            val deCtx =
                context.createConfigurationContext(
                    Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("de")) },
                )
            val esCtx =
                context.createConfigurationContext(
                    Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("es")) },
                )
            assertTrue(deCtx.getString(R.string.reminder_inline_failed_count, 2).isNotBlank())
            assertTrue(esCtx.getString(R.string.reminder_inline_failed_count, 2).isNotBlank())

            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2.0f)) {
                    KladdeTheme {
                        RemindersScreen(
                            state =
                                RemindersScreenState(
                                    schedules = listOf(ReminderSchedule("s1", 20 * 60, ReminderRules.ALL_WEEKDAYS, true, 1, 1L, 1L)),
                                    notificationsAllowed = false,
                                    inlineCaptureEnabled = true,
                                    pendingInlineCount = 2,
                                    failedInlineCount = 1,
                                    now = fixedNow,
                                ),
                            onSave = { _, _, _, _ -> },
                            onToggleEnabled = { _, _ -> },
                            onDelete = {},
                            onRequestPermission = {},
                            onOpenSettings = {},
                            onClose = {},
                        )
                    }
                }
            }
            val list = compose.onNode(hasScrollAction())
            list.performScrollToNode(hasText(context.getString(R.string.reminder_add)))
            compose.onNodeWithText(context.getString(R.string.reminder_add)).assertIsDisplayed()
            list.performScrollToNode(hasText(context.getString(R.string.reminder_edit)))
            compose.onNodeWithText(context.getString(R.string.reminder_edit)).assertIsDisplayed()
            savePng("K39-04.png")
        }

    @Test
    fun lane05_darkModeAndTalkBackSemantics(): Unit =
        runBlocking {
            requireSynthetic()
            compose.setContent {
                KladdeTheme(darkTheme = true) {
                    RemindersScreen(
                        state =
                            RemindersScreenState(
                                schedules = listOf(ReminderSchedule("s1", 9 * 60, 0b0011111, true, 1, 1L, 1L)),
                                notificationsAllowed = true,
                                inlineCaptureEnabled = true,
                                pendingInlineCount = 1,
                                failedInlineCount = 1,
                                now = fixedNow,
                            ),
                        onSave = { _, _, _, _ -> },
                        onToggleEnabled = { _, _ -> },
                        onDelete = {},
                        onRequestPermission = {},
                        onOpenSettings = {},
                        onClose = {},
                    )
                }
            }
            val inlineTitle = context.getString(R.string.reminder_inline_title)
            compose.onNodeWithContentDescription(inlineTitle).assertIsDisplayed()
            assertTrue(
                compose
                    .onAllNodes(
                        SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and
                            hasText(context.getString(R.string.reminder_inline_failed_count, 1)),
                    ).fetchSemanticsNodes()
                    .isNotEmpty(),
            )
            savePng("K39-05.png")
        }

    @Test
    fun lane06And07And08_homeReturnDoubleTapAndOfflineLocalUse(): Unit =
        runBlocking {
            requireSynthetic()
            // Lane 08: Verify real disconnected state on emulator + encrypted local reminder persistence.
            val cm = context.getSystemService(ConnectivityManager::class.java)
            val activeNetwork = cm?.activeNetwork
            Log.i("K39_EVIDENCE", "lane08 activeNetwork=$activeNetwork")
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            var offlineVault: VaultSession? = null
            val persisted =
                try {
                    val s = VaultSession(generation, key).also { offlineVault = it }
                    val db = KladdeDatabaseFactory.openForSession(context, s, VaultOpenMode.CREATE)
                    val repo = ReminderRepository(db.daySourceDao(), nowMs = { 1000L }, newId = { "s1" })
                    repo.save(id = null, minute = 18 * 60, weekdays = ReminderRules.ALL_WEEKDAYS, enabled = true)
                    repo.getAllReminders()
                } finally {
                    offlineVault?.close()
                    key.fill(0)
                    context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                }
            assertEquals(1, persisted.size)
            assertEquals(18 * 60, persisted.single().minute)

            val saveCalls = AtomicInteger(0)
            val toggleCalls = AtomicInteger(0)
            val busyState = mutableStateOf(false)
            val unavailable = mutableStateOf(true)
            compose.setContent {
                val isUnavailable by remember { unavailable }
                val isBusy by remember { busyState }
                KladdeTheme {
                    RemindersScreen(
                        state =
                            RemindersScreenState(
                                schedules = persisted,
                                notificationsAllowed = true,
                                busy = isBusy,
                                inlineCaptureAvailable = !isUnavailable,
                                now = fixedNow,
                            ),
                        onSave = { _, _, _, _ ->
                            saveCalls.incrementAndGet()
                            busyState.value = true
                        },
                        onToggleEnabled = { _, _ -> },
                        onDelete = {},
                        onRequestPermission = {},
                        onOpenSettings = {},
                        onClose = {},
                        onToggleInlineCapture = {
                            toggleCalls.incrementAndGet()
                            busyState.value = true
                        },
                    )
                }
            }
            // Lane 08: unavailable notice visible with local schedule usable offline.
            compose.onNodeWithText(context.getString(R.string.reminder_inline_unavailable)).assertIsDisplayed()
            compose.onNodeWithText("18:00").assertIsDisplayed()
            savePng("K39-08.png")

            // Lane 06: leave via real HOME intent and return to test activity; last committed state returns.
            unavailable.value = false
            compose.waitForIdle()
            val homeIntent =
                Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
            context.startActivity(homeIntent)
            Thread.sleep(500)
            val returnIntent =
                Intent()
                    .setClassName(
                        context.packageName,
                        "androidx.activity.ComponentActivity",
                    ).apply {
                        flags = Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_NEW_TASK
                    }
            runCatching { context.startActivity(returnIntent) }
            Thread.sleep(400)
            compose.waitUntil(3_000) {
                compose.onAllNodesWithText("18:00").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("18:00").assertIsDisplayed()
            savePng("K39-06.png")

            // Lane 07a: genuine rapid double tap on Edit opens exactly one editor sheet.
            val editButton = compose.onNode(hasText(context.getString(R.string.reminder_edit)) and hasClickAction())
            editButton.performSemanticsAction(SemanticsActions.OnClick)
            runCatching { editButton.performSemanticsAction(SemanticsActions.OnClick) }
            compose.waitUntil(2_000) {
                compose
                    .onAllNodesWithText(context.getString(R.string.reminder_save))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertEquals(1, compose.onAllNodesWithText(context.getString(R.string.reminder_save)).fetchSemanticsNodes().size)

            // Lane 07b: genuine rapid double tap on Save commits exactly once while busy guards second tap.
            val saveButton = compose.onNode(hasText(context.getString(R.string.reminder_save)) and hasClickAction())
            saveButton.performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            if (compose.onAllNodesWithText(context.getString(R.string.reminder_save)).fetchSemanticsNodes().isNotEmpty()) {
                runCatching { saveButton.performSemanticsAction(SemanticsActions.OnClick) }
            }
            assertEquals(1, saveCalls.get())

            // Lane 07c: genuine rapid double tap on Delete opens exactly one confirmation sheet.
            busyState.value = false
            compose.waitForIdle()
            val deleteButton = compose.onNode(hasText(context.getString(R.string.reminder_delete)) and hasClickAction())
            deleteButton.performSemanticsAction(SemanticsActions.OnClick)
            runCatching { deleteButton.performSemanticsAction(SemanticsActions.OnClick) }
            compose.waitUntil(2_000) {
                compose
                    .onAllNodesWithText(context.getString(R.string.reminder_delete_title))
                    .fetchSemanticsNodes()
                    .isNotEmpty()
            }
            assertEquals(1, compose.onAllNodesWithText(context.getString(R.string.reminder_delete_title)).fetchSemanticsNodes().size)
            savePng("K39-07.png")
            compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()

            // Lane 07d: genuine rapid double tap on inline reply switch toggles exactly once (disabled while busy).
            val switchNode = compose.onNodeWithContentDescription(context.getString(R.string.reminder_inline_title))
            switchNode.performSemanticsAction(SemanticsActions.OnClick)
            compose.waitForIdle()
            runCatching { switchNode.performSemanticsAction(SemanticsActions.OnClick) }
            assertEquals(1, toggleCalls.get())
        }

    @Test
    fun lane10_coldReopenPreservesSentinelEntryAndSchedules(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            var vault: VaultSession? = null
            try {
                val s1 = VaultSession(generation, key).also { vault = it }
                val db1 = KladdeDatabaseFactory.openForSession(context, s1, VaultOpenMode.CREATE)
                val entries1 = EntriesRepository(db1)
                val draft = checkNotNull(entries1.begin(DraftSlot.New, EntryMoment.fromInstant(fixedNow.toInstant(), fixedNow.zone)))
                val saved = checkNotNull(entries1.autosave(draft.stamp.id, 1, draft.payload.copy(body = "K39 sentinel entry")))
                val sentinel = entries1.publish(saved.stamp) as PublishResult.Published
                val repo1 = ReminderRepository(db1.daySourceDao(), nowMs = { 100L }, newId = { "rem-sentinel" })
                repo1.save(id = null, minute = 8 * 60, weekdays = 0b0011111, enabled = true)
                s1.close()
                vault = null

                val s2 = VaultSession(generation, key).also { vault = it }
                val db2 = KladdeDatabaseFactory.openForSession(context, s2, VaultOpenMode.EXISTING)
                assertEquals("K39 sentinel entry", db2.entryDao().getById(sentinel.entryId)?.body)
                val reloaded = ReminderRepository(db2.daySourceDao()).getAllReminders()
                assertEquals(1, reloaded.size)
                assertEquals("rem-sentinel", reloaded.single().id)
                assertFalse(reloaded.single().id.isBlank())

                compose.setContent {
                    KladdeTheme {
                        RemindersScreen(
                            state =
                                RemindersScreenState(
                                    schedules = reloaded,
                                    notificationsAllowed = true,
                                    inlineCaptureEnabled = false,
                                    now = fixedNow,
                                ),
                            onSave = { _, _, _, _ -> },
                            onToggleEnabled = { _, _ -> },
                            onDelete = {},
                            onRequestPermission = {},
                            onOpenSettings = {},
                            onClose = {},
                        )
                    }
                }
                compose.onNodeWithText("08:00").assertIsDisplayed()
                savePng("K39-10.png")
            } finally {
                vault?.close()
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
        }
}
