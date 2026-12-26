package com.kladde.app.maps

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.database.NamedPlaceRow
import com.kladde.app.database.PlaceSource
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

class MapNamedPlacesTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val scope = MapScope.Journal
    private val route = KladdeRoute.MapView("journal", null)

    private fun nameLabel(id: Int) = context.getString(id)

    private fun waitFor(label: String) {
        compose.waitUntil(8_000) { compose.onNodeWithText(label).isDisplayed() }
        compose.onNodeWithText(label).assertIsDisplayed()
    }

    private fun tap(label: String) = compose.onNodeWithText(label).assertIsDisplayed().performTouchInput { click() }

    @Test
    fun realSavedNameAloneIsNotEmptyAndPhysicalEntryBackPreservesMixedList() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val day = Instant.parse("2026-12-25T12:00:00Z")
                val labelOnly = DraftPlace(null, null, PlaceSource.MANUAL.code, "paperonlyatrium")
                val mapped = DraftPlace(482_000_000, -1_232_000_000, PlaceSource.MANUAL.code, "opalplace")
                val body = "A fictional read before class"
                val first = publish(entries, body, labelOnly, day)
                val maps = MapRepository(db, fixture.session)
                val details = DetailRepository(db, fixture.session)
                val points = maps.observePoints(scope, includeVisits = false)
                val namedPages = { cursor: NamedPlaceCursor? -> maps.observeNamedPlaces(scope, cursor) }
                val camera = MapCameraStore()
                val navigation =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(route)
                    }
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        val visible by navigation.visible.collectAsState()
                        BackHandler(enabled = visible.canGoBack, onBack = navigation::back)
                        when (val current = visible.route) {
                            route -> {
                                MapScreen(
                                    scope,
                                    points,
                                    null,
                                    camera,
                                    onClose = navigation::back,
                                    onOpenEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                                    namedPages = namedPages,
                                )
                            }

                            is KladdeRoute.EntryDetail -> {
                                EntryDetailScreen(
                                    current.entryId,
                                    details,
                                    entries,
                                    onClose = navigation::back,
                                    onEdit = {},
                                )
                            }

                            else -> {
                                error("Unexpected fixture route")
                            }
                        }
                    }
                }
                waitFor("paperonlyatrium")
                compose.onNodeWithText(nameLabel(R.string.maps_no_pin)).assertIsDisplayed()
                compose.onNodeWithText(nameLabel(R.string.maps_empty_title)).assertDoesNotExist()
                compose.onNodeWithText(nameLabel(R.string.maps_show_list)).assertDoesNotExist()
                compose.onNodeWithText(nameLabel(R.string.maps_view_on_map)).assertDoesNotExist()
                tap("paperonlyatrium")
                compose.waitUntil(8_000) { navigation.visible.value.route == KladdeRoute.EntryDetail(first) }
                waitFor(body)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) { navigation.visible.value.route == route }
                waitFor("paperonlyatrium")

                publish(entries, "A fictional walk after class", mapped, day.plusSeconds(60))
                waitFor("opalplace")
                waitFor("paperonlyatrium")
                tap(nameLabel(R.string.maps_show_map))
                compose.onNodeWithText("paperonlyatrium").assertDoesNotExist()
                tap(nameLabel(R.string.maps_show_list))
                waitFor("opalplace")
                waitFor("paperonlyatrium")
                assertEquals(listOf("opalplace"), maps.readPoints(scope, includeVisits = false).map { it.label })
            }
        }

    @Test
    fun mixedGridDoesNotReadNamesUntilListAndANameFailureDoesNotEraseMappedRows() {
        val points = listOf(MapPoint("entry:mapped", 482_000_000, -1_232_000_000, "Coordinate fixture", "2026-12-25", entryId = "mapped"))
        val calls = AtomicInteger()
        val names: (NamedPlaceCursor?) -> Flow<NamedPlacePage> = {
            flow {
                if (calls.incrementAndGet() == 1) throw IOException("synthetic name read fault")
                emit(NamedPlacePage(listOf(NamedPlaceRow("unpinned", "2026-12-25", 1, "Named fixture")), null))
            }
        }
        var opened: String? = null
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                MapScreenContent(
                    scope,
                    points,
                    tilesEnabled = false,
                    onClose = {},
                    onOpenEntry = { opened = it },
                    namedPages = names,
                )
            }
        }
        waitFor(nameLabel(R.string.maps_show_list))
        assertEquals(0, calls.get())
        tap(nameLabel(R.string.maps_show_list))
        waitFor("Coordinate fixture")
        waitFor(nameLabel(R.string.maps_read_failed))
        compose.onNodeWithText(nameLabel(R.string.maps_empty_title)).assertDoesNotExist()
        tap(nameLabel(R.string.action_retry))
        waitFor("Named fixture")
        waitFor("Coordinate fixture")
        tap("Named fixture")
        compose.runOnIdle { assertEquals("unpinned", opened) }
        assertEquals(2, calls.get())
    }

    @Test
    fun nextPageAndChildBackKeepOnlyTheExactSelectedPageCursor() {
        val store = MapCameraStore()
        val firstId = "11111111-1111-1111-1111-111111111111"
        val secondId = "22222222-2222-2222-2222-222222222222"
        val cursor = NamedPlaceCursor("2026-12-25", 10L, firstId)
        val first = NamedPlaceRow(firstId, "2026-12-25", 10, "First page fixture")
        val second = NamedPlaceRow(secondId, "2026-12-24", 9, "Second page fixture")
        val names: (NamedPlaceCursor?) -> Flow<NamedPlacePage> = {
            flowOf(
                if (it == null) {
                    NamedPlacePage(listOf(first), cursor)
                } else {
                    check(it == cursor)
                    NamedPlacePage(listOf(second), null)
                },
            )
        }
        val navigation =
            KladdeNavigationState().apply {
                setPrivateVisible(true)
                navigate(route)
            }
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                val visible by navigation.visible.collectAsState()
                BackHandler(enabled = visible.canGoBack, onBack = navigation::back)
                when (visible.route) {
                    route -> {
                        MapScreenContent(
                            scope,
                            emptyList(),
                            tilesEnabled = false,
                            cameraStore = store,
                            onClose = navigation::back,
                            onOpenEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                            namedPages = names,
                        )
                    }

                    is KladdeRoute.EntryDetail -> {
                        Text("Synthetic entry reader")
                    }

                    else -> {
                        error("Unexpected fixture route")
                    }
                }
            }
        }
        waitFor("First page fixture")
        tap(nameLabel(R.string.maps_names_next))
        waitFor("Second page fixture")
        compose.onNodeWithText("First page fixture").assertDoesNotExist()
        assertEquals(listOf(cursor), store.namedPagesFor(scope))
        tap("Second page fixture")
        compose.waitUntil(8_000) { navigation.visible.value.route == KladdeRoute.EntryDetail(secondId) }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        waitFor("Second page fixture")
        tap(nameLabel(R.string.maps_names_previous))
        waitFor("First page fixture")
        assertTrue(store.namedPagesFor(scope).isEmpty())
        store.clear()
        assertTrue(store.namedPagesFor(scope).isEmpty())
    }

    @Test
    fun trueEmptyWaitsForNamedReadAndDoesNotInventAList() {
        val pending = kotlinx.coroutines.CompletableDeferred<NamedPlacePage>()
        val names: (NamedPlaceCursor?) -> Flow<NamedPlacePage> = { flow { emit(pending.await()) } }
        compose.setContent {
            KladdeTheme(reducedMotion = true) {
                MapScreenContent(scope, emptyList(), tilesEnabled = false, onClose = {}, namedPages = names)
            }
        }
        waitFor(nameLabel(R.string.maps_loading))
        compose.onNodeWithText(nameLabel(R.string.maps_empty_title)).assertDoesNotExist()
        pending.complete(NamedPlacePage(emptyList(), null))
        waitFor(nameLabel(R.string.maps_empty_title))
        compose.onNodeWithText(nameLabel(R.string.maps_saved_names)).assertDoesNotExist()
        compose.onNodeWithText(nameLabel(R.string.maps_show_list)).assertDoesNotExist()
    }

    @Test
    fun exactLocalScopePageAndDeleteNeverTurnANameIntoAPoint() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val maps = MapRepository(db, fixture.session)
                val day = Instant.parse("2026-12-25T12:00:00Z")
                val ids =
                    (0..32).map { index ->
                        publish(
                            entries,
                            "Fictional body $index",
                            DraftPlace(null, null, PlaceSource.MANUAL.code, "Name $index"),
                            day.plusSeconds(index.toLong()),
                        )
                    }
                val previousMonth =
                    publish(
                        entries,
                        "Fictional other month",
                        DraftPlace(null, null, PlaceSource.MANUAL.code, "November name"),
                        Instant.parse("2026-11-25T12:00:00Z"),
                    )
                val mapped =
                    publish(
                        entries,
                        "Fictional coordinate",
                        DraftPlace(482_000_000, -1_232_000_000, PlaceSource.MANUAL.code, "Mapped name"),
                        day,
                    )
                val first = maps.readNamedPlaces(scope, null)
                assertEquals(ids.reversed().take(32), first.rows.map { it.entryId })
                val second = maps.readNamedPlaces(scope, checkNotNull(first.next))
                assertEquals(listOf(ids.first(), previousMonth), second.rows.map { it.entryId })
                assertNull(second.next)
                val dayScope = MapScope.Day("2026-12-25")
                val dayPage = maps.readNamedPlaces(dayScope, null)
                assertEquals(ids.reversed().take(32), dayPage.rows.map { it.entryId })
                assertEquals(listOf(ids.first()), maps.readNamedPlaces(dayScope, checkNotNull(dayPage.next)).rows.map { it.entryId })
                assertEquals(dayPage, maps.readNamedPlaces(MapScope.Month("2026-12"), null))
                assertEquals(listOf(previousMonth), maps.readNamedPlaces(MapScope.Month("2026-11"), null).rows.map { it.entryId })
                assertEquals(listOf(ids.first()), maps.readNamedPlaces(MapScope.Entry(ids.first()), null).rows.map { it.entryId })
                assertTrue(maps.readNamedPlaces(MapScope.Entry(mapped), null).rows.isEmpty())
                assertEquals(listOf(mapped), maps.readPoints(scope, includeVisits = false).mapNotNull { it.entryId })
                assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(checkNotNull(entries.deletionImpact(ids.first()))))
                assertTrue(maps.readNamedPlaces(MapScope.Entry(ids.first()), null).rows.isEmpty())
                assertNull(maps.readNamedPlaces(dayScope, null).next)
            }
        }

    private suspend fun publish(
        entries: EntriesRepository,
        body: String,
        place: DraftPlace,
        instant: Instant,
    ): String {
        val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(instant, ZoneOffset.UTC)))
        val stamp =
            checkNotNull(
                entries.autosave(
                    draft.stamp.id,
                    1,
                    draft.payload.copy(body = body, place = place, manualPlace = true),
                ),
            ).stamp
        return (entries.publish(stamp) as PublishResult.Published).entryId
    }
}
