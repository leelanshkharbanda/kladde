package com.kladde.app.maps

import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class MapsPresentationTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private fun captureSyntheticRead(name: String) {
        val args = InstrumentationRegistry.getArguments()
        if (args.getString("kladdeMapReadEvidence") != "disposable" ||
            !Build.PRODUCT.startsWith("sdk_") || Build.VERSION.SDK_INT != 37
        ) {
            return
        }
        val dir = File(rule.activity.filesDir, "map_local_read_evidence").apply { mkdirs() }
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(dir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    @Test
    fun nearbyPointsClusterAndOpenExactTwoMembers() {
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Park bench", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", 525_202_000, 134_052_000, "Tea shop", "2026-10-20", MapPointKind.ENTRY, entryId = "2"),
            )
        var openedEntryId: String? = null
        rule.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                    onOpenEntry = { openedEntryId = it },
                )
            }
        }

        rule.onNodeWithText("2").assertIsDisplayed().performClick()
        rule.onNodeWithText("2 items").assertIsDisplayed()
        rule.onNodeWithText("Park bench").assertIsDisplayed()
        rule.onNodeWithText("Tea shop").assertIsDisplayed().performClick()
        assertEquals("2", openedEntryId)
    }

    @Test
    fun disablingOnlineMapsKeepsSelectedClusterAndThreeIdenticalMembersUsable() {
        val lat = 525_200_000
        val lon = 134_050_000
        val points =
            listOf(
                MapPoint("entry:1", lat, lon, "Morning walk", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("entry:2", lat, lon, "Evening walk", "2026-10-21", MapPointKind.ENTRY, entryId = "2"),
                MapPoint("photo:p1", lat, lon, "River photo", "2026-10-21", MapPointKind.PHOTO, entryId = "1", mediaId = "p1"),
            )
        var tilesEnabled by mutableStateOf(true)
        rule.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Day("2026-10-21"),
                    points = points,
                    tilesEnabled = tilesEnabled,
                    onClose = {},
                    onOpenEntry = {},
                )
            }
        }

        rule.onNodeWithText("3").assertIsDisplayed().performClick()
        rule.onNodeWithText("3 items").assertIsDisplayed()
        rule.onNodeWithText("Morning walk").assertIsDisplayed()
        rule.onNodeWithText("Evening walk").assertIsDisplayed()
        rule.onNodeWithText("River photo").assertIsDisplayed()

        // Disable online maps while viewing the cluster
        tilesEnabled = false
        rule.waitForIdle()
        rule.onNodeWithText("Map tiles off · showing saved places offline").assertIsDisplayed()
        rule.onNodeWithText("3 items").assertIsDisplayed()
        rule.onNodeWithText("Morning walk").assertIsDisplayed()
        rule.onNodeWithText("River photo").assertIsDisplayed()
    }

    @Test
    fun emptySetShowsEmptyStateAndPickerSelectsCoordinatesOffline() {
        var picked: Pair<Int, Int>? = null
        var showPicker by mutableStateOf(false)
        rule.setContent {
            KladdeTheme {
                if (showPicker) {
                    PlaceMapPickerDialog(
                        initialLatE7 = 525_200_000,
                        initialLonE7 = 134_050_000,
                        onCancel = { showPicker = false },
                        onSelect = { lat, lon ->
                            picked = lat to lon
                            showPicker = false
                        },
                    )
                } else {
                    MapScreenContent(
                        scope = MapScope.Journal,
                        points = emptyList(),
                        tilesEnabled = false,
                        onClose = {},
                    )
                }
            }
        }

        rule.onNodeWithText("No saved locations").assertIsDisplayed()
        showPicker = true
        rule.waitForIdle()
        rule.onNodeWithText("Select on map").assertIsDisplayed()
        rule.onNodeWithContentDescription("Zoom in").performClick()
        rule.onNodeWithText("Apply").performClick()
        assertEquals(525_200_000 to 134_050_000, picked)
    }

    @Test
    fun failedLocalReadCanRetrySameDayWithoutInventingAnEmptyResultOrChangingSources() {
        val attempts = AtomicInteger()
        val allowEmpty = CompletableDeferred<Unit>()
        val allowPoint = CompletableDeferred<Unit>()
        val failAfterPoint = CompletableDeferred<Unit>()
        val point =
            MapPoint(
                "entry:recovered",
                525_200_000,
                134_050_000,
                "Recovered place",
                "2026-10-21",
                MapPointKind.ENTRY,
                entryId = "recovered",
            )
        val points =
            flow<List<MapPoint>> {
                when (attempts.incrementAndGet()) {
                    1 -> {
                        error("synthetic local failure")
                    }

                    2 -> {
                        allowEmpty.await()
                        emit(emptyList<MapPoint>())
                        allowPoint.await()
                        emit(listOf(point))
                        failAfterPoint.await()
                        error("synthetic subsequent local failure")
                    }

                    else -> {
                        emit(emptyList<MapPoint>())
                    }
                }
            }
        var opened: String? = null
        rule.setContent {
            KladdeTheme {
                MapScreen(
                    scope = MapScope.Day("2026-10-21"),
                    pointsFlow = points,
                    tileSession = null,
                    onClose = {},
                    onOpenEntry = { opened = it },
                    onOpenSources = { error("Retry must not change permissions or open Sources") },
                )
            }
        }

        fun label(id: Int) = rule.activity.getString(id)

        fun awaitText(text: String) =
            rule.waitUntil(5_000) {
                rule.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
            }

        fun assertFailed() {
            awaitText(label(R.string.maps_read_failed))
            rule.onNodeWithText(label(R.string.maps_read_failed)).assertIsDisplayed()
            rule.onNodeWithText(label(R.string.maps_empty_title)).assertDoesNotExist()
            rule.onNodeWithText(label(R.string.maps_tiles_off)).assertIsDisplayed()
            rule.onNodeWithText("synthetic local failure").assertDoesNotExist()
        }
        val dayTitle = rule.activity.getString(R.string.maps_title_day, "2026-10-21")
        rule.waitUntil(5_000) {
            rule
                .onAllNodes(hasText(label(R.string.maps_read_failed)) or hasText(label(R.string.maps_empty_title)))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        captureSyntheticRead("01-first-read.png")
        assertFailed()
        rule.onNodeWithText(dayTitle).assertIsDisplayed()
        assertEquals(1, attempts.get())

        rule.onNodeWithText(label(R.string.action_retry)).performClick()
        awaitText(label(R.string.maps_loading))
        rule.onNodeWithText(label(R.string.maps_read_failed)).assertDoesNotExist()
        rule.onNodeWithText(label(R.string.maps_empty_title)).assertDoesNotExist()
        assertEquals(2, attempts.get())
        captureSyntheticRead("02-retry-loading.png")

        allowEmpty.complete(Unit)
        awaitText(label(R.string.maps_empty_title))
        rule.onNodeWithText(label(R.string.maps_empty_title)).assertIsDisplayed()
        rule.onNodeWithText(label(R.string.action_retry)).assertDoesNotExist()
        captureSyntheticRead("03-true-empty.png")

        allowPoint.complete(Unit)
        awaitText(label(R.string.maps_show_list))
        rule.onNodeWithText(label(R.string.maps_show_list)).performClick()
        rule.onNodeWithText("Recovered place").assertIsDisplayed()
        captureSyntheticRead("04-recovered-list.png")
        rule.onNodeWithText("Recovered place").performClick()
        assertEquals("recovered", opened)
        rule.onNodeWithText(dayTitle).assertIsDisplayed()

        failAfterPoint.complete(Unit)
        assertFailed()
        rule.onNodeWithText("Recovered place").assertDoesNotExist()
        captureSyntheticRead("05-subsequent-read-failure.png")
        rule.onNodeWithText(label(R.string.action_retry)).performClick()
        awaitText(label(R.string.maps_empty_title))
        rule.onNodeWithText(label(R.string.maps_empty_title)).assertIsDisplayed()
        assertEquals(3, attempts.get())
    }

    @Test
    fun changingScopeCancelsThePreviousReadWithoutShowingFailureOrOldPlaces() {
        val oldClosed = AtomicInteger()
        val newReads = AtomicInteger()
        val oldFlow =
            flow {
                try {
                    emit(
                        listOf(
                            MapPoint(
                                "entry:old",
                                525_200_000,
                                134_050_000,
                                "Previous day place",
                                "2026-10-21",
                                MapPointKind.ENTRY,
                                entryId = "old",
                            ),
                        ),
                    )
                    awaitCancellation()
                } finally {
                    oldClosed.incrementAndGet()
                }
            }
        val cancelledFlow =
            flow<List<MapPoint>> {
                newReads.incrementAndGet()
                throw CancellationException("synthetic vault closure")
            }
        var previous by mutableStateOf(true)
        rule.setContent {
            KladdeTheme {
                MapScreen(
                    scope = MapScope.Day(if (previous) "2026-10-21" else "2026-10-22"),
                    pointsFlow = if (previous) oldFlow else cancelledFlow,
                    tileSession = null,
                    onClose = {},
                )
            }
        }

        val listLabel = rule.activity.getString(R.string.maps_show_list)
        rule.waitUntil(5_000) { rule.onAllNodes(hasText(listLabel)).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText(listLabel).performClick()
        rule.onNodeWithText("Previous day place").assertIsDisplayed()
        rule.runOnIdle { previous = false }
        rule.waitUntil(5_000) { oldClosed.get() == 1 && newReads.get() == 1 }
        rule.onNodeWithText(rule.activity.getString(R.string.maps_title_day, "2026-10-22")).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.maps_loading)).assertIsDisplayed()
        rule.onNodeWithText("Previous day place").assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.maps_read_failed)).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.maps_empty_title)).assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.action_retry)).assertDoesNotExist()
    }

    @Test
    fun consentedTileSessionLoadsVisibleTilesShowsAttributionAndClearsOnRevoke() {
        val store =
            object : SourceConsentStore {
                private val enabled = mutableSetOf<JournalSource>()

                override suspend fun enabled(): Set<JournalSource> = enabled.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) this.enabled.add(source) else this.enabled.remove(source)
                }
            }
        val gate = runBlocking { SourceConsentGate.open(store) { SourceAccess.READY } }
        gate.setForeground(true)
        val bitmap =
            Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.rgb(212, 228, 210))
            }
        val pngBytes =
            ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
        val requests = AtomicInteger(0)
        val session =
            MapTileSession(
                consent = gate,
                transport = {
                    requests.incrementAndGet()
                    pngBytes
                },
                decode = { decodeTileBitmap(it) ?: bitmap.asImageBitmap() },
            )
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Station", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
            )
        rule.setContent {
            KladdeTheme {
                MapScreen(
                    scope = MapScope.Journal,
                    pointsFlow = flowOf(points),
                    tileSession = session,
                    onClose = {},
                )
            }
        }

        // Before consent: zero requests and offline attribution
        rule.waitForIdle()
        assertEquals(0, requests.get())
        rule.onNodeWithText("Offline coordinate grid · local places only").assertIsDisplayed()

        // After consent: real PNG tile decoded and cached, OSM attribution shown
        runBlocking { assertTrue(gate.setEnabled(JournalSource.MAPS, true)) }
        rule.waitUntil(timeoutMillis = 5_000) { requests.get() > 0 && session.cachedTileCount() > 0 }
        rule.waitForIdle()
        rule.onNodeWithText(MapTilePolicy.ATTRIBUTION).assertIsDisplayed()

        // On revocation: cache clears immediately and no further requests fire
        runBlocking { assertTrue(gate.setEnabled(JournalSource.MAPS, false)) }
        val countAfterRevoke = requests.get()
        rule.waitForIdle()
        assertEquals(0, session.cachedTileCount())
        assertEquals(countAfterRevoke, requests.get())
        rule.onNodeWithText("Offline coordinate grid · local places only").assertIsDisplayed()

        session.close()
        gate.close()
    }

    @Test
    fun visitControlsExposeStopAndConfirmClearWithoutTouchingEntryLocations() {
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Coffee", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
                MapPoint("visit:v1", 525_210_000, 134_060_000, "Station", "2026-10-21", MapPointKind.VISIT),
            )
        var stopCalls = 0
        var clearCalls = 0
        rule.setContent {
            KladdeTheme {
                MapScreenContent(
                    scope = MapScope.Journal,
                    points = points,
                    tilesEnabled = false,
                    onClose = {},
                    visitCollectionActive = true,
                    onStopVisits = { stopCalls++ },
                    onClearVisits = { clearCalls++ },
                )
            }
        }

        rule.onNodeWithText("Stop recording places").assertIsDisplayed().performClick()
        assertEquals(1, stopCalls)

        rule.onNodeWithText("Clear saved visits").assertIsDisplayed().performClick()
        rule.onNodeWithText("Clear saved visits?").assertIsDisplayed()
        rule.onNodeWithText("Cancel").performClick()
        assertEquals(0, clearCalls)

        rule.onNodeWithText("Clear saved visits").performClick()
        rule.onNodeWithText("Clear saved visits?").assertIsDisplayed()
        rule.onNode(hasText("Clear saved visits") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(1, clearCalls)
    }

    @Test
    fun dayMapHeaderStaysHiddenWhenTilesAreDisabled() {
        val points =
            listOf(
                MapPoint("entry:1", 525_200_000, 134_050_000, "Home", "2026-10-21", MapPointKind.ENTRY, entryId = "1"),
            )
        rule.setContent {
            KladdeTheme {
                DayMapHeader(points = points, tileSession = null, onOpenFullMap = {})
            }
        }
        rule.waitForIdle()
        rule.onNodeWithText(MapTilePolicy.ATTRIBUTION).assertDoesNotExist()
    }
}
