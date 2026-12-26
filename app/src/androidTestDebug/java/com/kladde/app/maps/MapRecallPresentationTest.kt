package com.kladde.app.maps

import android.graphics.Bitmap
import android.os.Build
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.placement.formatCoordinates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class MapRecallPresentationTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val firstId = "11111111-1111-1111-1111-111111111111"
    private val secondId = "22222222-2222-2222-2222-222222222222"
    private val photoId = "33333333-3333-3333-3333-333333333333"
    private val lat = 525_200_000
    private val lon = 134_050_000
    private val route = KladdeRoute.MapView("journal", null)
    private val points =
        listOf(
            MapPoint("entry:$firstId", lat, lon, "Notebook desk", "2026-10-21", entryId = firstId),
            MapPoint("entry:$secondId", lat, lon, "Quiet reading room", "2026-10-20", entryId = secondId),
            MapPoint(
                "photo:$photoId",
                lat,
                lon,
                "Fictional notebook photo",
                "2026-10-21",
                MapPointKind.PHOTO,
                entryId = firstId,
                mediaId = photoId,
            ),
            MapPoint("visit:sample", lat, lon, "Sample visit", "2026-10-19", MapPointKind.VISIT),
        )
    private val store = MapCameraStore()
    private val nav =
        KladdeNavigationState().apply {
            setPrivateVisible(true)
            navigate(route)
        }

    private fun mount() {
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                val visible by nav.visible.collectAsState()
                BackHandler(enabled = visible.canGoBack, onBack = nav::back)
                when (visible.route) {
                    route -> {
                        MapScreenContent(
                            scope = MapScope.Journal,
                            points = points,
                            tilesEnabled = false,
                            cameraStore = store,
                            onClose = nav::back,
                            onOpenEntry = { nav.navigate(KladdeRoute.EntryDetail(it)) },
                            onOpenPhoto = { entry, media -> nav.navigate(KladdeRoute.EntryPhoto(entry, media)) },
                            onOpenSources = { error("Browsing local places must not open Sources") },
                        )
                    }

                    is KladdeRoute.EntryDetail -> {
                        Text("Synthetic entry reader")
                    }

                    is KladdeRoute.EntryPhoto -> {
                        Text("Synthetic photo reader")
                    }

                    else -> {
                        Text("Synthetic parent")
                    }
                }
            }
        }
    }

    private fun label(id: Int) = compose.activity.getString(id)

    private fun tap(text: String) = compose.onNodeWithText(text).assertIsDisplayed().performTouchInput { click() }

    private fun back(expected: KladdeRoute) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(5_000) { nav.visible.value.route == expected }
        compose.waitForIdle()
    }

    private fun assertList() {
        compose.onNodeWithText(label(R.string.maps_show_map)).assertIsDisplayed()
        compose.onNodeWithText("Notebook desk").assertIsDisplayed()
        compose.onNodeWithText("Quiet reading room").assertIsDisplayed()
        compose.onNodeWithText("Fictional notebook photo").assertIsDisplayed()
        compose.onNodeWithText("Sample visit").assertIsDisplayed()
    }

    @Test
    fun exactEntryAndPhotoBackRestoreTheChosenList() {
        mount()
        capture("initial-map.png")
        tap(label(R.string.maps_show_list))
        assertList()
        capture("initial-list.png")
        tap("Quiet reading room")
        compose.onNodeWithText("Synthetic entry reader").assertIsDisplayed()
        compose.runOnIdle { assertEquals(KladdeRoute.EntryDetail(secondId), nav.visible.value.route) }
        back(route)
        capture("entry-back.png")
        assertList()

        tap("Fictional notebook photo")
        compose.onNodeWithText("Synthetic photo reader").assertIsDisplayed()
        compose.runOnIdle { assertEquals(KladdeRoute.EntryPhoto(firstId, photoId), nav.visible.value.route) }
        back(route)
        assertList()
        capture("photo-back.png")
    }

    @Test
    fun selectedMapClusterHasOneListOfMembersAndAnExplicitWayBackToMap() {
        mount()
        tap("4")
        compose.onNodeWithText("4 items").assertIsDisplayed()
        capture("selected-map.png")
        tap(label(R.string.maps_show_list))
        capture("selected-list.png")
        for (point in points) compose.onAllNodesWithText(point.label).assertCountEquals(1)
        assertList()
        val coords = compose.onNodeWithText(checkNotNull(formatCoordinates(lat, lon)))
        coords.assertIsDisplayed()
        val first = compose.onNodeWithText("Notebook desk").fetchSemanticsNode().boundsInRoot
        assertTrue("Saved content must precede cluster coordinates", first.top < coords.fetchSemanticsNode().boundsInRoot.top)
        tap(label(R.string.maps_view_on_map))
        compose.onNodeWithText(label(R.string.maps_show_list)).assertIsDisplayed()
        compose.onNodeWithText("4 items").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cluster of 4 items", substring = true).assertIsSelected()
        compose.runOnIdle {
            assertEquals(lat, store.cameraFor(MapScope.Journal)?.centerLatE7)
            assertEquals(lon, store.cameraFor(MapScope.Journal)?.centerLonE7)
        }
        tap("Quiet reading room")
        compose.runOnIdle { assertEquals(KladdeRoute.EntryDetail(secondId), nav.visible.value.route) }
        back(route)
        compose.onNodeWithText("4 items").assertIsDisplayed()
        compose.onNodeWithText("Quiet reading room").assertIsDisplayed()
        compose.onNodeWithContentDescription("Cluster of 4 items", substring = true).assertIsSelected()
        capture("selected-map-back.png")
    }

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("kladdeMapRecallEvidence") != "disposable") return
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(Build.PRODUCT.startsWith("sdk_") && Build.VERSION.SDK_INT == 37)
        check(context.packageName == "com.kladde.app.debug")
        val dir = File(context.filesDir, "map-recall-evidence")
        check(dir.isDirectory || dir.mkdirs())
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try {
            File(dir, name).outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
