package com.kladde.app.maps

import android.graphics.Bitmap
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

class MapsPresentationTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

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
