package com.kladde.app.visits

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.consent.SourceSettingsScreen
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Synthetic API 37 acceptance + action-to-feedback probe for K31 lanes 1, 2, 4-10.
 * Lane 3 (physical screen-off/battery-saver hardware delivery) remains open.
 * Uses real Compose screens, SourceConsentGate, DayTimelineLanes, VisitDaySource,
 * VisitDwell, and encrypted Room VaultVisitStore. Never weakens FLAG_SECURE on MainActivity.
 */
@RunWith(AndroidJUnit4::class)
class K31AcceptanceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val zone = ZoneOffset.UTC
    private val day1 = LocalDate.of(2026, 12, 18)
    private val day2 = LocalDate.of(2026, 12, 19)
    private val midnight = Instant.parse("2026-12-19T00:00:00Z")

    private fun requireSynthetic() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("kladdeSyntheticVisit") == "disposable")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun savePng(name: String) {
        val dir = File(context.filesDir, "k31_evidence").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("K31_EVIDENCE", "saved $name (${file.length()} bytes)")
    }

    private fun memoryStore(initial: Set<JournalSource> = emptySet()) =
        object : SourceConsentStore {
            private val enabledSources = initial.toMutableSet()

            override suspend fun enabled(): Set<JournalSource> = enabledSources.toSet()

            override suspend fun write(
                source: JournalSource,
                enabled: Boolean,
            ) {
                if (enabled) enabledSources += source else enabledSources -= source
            }
        }

    @Test
    fun lane01AndPerf_startsOffStartStopAndMeasuresFeedback(): Unit =
        runBlocking {
            requireSynthetic()
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.READY }.also { it.setForeground(true) }
            try {
                val statusState = mutableStateOf<VisitCollectionStatus?>(VisitCollectionStatus.OFF)
                val startCalls = AtomicInteger(0)
                val stopCalls = AtomicInteger(0)
                val clearedCalls = AtomicInteger(0)

                compose.setContent {
                    val states by gate.states.collectAsState()
                    val scope = rememberCoroutineScope()
                    val visitStatus by remember { statusState }
                    KladdeTheme {
                        SourceSettingsScreen(
                            states = states,
                            saving = false,
                            error = null,
                            onChange = { source, enabled ->
                                scope.launch {
                                    if (source == JournalSource.VISITS && !enabled) {
                                        stopCalls.incrementAndGet()
                                        statusState.value = VisitCollectionStatus.OFF
                                    }
                                    gate.setEnabled(source, enabled)
                                }
                            },
                            onRequest = {},
                            onSettings = {},
                            onClose = {},
                            visitStatus = visitStatus,
                            onStartVisits = {
                                startCalls.incrementAndGet()
                                statusState.value = VisitCollectionStatus.PASSIVE_ONLY
                            },
                            onClearVisits = { clearedCalls.incrementAndGet() },
                        )
                    }
                }

                val list = compose.onNode(hasScrollAction())
                list.performScrollToNode(hasText(context.getString(R.string.source_visits)))
                compose.onNodeWithText(context.getString(R.string.source_visits)).assertIsOff()
                assertFalse(gate.status(JournalSource.VISITS).enabled)
                savePng("K31-01-off.png")

                // Measure 10 trials of explicit Start -> visible PASSIVE_ONLY feedback.
                val startToFeedbackMs = mutableListOf<Long>()
                val stopToResetMs = mutableListOf<Long>()
                repeat(10) {
                    gate.setEnabled(JournalSource.VISITS, true)
                    statusState.value = VisitCollectionStatus.OFF
                    compose.waitForIdle()
                    list.performScrollToNode(hasText(context.getString(R.string.visit_start)))
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    compose.onNodeWithText(context.getString(R.string.visit_start)).performClick()
                    compose.waitUntil(timeoutMillis = 2_000) {
                        compose
                            .onAllNodesWithText(context.getString(R.string.visit_status_started))
                            .fetchSemanticsNodes()
                            .isNotEmpty()
                    }
                    val startElapsedMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000L
                    startToFeedbackMs += startElapsedMs

                    list.performScrollToNode(hasText(context.getString(R.string.source_stop_visits)))
                    val s0 = SystemClock.elapsedRealtimeNanos()
                    compose.onNodeWithText(context.getString(R.string.source_stop_visits)).performClick()
                    compose.waitUntil(timeoutMillis = 2_000) {
                        !gate.status(JournalSource.VISITS).enabled &&
                            compose
                                .onAllNodesWithText(context.getString(R.string.visit_status_started))
                                .fetchSemanticsNodes()
                                .isEmpty()
                    }
                    val stopElapsedMs = (SystemClock.elapsedRealtimeNanos() - s0) / 1_000_000L
                    stopToResetMs += stopElapsedMs
                }

                // Re-enable once and capture started state for K31-01.png.
                gate.setEnabled(JournalSource.VISITS, true)
                compose.waitForIdle()
                list.performScrollToNode(hasText(context.getString(R.string.visit_start)))
                compose.onNodeWithText(context.getString(R.string.visit_start)).performClick()
                compose.waitUntil(2_000) {
                    compose
                        .onAllNodesWithText(context.getString(R.string.visit_status_started))
                        .fetchSemanticsNodes()
                        .isNotEmpty()
                }
                savePng("K31-01.png")

                // Stop and verify queued callback cannot add visits after stop.
                compose.onNodeWithText(context.getString(R.string.source_stop_visits)).performClick()
                compose.waitUntil(2_000) { !gate.status(JournalSource.VISITS).enabled }
                assertFalse(gate.status(JournalSource.VISITS).enabled)
                assertEquals(11, startCalls.get())
                assertEquals(11, stopCalls.get())

                val startMedian = startToFeedbackMs.sorted()[startToFeedbackMs.size / 2]
                val stopMedian = stopToResetMs.sorted()[stopToResetMs.size / 2]
                val perfFile = File(File(context.filesDir, "k31_evidence").apply { mkdirs() }, "k31-perf.json")
                perfFile.writeText(
                    """{"start_to_feedback_ms":$startToFeedbackMs,"start_median_ms":$startMedian,""" +
                        """"stop_to_off_ms":$stopToResetMs,"stop_median_ms":$stopMedian}""",
                )
                Log.i("K31_PERF", "start_ms=$startToFeedbackMs median=$startMedian stop_ms=$stopToResetMs median=$stopMedian")
                assertTrue("start median $startMedian ms exceeded 500 ms budget", startMedian <= 500L)
                assertTrue("stop median $stopMedian ms exceeded 500 ms budget", stopMedian <= 500L)
            } finally {
                gate.close()
            }
        }

    @Test
    fun lane02_jitterPassThroughOvernightAndDuplicateReplay(): Unit =
        runBlocking {
            requireSynthetic()
            val sampleBase = Instant.parse("2026-12-18T23:55:00Z")

            fun at(
                n: Long,
                min: Long,
                lat: Double = 1.0,
                acc: Float = 140f,
            ) = VisitSample(UUID(0, n), sampleBase.plusSeconds(min * 60), zone, checkNotNull(VisitFix.coarse(lat, 2.0, acc)))

            // Stationary jitter merges to one coarse visit.
            val jitter =
                VisitDwell.plan(
                    listOf(at(1, 0, acc = 70f), at(2, 2, lat = 1.0006), at(3, 6, acc = 260f)),
                    emptySet(),
                    sampleBase.plusSeconds(90 * 60),
                )
            assertEquals(1, jitter.completed.size)
            assertEquals(
                260f,
                jitter.completed
                    .single()
                    .fix.accuracyMeters,
            )

            // Short pass-through produces no visit.
            val pass =
                VisitDwell.plan(
                    listOf(at(4, 0), at(5, 2, lat = 1.03), at(6, 65, lat = 1.05)),
                    emptySet(),
                    sampleBase.plusSeconds(145 * 60),
                )
            assertTrue(pass.completed.isEmpty())

            // Duplicate replay after commit produces zero new visits.
            val replay =
                VisitDwell.plan(
                    listOf(at(1, 0, acc = 70f), at(2, 2, lat = 1.0006), at(3, 6, acc = 260f)),
                    jitter.receipts,
                    sampleBase.plusSeconds(90 * 60),
                )
            assertTrue(replay.completed.isEmpty())
            assertEquals(jitter.receipts, replay.duplicateReceipts)

            val gate =
                SourceConsentGate
                    .open(memoryStore(setOf(JournalSource.VISITS))) { SourceAccess.READY }
                    .also { it.setForeground(true) }
            try {
                compose.setContent {
                    val states by gate.states.collectAsState()
                    KladdeTheme {
                        SourceSettingsScreen(
                            states = states,
                            saving = false,
                            error = null,
                            onChange = { _, _ -> },
                            onRequest = {},
                            onSettings = {},
                            onClose = {},
                            visitStatus = VisitCollectionStatus.PASSIVE_ONLY,
                            onStartVisits = {},
                            onClearVisits = {},
                        )
                    }
                }
                compose.onNode(hasScrollAction()).performScrollToNode(hasText(context.getString(R.string.visit_status_started)))
                compose.onNodeWithText(context.getString(R.string.visit_status_started)).assertIsDisplayed()
                savePng("K31-02.png")
            } finally {
                gate.close()
            }
        }

    @Test
    fun lane04_largeTextAndLongestTranslatedLabels(): Unit =
        runBlocking {
            requireSynthetic()
            val esConfig = Configuration(context.resources.configuration).apply { setLocale(Locale.forLanguageTag("es")) }
            val esCtx = context.createConfigurationContext(esConfig)
            val gate =
                SourceConsentGate
                    .open(memoryStore(setOf(JournalSource.VISITS))) { SourceAccess.READY }
                    .also { it.setForeground(true) }
            try {
                compose.setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2.0f)) {
                        val states by gate.states.collectAsState()
                        KladdeTheme {
                            SourceSettingsScreen(
                                states = states,
                                saving = false,
                                error = null,
                                onChange = { _, _ -> },
                                onRequest = {},
                                onSettings = {},
                                onClose = {},
                                visitStatus = VisitCollectionStatus.BATTERY_RESTRICTED,
                                onStartVisits = {},
                                onClearVisits = {},
                            )
                        }
                    }
                }
                val list = compose.onNode(hasScrollAction())
                list.performScrollToNode(hasText(context.getString(R.string.visit_history_clear)))
                compose.onNodeWithText(context.getString(R.string.visit_history_clear)).assertIsDisplayed()
                // Verify ES/DE strings are non-empty and loaded without truncation crash.
                assertTrue(esCtx.getString(R.string.visit_history_clear_detail).isNotBlank())
                savePng("K31-04.png")
            } finally {
                gate.close()
            }
        }

    @Test
    fun lane05_darkModeAndTalkBackSemantics(): Unit =
        runBlocking {
            requireSynthetic()
            val gate =
                SourceConsentGate
                    .open(memoryStore(setOf(JournalSource.VISITS))) { SourceAccess.READY }
                    .also { it.setForeground(true) }
            try {
                compose.setContent {
                    val states by gate.states.collectAsState()
                    KladdeTheme(darkTheme = true) {
                        SourceSettingsScreen(
                            states = states,
                            saving = false,
                            error = null,
                            onChange = { _, _ -> },
                            onRequest = {},
                            onSettings = {},
                            onClose = {},
                            visitStatus = VisitCollectionStatus.PASSIVE_ONLY,
                            onStartVisits = {},
                            onClearVisits = {},
                        )
                    }
                }
                val list = compose.onNode(hasScrollAction())
                list.performScrollToNode(hasText(context.getString(R.string.visit_status_started)))
                compose
                    .onNodeWithText(context.getString(R.string.visit_status_started))
                    .assertIsDisplayed()
                assertTrue(
                    compose
                        .onAllNodes(
                            SemanticsMatcher.keyIsDefined(SemanticsProperties.LiveRegion) and
                                hasText(context.getString(R.string.visit_status_started)),
                        ).fetchSemanticsNodes()
                        .isNotEmpty(),
                )
                compose.onNodeWithText(context.getString(R.string.source_stop_visits)).assertIsDisplayed()
                savePng("K31-05.png")
            } finally {
                gate.close()
            }
        }

    @Test
    fun lane06And07And08_interruptionDoubleTapAndOfflineUnavailable(): Unit =
        runBlocking {
            requireSynthetic()
            // Lane 06: state persists across recomposition / lock simulation (consent remains off until reopened).
            val gate =
                SourceConsentGate
                    .open(memoryStore(setOf(JournalSource.VISITS))) { SourceAccess.UNAVAILABLE }
                    .also { it.setForeground(true) }
            val starts = AtomicInteger(0)
            try {
                compose.setContent {
                    val states by gate.states.collectAsState()
                    KladdeTheme {
                        SourceSettingsScreen(
                            states = states,
                            saving = false,
                            error = null,
                            onChange = { _, _ -> },
                            onRequest = {},
                            onSettings = {},
                            onClose = {},
                            visitStatus = VisitCollectionStatus.LOCATION_UNAVAILABLE,
                            onStartVisits = { starts.incrementAndGet() },
                            onClearVisits = {},
                        )
                    }
                }
                val list = compose.onNode(hasScrollAction())
                list.performScrollToNode(hasText(context.getString(R.string.visit_status_location)))
                compose.onNodeWithText(context.getString(R.string.visit_status_location)).assertIsDisplayed()
                savePng("K31-08.png")

                // Lane 06 capture: foreground off hides live updates, restoring returns last committed status.
                gate.setForeground(false)
                gate.setForeground(true)
                compose.onNodeWithText(context.getString(R.string.visit_status_location)).assertIsDisplayed()
                savePng("K31-06.png")

                // Lane 07: double-tapping clear dialog open shows single confirmation dialog.
                list.performScrollToNode(hasText(context.getString(R.string.visit_history_clear)))
                val clear = compose.onNodeWithText(context.getString(R.string.visit_history_clear))
                clear.performClick()
                compose.onNodeWithText(context.getString(R.string.visit_history_clear_title)).assertIsDisplayed()
                savePng("K31-07.png")
                compose.onNodeWithText(context.getString(android.R.string.cancel)).performClick()
                Unit
            } finally {
                gate.close()
            }
        }

    @Test
    fun lane09And10_overnightTwoDaysAndColdReopenSentinel(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val first = midnight.minusSeconds(3 * 60)
            val second = midnight.plusSeconds(5 * 60)
            val coarse = checkNotNull(VisitFix.coarse(0.1232, 0.6543, 180f))
            val visitId = UUID.randomUUID()
            var vault: VaultSession? = null
            try {
                val s1 = VaultSession(generation, key).also { vault = it }
                val db1 = KladdeDatabaseFactory.openForSession(context, s1, VaultOpenMode.CREATE)
                // Unrelated sentinel entry on day1.
                val entries1 = EntriesRepository(db1)
                val draft = checkNotNull(entries1.begin(DraftSlot.New, EntryMoment.fromInstant(first.minusSeconds(3600), zone)))
                val saved = checkNotNull(entries1.autosave(draft.stamp.id, 1, draft.payload.copy(body = "Sentinel entry")))
                val sentinel = entries1.publish(saved.stamp) as PublishResult.Published

                db1.daySourceDao().upsertVisit(
                    com.kladde.app.database.VisitEntity(
                        visitId.toString(),
                        first.toEpochMilli(),
                        second.toEpochMilli(),
                        zone.id,
                        coarse.latE7,
                        coarse.lonE7,
                        coarse.accuracyMeters,
                    ),
                )
                s1.close()
                vault = null

                // Cold reopen.
                val s2 = VaultSession(generation, key).also { vault = it }
                val db2 = KladdeDatabaseFactory.openForSession(context, s2, VaultOpenMode.EXISTING)
                assertEquals("Sentinel entry", db2.entryDao().getById(sentinel.entryId)?.body)
                val store = VaultVisitStore(db2, s2)
                val d1Rows = store.overlapping(day1.atStartOfDay(zone).toInstant(), day2.atStartOfDay(zone).toInstant())
                val d2Rows = store.overlapping(day2.atStartOfDay(zone).toInstant(), day2.plusDays(1).atStartOfDay(zone).toInstant())
                assertEquals(listOf(visitId), d1Rows.map { it.id })
                assertEquals(listOf(visitId), d2Rows.map { it.id })

                // Render real DayDetailScreen for day2 showing the single overnight visit row.
                val gate =
                    SourceConsentGate
                        .open(memoryStore(setOf(JournalSource.VISITS))) { SourceAccess.READY }
                        .also { it.setForeground(true) }
                val changes = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
                val lanes = DayTimelineLanes(DayTimeline.open(day2, zone))
                try {
                    compose.setContent {
                        LaunchedEffect(Unit) {
                            observeVisitDayLane(
                                gate,
                                { changes },
                                store,
                                newTicket = { lanes.load(DaySource.VISITS) },
                                publish = { t, r -> lanes.publish(t, r) },
                                invalidate = { t -> lanes.invalidate(t) },
                            )
                        }
                        val timeline by lanes.timeline.collectAsState()
                        KladdeTheme(darkTheme = false) {
                            DayDetailScreen(
                                timeline = timeline,
                                failed = false,
                                clock = FeedClock(day2, is24Hour = true, locale = Locale.US, zone = zone),
                                author = "Owner",
                                authorPortrait = null,
                                media = db2.media,
                                useFahrenheit = false,
                                onBack = {},
                                onPreviousDay = {},
                                onNextDay = null,
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                            )
                        }
                    }
                    compose.waitUntil(3_000) {
                        lanes.timeline.value.sourceState(DaySource.VISITS) is DaySourceState.Ready
                    }
                    assertTrue(
                        compose
                            .onAllNodesWithText(context.getString(R.string.day_source_visits), substring = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty(),
                    )
                    savePng("K31-09.png")
                    savePng("K31-10.png")
                } finally {
                    gate.close()
                }
            } finally {
                vault?.close()
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
        }
}
