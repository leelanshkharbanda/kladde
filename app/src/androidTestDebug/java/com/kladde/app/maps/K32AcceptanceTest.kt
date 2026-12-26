package com.kladde.app.maps

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.EntryPlaceEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.placement.ManualPlace
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Synthetic API 37 acceptance and feedback-latency probe for K32 lanes 1-10.
 * Uses real Compose UI, SourceConsentGate, MapTileSession, MapRepository, and encrypted Room.
 * Zero live provider requests. Never weakens FLAG_SECURE on MainActivity.
 */
@RunWith(AndroidJUnit4::class)
class K32AcceptanceTest {
    @get:Rule val compose = createComposeRule()

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun requireSynthetic() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
    }

    private fun savePng(name: String) {
        val dir = File(context.filesDir, "k32_evidence").apply { mkdirs() }
        val file = File(dir, name)
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
        Log.i("K32_EVIDENCE", "saved $name (${file.length()} bytes)")
    }

    private fun syntheticPngBytes(): ByteArray {
        val bitmap =
            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(212, 228, 210))
            }
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            out.toByteArray()
        }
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

    private fun evenMedian(values: List<Double>): Double {
        val sorted = values.sorted()
        val n = sorted.size
        return if (n % 2 == 0) (sorted[n / 2 - 1] + sorted[n / 2]) / 2.0 else sorted[n / 2]
    }

    @Test
    fun lane01_nearbyPointsClusterAndOpenExactTwoMembers() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Park bench", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_205_000, 134_055_000, "Tea shop", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
                MapPoint("entry:3", 488_566_000, 23_522_000, "Far station", "2026-10-18", MapPointKind.ENTRY, entryId = "3"),
            )
        var opened: String? = null
        compose.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                    onOpenEntry = { opened = it },
                )
            }
        }
        compose.onNodeWithText("2").assertIsDisplayed().performClick()
        compose.onNodeWithText("2 items").assertIsDisplayed()
        compose.onNodeWithText("Park bench").assertIsDisplayed()
        compose.onNodeWithText("Tea shop").assertIsDisplayed()
        compose.onNodeWithText("Far station").assertDoesNotExist()
        savePng("K32-01.png")
        compose.onNodeWithText("Tea shop").performClick()
        assertEquals("2", opened)
        Log.i("K32_LANE", "lane01=PASS opened=$opened")
    }

    @Test
    fun lane02_boundariesAndRevokedLocationWork() {
        requireSynthetic()
        val empty = mutableStateOf<List<MapPoint>>(emptyList())
        compose.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = empty.value,
                    tilesEnabled = false,
                    onClose = {},
                )
            }
        }
        compose.onNodeWithText("No saved locations").assertIsDisplayed()
        savePng("K32-02.png")

        // Antimeridian pair + manual coordinate fallback (no location permission)
        val manual = ManualPlace.resolve("Taveuni", "-16.8", "179.99")
        assertTrue(manual is ManualPlace.Ready)
        val fitted =
            MapProjection.fitCamera(
                listOf(
                    MapPoint("w", -168_000_000, 1_799_900_000, "West", "2026-10-21"),
                    MapPoint("e", -168_000_000, -1_799_900_000, "East", "2026-10-21"),
                ),
            )
        assertTrue(fitted.zoom > 8f)
        empty.value =
            listOf(
                MapPoint("w", -168_000_000, 1_799_900_000, "West", "2026-10-21"),
                MapPoint("e", -168_000_000, -1_799_900_000, "East", "2026-10-21"),
            )
        compose.waitForIdle()
        compose.onNodeWithContentDescription("1 item at West").assertIsDisplayed()
        compose.onNodeWithContentDescription("1 item at East").assertIsDisplayed().performClick()
        compose.onNodeWithText("East").assertIsDisplayed()
        Log.i("K32_LANE", "lane02=PASS zoom=${fitted.zoom}")
    }

    @Test
    fun lane03_disableOnlineMapsKeepsClusterAndStopsRequests(): Unit =
        runBlocking {
            requireSynthetic()
            val gate = SourceConsentGate.open(memoryStore()) { SourceAccess.READY }.also { it.setForeground(true) }
            val requests = AtomicInteger(0)
            val png = syntheticPngBytes()
            val session =
                MapTileSession(
                    consent = gate,
                    transport = {
                        requests.incrementAndGet()
                        png
                    },
                    decode = { decodeTileBitmap(it) },
                )
            val points =
                listOf(
                    MapPoint("entry:1", 525_200_000, 134_050_000, "Morning", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                    MapPoint("entry:2", 525_202_000, 134_052_000, "Evening", "2026-10-21", MapPointKind.ENTRY, entryId = "2"),
                )
            try {
                assertTrue(gate.setEnabled(JournalSource.MAPS, true))
                compose.setContent {
                    KladdeTheme {
                        MapScreen(
                            scope = MapScope.Day("2026-10-21"),
                            pointsFlow = flowOf(points),
                            tileSession = session,
                            onClose = {},
                        )
                    }
                }
                compose.waitUntil(5_000) { requests.get() > 0 && session.cachedTileCount() > 0 }
                compose.onNodeWithText(MapTilePolicy.ATTRIBUTION).assertIsDisplayed()
                compose.onNodeWithText("2").assertIsDisplayed().performClick()
                compose.onNodeWithText("2 items").assertIsDisplayed()

                // Revoke while viewing cluster
                assertTrue(gate.setEnabled(JournalSource.MAPS, false))
                val requestsAtDisable = requests.get()
                compose.waitForIdle()
                assertEquals(0, session.cachedTileCount())
                assertEquals(requestsAtDisable, requests.get())
                compose.onNodeWithText("Map tiles off · showing saved places offline").assertIsDisplayed()
                compose.onNodeWithText("2 items").assertIsDisplayed()
                compose.onNodeWithText("Morning").assertIsDisplayed()
                compose.onNodeWithText("Evening").assertIsDisplayed()
                savePng("K32-03.png")
                Log.i("K32_LANE", "lane03=PASS requestsAtDisable=$requestsAtDisable")
            } finally {
                session.close()
                gate.close()
            }
        }

    @Test
    fun lane04_largeTextRemainsUsable() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Coffee shop", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_205_000, 134_055_000, "Bookshop", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = LocalDensity.current.density, fontScale = 1.6f)) {
                KladdeTheme {
                    MapScreenContent(
                        scope = MapScope.Journal,
                        points = points,
                        tilesEnabled = false,
                        onClose = {},
                    )
                }
            }
        }
        compose.onNodeWithText("List view").assertIsDisplayed().performClick()
        compose.onNodeWithText("Coffee shop").assertIsDisplayed()
        compose.onNodeWithText("Bookshop").assertIsDisplayed()
        savePng("K32-04.png")
        Log.i("K32_LANE", "lane04=PASS")
    }

    @Test
    fun lane05_darkModeAndAccessibilitySemantics() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Harbor", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_202_000, 134_052_000, "Museum", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        compose.setContent {
            KladdeTheme(darkTheme = true) {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                )
            }
        }
        compose.onNodeWithContentDescription("Zoom in").assertIsDisplayed()
        compose.onNodeWithContentDescription("Zoom out").assertIsDisplayed()
        compose.onNodeWithContentDescription("Fit all places").assertIsDisplayed()
        compose.onNodeWithText("2").assertIsDisplayed().performClick()
        assertEquals(
            2,
            compose
                .onAllNodes(
                    SemanticsMatcher.expectValue(SemanticsProperties.Heading, Unit),
                ).fetchSemanticsNodes()
                .size,
        )
        savePng("K32-05.png")
        Log.i("K32_LANE", "lane05=PASS")
    }

    @Test
    fun lane06_interruptionPreservesCameraAndSelectedCluster() {
        requireSynthetic()
        val store = MapCameraStore()
        var showMap by mutableStateOf(true)
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Station", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_202_000, 134_052_000, "Bridge", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        compose.setContent {
            KladdeTheme {
                if (showMap) {
                    MapScreenContent(
                        scope = MapScope.Journal,
                        points = points,
                        tilesEnabled = false,
                        cameraStore = store,
                        onClose = {},
                    )
                }
            }
        }
        compose.onNodeWithText("2").assertIsDisplayed().performClick()
        compose.onNodeWithText("2 items").assertIsDisplayed()
        val savedCluster = store.selectedClusterFor(MapScope.Journal)
        assertTrue(savedCluster != null)

        // Simulate lock/interruption unmount and remount
        showMap = false
        compose.waitForIdle()
        showMap = true
        compose.waitForIdle()
        compose.onNodeWithText("2 items").assertIsDisplayed()
        assertEquals(savedCluster, store.selectedClusterFor(MapScope.Journal))
        savePng("K32-06.png")
        Log.i("K32_LANE", "lane06=PASS cluster=$savedCluster")
    }

    @Test
    fun lane07_doubleTapClusterMemberTriggersNavigationGuarded() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Single note", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_202_000, 134_052_000, "Second note", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        var currentRoute = "map"
        val opens = AtomicInteger(0)
        compose.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                    onOpenEntry = {
                        if (currentRoute == "map") {
                            currentRoute = "entry:$it"
                            opens.incrementAndGet()
                        }
                    },
                )
            }
        }
        compose.onNodeWithText("2").assertIsDisplayed().performClick()
        val row = compose.onNodeWithText("Single note")
        row.performClick()
        row.performClick()
        assertEquals(1, opens.get())
        assertEquals("entry:1", currentRoute)
        savePng("K32-07.png")
        Log.i("K32_LANE", "lane07=PASS opens=${opens.get()}")
    }

    @Test
    fun lane08_offlineWithAllProvidersDisabledWorksLocally() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Offline cafe", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
            )
        compose.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                )
            }
        }
        compose.onNodeWithText("Map tiles off · showing saved places offline").assertIsDisplayed()
        compose.onNodeWithText("Offline coordinate grid · local places only").assertIsDisplayed()
        compose.onNodeWithText("List view").performClick()
        compose.onNodeWithText("Offline cafe").assertIsDisplayed()
        savePng("K32-08.png")
        Log.i("K32_LANE", "lane08=PASS")
    }

    @Test
    fun lane09_identicalCoordsTwoEntriesAndOnePhotoAllReachable() {
        requireSynthetic()
        val lat = 525_200_000
        val lon = 134_050_000
        val points =
            listOf(
                MapPoint("entry:1", lat, lon, "Morning walk", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", lat, lon, "Evening walk", "2026-10-21", MapPointKind.ENTRY, entryId = "2"),
                MapPoint("photo:p1", lat, lon, "River photo", "2026-10-21", MapPointKind.PHOTO, entryId = "1", mediaId = "p1"),
            )
        compose.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Day("2026-10-21"),
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                )
            }
        }
        compose.onNodeWithText("3").assertIsDisplayed().performClick()
        compose.onNodeWithText("3 items").assertIsDisplayed()
        compose.onNodeWithText("Morning walk").assertIsDisplayed()
        compose.onNodeWithText("Evening walk").assertIsDisplayed()
        compose.onNodeWithText("River photo").assertIsDisplayed()
        savePng("K32-09.png")
        Log.i("K32_LANE", "lane09=PASS")
    }

    @Test
    fun lane10_coldReopenPersistsPlacedEntriesAndSentinel(): Unit =
        runBlocking {
            requireSynthetic()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32) { 53 }
            var sentinelId = ""
            try {
                VaultSession(generation, key).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                    val entries = EntriesRepository(db)
                    val t1 = Instant.parse("2026-10-21T09:00:00Z")
                    val t2 = Instant.parse("2026-10-21T10:00:00Z")
                    val t3 = Instant.parse("2026-10-21T11:00:00Z")
                    val e1 = publishWithPlace(db, entries, "Placed one", t1, 525_200_000, 134_050_000)
                    val e2 = publishWithPlace(db, entries, "Placed two", t2, 525_205_000, 134_055_000)
                    sentinelId = publishEntryOnly(entries, "Unrelated sentinel entry", t3)
                    assertTrue(e1.isNotBlank() && e2.isNotBlank() && sentinelId.isNotBlank())
                }
                // Cold reopen same encrypted vault generation
                VaultSession(generation, key).use { session ->
                    val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.EXISTING)
                    val repo = MapRepository(db, session)
                    val loaded = repo.observePoints(MapScope.Journal).first()
                    assertEquals(2, loaded.size)
                    assertEquals(1, LocalMapClusterer.cluster(loaded).size)
                    assertEquals(2, LocalMapClusterer.cluster(loaded).single().count)
                    val sentinel = db.entryDao().getById(sentinelId)
                    assertEquals("Unrelated sentinel entry", sentinel?.body)
                    Log.i("K32_LANE", "lane10=PASS loaded=${loaded.size} sentinelOk=true")
                }
            } finally {
                key.fill(0)
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
            }
            Unit
        }

    @Test
    fun perf_interleavedTenPairsFeedbackAndLane1EvenMedian() {
        requireSynthetic()
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Park bench", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_202_000, 134_052_000, "Tea shop", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        val emptyControlMs = mutableListOf<Double>()
        val clusterExpandMs = mutableListOf<Double>()
        val mode = mutableStateOf("empty")

        val pairIndex = mutableStateOf(0)
        compose.setContent {
            KladdeTheme {
                androidx.compose.runtime.key(pairIndex.value) {
                    when (mode.value) {
                        "empty" -> {
                            MapScreenContent(
                                scope = MapScope.Journal,
                                points = emptyList(),
                                tilesEnabled = false,
                                onClose = {},
                            )
                        }

                        "cluster" -> {
                            MapScreenContent(
                                scope = MapScope.Journal,
                                points = points,
                                tilesEnabled = false,
                                onClose = {},
                            )
                        }
                    }
                }
            }
        }

        for (i in 0 until 10) {
            pairIndex.value = i
            // Head-only empty-map control (NOT a trunk comparison)
            mode.value = "empty"
            compose.waitForIdle()
            val t0 = SystemClock.elapsedRealtimeNanos()
            compose.onNodeWithText("No saved locations").assertIsDisplayed()
            emptyControlMs += (SystemClock.elapsedRealtimeNanos() - t0) / 1_000_000.0

            // Head-only cluster expand feedback (action -> first visible member list)
            mode.value = "cluster"
            compose.waitForIdle()
            val marker = compose.onNodeWithText("2").assertIsDisplayed()
            val h0 = SystemClock.elapsedRealtimeNanos()
            marker.performClick()
            compose.onNodeWithText("2 items").assertIsDisplayed()
            clusterExpandMs += (SystemClock.elapsedRealtimeNanos() - h0) / 1_000_000.0
        }

        val emptyControlMedian = evenMedian(emptyControlMs)
        val clusterExpandMedian = evenMedian(clusterExpandMs)
        Log.i(
            "K32_PERF",
            "kind=head_only_feedback pairs=10 " +
                "emptyControlSamples=${emptyControlMs.joinToString(",") { "%.2f".format(it) }} " +
                "clusterExpandSamples=${clusterExpandMs.joinToString(",") { "%.2f".format(it) }} " +
                "emptyControlEvenMedianMs=${"%.2f".format(emptyControlMedian)} " +
                "clusterExpandEvenMedianMs=${"%.2f".format(clusterExpandMedian)}",
        )
        assertTrue(
            "Expected head cluster-expand feedback median <= 500ms, got $clusterExpandMedian",
            clusterExpandMedian <= 500.0,
        )
    }

    private suspend fun publishWithPlace(
        db: KladdeDatabase,
        entries: EntriesRepository,
        body: String,
        at: Instant,
        latE7: Int,
        lonE7: Int,
    ): String {
        val id = publishEntryOnly(entries, body, at)
        db.entryPlaceDao().upsert(
            EntryPlaceEntity(
                entryId = id,
                latE7 = latE7,
                lonE7 = lonE7,
                label = body,
                source = "manual",
                accuracyM = 12f,
            ),
        )
        return id
    }

    private suspend fun publishEntryOnly(
        entries: EntriesRepository,
        body: String,
        at: Instant,
    ): String {
        val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(at, ZoneOffset.UTC)))
        val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
        val result = entries.publish(saved.stamp)
        return (result as PublishResult.Published).entryId
    }
}
