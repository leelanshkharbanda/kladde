package com.kladde.app.maps

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageBitmapConfig
import androidx.compose.ui.graphics.colorspace.ColorSpace
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.navigation.RouteSanitizer
import com.kladde.app.placement.ManualPlace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MapsContractTest {
    @Test
    fun nearbyPointsFormOneClusterWithExactTwoMatchingItems() {
        val p1 = MapPoint("entry:1", 525_200_000, 134_050_000, "Coffee", "2026-10-21", entryId = "1")
        val p2 = MapPoint("entry:2", 525_210_000, 134_060_000, "Bookshop", "2026-10-20", entryId = "2")
        val far = MapPoint("entry:3", 488_566_000, 23_522_000, "Station", "2026-10-18", entryId = "3")

        val clusters = LocalMapClusterer.cluster(listOf(p1, p2, far), cellSizeE7 = 50_000)
        assertEquals(2, clusters.size)
        val pairCluster = clusters.single { it.count == 2 }
        assertEquals(listOf("entry:1", "entry:2"), pairCluster.points.map { it.id })
    }

    @Test
    fun identicalCoordinatesKeepTwoEntriesAndOnePhotoReachableEvenAtMaxZoom() {
        val lat = 525_200_000
        val lon = 134_050_000
        val e1 = MapPoint("entry:a", lat, lon, "Morning note", "2026-10-21", MapPointKind.ENTRY, entryId = "a")
        val e2 = MapPoint("entry:b", lat, lon, "Evening note", "2026-10-21", MapPointKind.ENTRY, entryId = "b")
        val photo = MapPoint("photo:p1", lat, lon, "Morning note", "2026-10-21", MapPointKind.PHOTO, entryId = "a", mediaId = "p1")

        val maxZoomCell = LocalMapClusterer.cellSizeForZoom(MapProjection.MAX_ZOOM)
        val clusters = LocalMapClusterer.cluster(listOf(photo, e2, e1), cellSizeE7 = maxZoomCell)
        assertEquals(1, clusters.size)
        assertEquals(3, clusters.single().count)
        assertEquals(
            listOf("entry:a", "entry:b", "photo:p1"),
            clusters.single().points.map { it.id },
        )
        val fitted = MapProjection.fitCamera(listOf(e1, e2, photo))
        assertEquals(lat, fitted.centerLatE7)
        assertEquals(lon, fitted.centerLonE7)
        assertEquals(14f, fitted.zoom, 0.001f)
    }

    @Test
    fun emptySetReturnsNoClustersAndSafeDefaultCamera() {
        assertTrue(LocalMapClusterer.cluster(emptyList()).isEmpty())
        assertEquals(MapProjection.DEFAULT_CAMERA, MapProjection.fitCamera(emptyList()))
        assertTrue(MapProjection.visibleTiles(MapProjection.DEFAULT_CAMERA, 0, 0).isEmpty())
    }

    @Test
    fun antimeridianCoordinatesNormalizeFitTightlyAndProjectAdjacent() {
        // +180 and -180 represent the exact same meridian and land in the same cluster cell.
        val eastPole = MapPoint("e-pos", 0, 1_800_000_000, "East edge", "2026-10-21")
        val westPole = MapPoint("e-neg", 0, -1_800_000_000, "West edge", "2026-10-20")
        val seamClusters = LocalMapClusterer.cluster(listOf(eastPole, westPole))
        assertEquals(1, seamClusters.size)
        assertEquals(2, seamClusters.single().count)

        // Two points straddling the antimeridian at +179.99 and -179.99 fit tightly near +-180, not 0.
        val westSide = MapPoint("w", -168_000_000, 1_799_900_000, "Taveuni East", "2026-10-21")
        val eastSide = MapPoint("e", -168_000_000, -1_799_900_000, "Taveuni West", "2026-10-21")
        val fitted = MapProjection.fitCamera(listOf(westSide, eastSide))
        assertTrue("Expected zoom > 8 across antimeridian, got ${fitted.zoom}", fitted.zoom > 8f)
        assertTrue(
            "Expected center near +-180 deg, got ${fitted.centerLonE7}",
            kotlin.math.abs(fitted.centerLonE7) > 1_790_000_000,
        )

        val pWest = MapProjection.project(westSide.latE7, westSide.lonE7, fitted, 400f, 400f)
        val pEast = MapProjection.project(eastSide.latE7, eastSide.lonE7, fitted, 400f, 400f)
        assertTrue(
            "Points across antimeridian should fit inside viewport: west=${pWest.x}, east=${pEast.x}",
            pWest.x in 0f..400f && pEast.x in 0f..400f && kotlin.math.abs(pWest.x - pEast.x) < 250f,
        )

        val tiles = MapProjection.visibleTiles(MapCamera(0, -1_800_000_000, 4f), 512, 512)
        assertTrue(tiles.isNotEmpty())
        assertTrue(tiles.all { it.x in 0 until (1 shl it.z) && it.y in 0 until (1 shl it.z) })
    }

    @Test
    fun tilePolicyExcludesNoteTextAndValidatesBounds() {
        val url = MapTilePolicy.tileUrl(TileKey(12, 2200, 1343))
        assertNotNull(url)
        assertEquals("https://tile.openstreetmap.org/12/2200/1343.png", url.toString())
        assertNull(url?.query)
        assertNull(MapTilePolicy.tileUrl(TileKey(-1, 0, 0)))
        assertNull(MapTilePolicy.tileUrl(TileKey(2, 4, 0)))
        assertNull(MapTilePolicy.tileUrl(TileKey(2, 0, 4)))
        assertEquals("© OpenStreetMap contributors", MapTilePolicy.ATTRIBUTION)
        assertEquals("https://operations.osmfoundation.org/policies/tiles/", MapTilePolicy.POLICY_URL)
        assertEquals("online_maps_openstreetmap_v1", JournalSource.MAPS.setting)
        assertTrue(MapTilePolicy.USER_AGENT.startsWith("Kladde/"))
        assertTrue(MapTilePolicy.isAllowedMime("image/png"))
        assertTrue(MapTilePolicy.isAllowedMime("IMAGE/WEBP"))
        assertFalse(MapTilePolicy.isAllowedMime("text/html"))
        assertFalse(MapTilePolicy.isAllowedMime("application/json"))
    }

    @Test
    fun legacyOpenFreeMapConsentKeyFailsClosedUntilExplicitOsmOptInThenRevokes() =
        runTest {
            val rawPrefs =
                mutableMapOf(
                    "source_consent_v1_online_maps_openfreemap_v1" to "on",
                    "source_consent_v1_calendar" to "on",
                )
            val store =
                object : SourceConsentStore {
                    override suspend fun enabled(): Set<JournalSource> =
                        JournalSource.entries.filterTo(mutableSetOf()) {
                            rawPrefs["source_consent_v1_${it.setting}"] == "on"
                        }

                    override suspend fun write(
                        source: JournalSource,
                        enabled: Boolean,
                    ) {
                        rawPrefs["source_consent_v1_${source.setting}"] = if (enabled) "on" else "off"
                    }
                }
            val gate = SourceConsentGate.open(store) { SourceAccess.READY }
            gate.setForeground(true)

            val requests = AtomicInteger(0)
            val session =
                MapTileSession(
                    consent = gate,
                    transport = {
                        requests.incrementAndGet()
                        byteArrayOf(1, 2, 3, 4)
                    },
                    decode = { FakeImageBitmap() },
                )

            // Prior OpenFreeMap grant does NOT enable OpenStreetMap tile requests
            val key = TileKey(10, 550, 335)
            assertFalse(gate.status(JournalSource.MAPS).enabled)
            assertTrue(gate.status(JournalSource.CALENDAR).enabled)
            assertEquals(TileResult.Unavailable, session.loadTile(key))
            assertEquals(0, requests.get())
            assertEquals(0, session.cachedTileCount())
            assertNull(rawPrefs["source_consent_v1_online_maps_openstreetmap_v1"])

            // Explicit new opt-in enables OpenStreetMap requests and writes distinct key
            assertTrue(gate.setEnabled(JournalSource.MAPS, true))
            assertEquals("on", rawPrefs["source_consent_v1_online_maps_openstreetmap_v1"])
            assertTrue(session.loadTile(key) is TileResult.Ready)
            assertEquals(1, requests.get())
            assertEquals(1, session.cachedTileCount())

            // Revoking clears cache, blocks further requests, and leaves unrelated grants untouched
            assertTrue(gate.setEnabled(JournalSource.MAPS, false))
            assertEquals("off", rawPrefs["source_consent_v1_online_maps_openstreetmap_v1"])
            assertEquals(0, session.cachedTileCount())
            assertEquals(TileResult.Unavailable, session.loadTile(key))
            assertEquals(1, requests.get())
            assertTrue(gate.status(JournalSource.CALENDAR).enabled)

            session.close()
            gate.close()
        }

    @Test
    fun revokingConsentCancelsInFlightTileLoadWithoutCaching() =
        runTest {
            val store = InMemoryConsentStore()
            val gate = SourceConsentGate.open(store) { SourceAccess.READY }
            gate.setForeground(true)
            assertTrue(gate.setEnabled(JournalSource.MAPS, true))

            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<ByteArray?>()
            val cancelled = AtomicBoolean(false)
            val session =
                MapTileSession(
                    consent = gate,
                    transport = {
                        started.complete(Unit)
                        try {
                            release.await()
                        } finally {
                            cancelled.set(true)
                        }
                    },
                    decode = { FakeImageBitmap() },
                )

            val key = TileKey(10, 550, 335)
            val deferred = async { session.loadTile(key) }
            started.await()
            assertTrue(gate.setEnabled(JournalSource.MAPS, false))
            release.complete(byteArrayOf(1, 2, 3))

            assertEquals(TileResult.Unavailable, deferred.await())
            assertTrue(cancelled.get())
            assertEquals(0, session.cachedTileCount())
            assertNull(session.cachedTile(key))

            session.close()
            gate.close()
        }

    @Test
    fun tileSessionMakesNoRequestsBeforeConsentHandlesMissingTilesAndClearsOnDisable() =
        runTest {
            val store = InMemoryConsentStore()
            val gate = SourceConsentGate.open(store) { SourceAccess.READY }
            gate.setForeground(true)

            val requests = AtomicInteger(0)
            var returnBytes: ByteArray? = byteArrayOf(1, 2, 3, 4)
            val fakeBitmap = FakeImageBitmap()
            val session =
                MapTileSession(
                    consent = gate,
                    transport = {
                        requests.incrementAndGet()
                        returnBytes
                    },
                    decode = { if (it.isNotEmpty()) fakeBitmap else null },
                )

            // Default consent is off -> zero tile requests
            val key = TileKey(10, 550, 335)
            assertEquals(TileResult.Unavailable, session.loadTile(key))
            assertEquals(0, requests.get())
            assertEquals(0, session.cachedTileCount())

            // Enable online maps -> tile loads and caches
            assertTrue(gate.setEnabled(JournalSource.MAPS, true))
            val ready = session.loadTile(key)
            assertTrue(ready is TileResult.Ready)
            assertEquals(1, requests.get())
            assertEquals(1, session.cachedTileCount())

            // Missing tile returns Unavailable cleanly without caching
            returnBytes = null
            val missingKey = TileKey(10, 551, 335)
            assertEquals(TileResult.Unavailable, session.loadTile(missingKey))
            assertEquals(2, requests.get())
            assertEquals(1, session.cachedTileCount())

            // Disable online maps while viewing a cluster -> cache clears immediately, no further requests
            assertTrue(gate.setEnabled(JournalSource.MAPS, false))
            assertEquals(0, session.cachedTileCount())
            assertNull(session.cachedTile(key))
            returnBytes = byteArrayOf(5, 6, 7, 8)
            assertEquals(TileResult.Unavailable, session.loadTile(key))
            assertEquals(2, requests.get())

            session.close()
            gate.close()
        }

    @Test
    fun scopesAndManualPickerRemainValidWithoutLocationAccess() {
        val routes =
            listOf(
                MapScope.Journal,
                MapScope.Month("2026-10"),
                MapScope.Day("2026-10-21"),
                MapScope.Entry("11111111-1111-1111-1111-111111111111"),
            )
        routes.forEach { scope ->
            val route = scope.toRoute()
            assertTrue("Route should be valid: $route", RouteSanitizer.isValid(route))
            assertEquals(scope, MapScope.fromRoute(route))
        }
        assertEquals(MapScope.Journal, MapScope.fromRoute(KladdeRoute.MapView("unknown", null)))

        // EntryPhoto route validates both UUIDs strictly
        val entryPhotoValid =
            KladdeRoute.EntryPhoto(
                "11111111-1111-1111-1111-111111111111",
                "22222222-2222-2222-2222-222222222222",
            )
        assertTrue(RouteSanitizer.isValid(entryPhotoValid))
        assertFalse(RouteSanitizer.isValid(KladdeRoute.EntryPhoto("bad", "22222222-2222-2222-2222-222222222222")))
        assertFalse(RouteSanitizer.isValid(KladdeRoute.EntryPhoto("11111111-1111-1111-1111-111111111111", "bad")))

        // Revoked location access still allows manual coordinates picked from map
        val resolved = ManualPlace.resolve("Harbor", "53.5511", "9.9937")
        assertTrue(resolved is ManualPlace.Ready)
    }

    @Test
    fun cameraStorePreservesCameraAndClusterPerScopeAcrossReturn() {
        val store = MapCameraStore()
        val journalCamera = MapCamera(525_200_000, 134_050_000, 11f)
        val dayCamera = MapCamera(488_566_000, 23_522_000, 13f)
        store.saveCamera(MapScope.Journal, journalCamera)
        store.saveSelectedCluster(MapScope.Journal, "cell:1:2")
        store.saveCamera(MapScope.Day("2026-10-21"), dayCamera)
        store.saveListMode(MapScope.Journal, true)

        assertTrue(store.showsList(MapScope.Journal))
        assertFalse(store.showsList(MapScope.Day("2026-10-21")))
        assertEquals(journalCamera, store.cameraFor(MapScope.Journal))
        assertEquals("cell:1:2", store.selectedClusterFor(MapScope.Journal))
        assertEquals(dayCamera, store.cameraFor(MapScope.Day("2026-10-21")))
        assertNull(store.selectedClusterFor(MapScope.Day("2026-10-21")))
        store.saveListMode(MapScope.Journal, false)
        assertFalse(store.showsList(MapScope.Journal))
        store.saveListMode(MapScope.Day("2026-10-21"), true)

        store.clear()
        assertFalse(store.showsList(MapScope.Day("2026-10-21")))
        assertNull(store.cameraFor(MapScope.Journal))
        assertNull(store.selectedClusterFor(MapScope.Journal))
    }

    private class InMemoryConsentStore : SourceConsentStore {
        private val enabled = mutableSetOf<JournalSource>()

        override suspend fun enabled(): Set<JournalSource> = enabled.toSet()

        override suspend fun write(
            source: JournalSource,
            enabled: Boolean,
        ) {
            if (enabled) this.enabled.add(source) else this.enabled.remove(source)
        }
    }

    private class FakeImageBitmap : ImageBitmap {
        override val width: Int = 256
        override val height: Int = 256
        override val config: ImageBitmapConfig = ImageBitmapConfig.Argb8888
        override val colorSpace: ColorSpace = androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
        override val hasAlpha: Boolean = true

        override fun readPixels(
            buffer: IntArray,
            startX: Int,
            startY: Int,
            width: Int,
            height: Int,
            bufferOffset: Int,
            stride: Int,
        ) = Unit

        override fun prepareToDraw() = Unit
    }
}
