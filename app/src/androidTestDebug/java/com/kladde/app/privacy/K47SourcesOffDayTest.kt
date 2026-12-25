package com.kladde.app.privacy

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.MatrixCursor
import android.net.Uri
import android.util.Log
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.KladdeDatabaseFactory
import com.kladde.app.database.PlaceSource
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DaySource
import com.kladde.app.day.DayTimeline
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.events.CalendarId
import com.kladde.app.events.CalendarInstance
import com.kladde.app.events.CalendarOccurrenceId
import com.kladde.app.events.CalendarProvider
import com.kladde.app.events.CalendarRange
import com.kladde.app.events.CalendarSelection
import com.kladde.app.events.VisibleCalendar
import com.kladde.app.events.rememberDayCalendarOpener
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.DayLibraryCount
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.gallery.rememberDayPhotoLane
import com.kladde.app.health.HealthKind
import com.kladde.app.health.HealthResult
import com.kladde.app.health.rememberDayHealthLane
import com.kladde.app.links.LinkPreviewClient
import com.kladde.app.links.LinkPreviewSession
import com.kladde.app.links.journalLinks
import com.kladde.app.maps.MapTileSession
import com.kladde.app.maps.TileKey
import com.kladde.app.maps.TileResult
import com.kladde.app.settings.TemperatureUnit
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.vault.VaultSession
import com.kladde.app.visits.SavedVisits
import com.kladde.app.visits.observeVisitDayLane
import com.kladde.app.weather.DayWeather
import com.kladde.app.weather.WeatherClient
import com.kladde.app.weather.WeatherHttpResponse
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class K47SourcesOffDayTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun freshAndReopenedDayShowTheSavedPostWithNoOptionalReads(): Unit =
        runBlocking {
            assumeTrue(InstrumentationRegistry.getArguments().getString("k47SourcesOff") == "disposable")
            val context = ApplicationProvider.getApplicationContext<Context>()
            val generation = UUID.randomUUID().toString()
            val key = ByteArray(32).also(SecureRandom()::nextBytes)
            val session = VaultSession(generation, key)
            val zone = ZoneOffset.UTC
            val whenSaved = Instant.parse("2026-10-21T10:00:00Z")
            val day = whenSaved.atZone(zone).toLocalDate()
            val post = "Synthetic saved Day post"
            val event = "Synthetic Calendar opt-in control"
            val openDay = "Open saved day"
            val calls = Calls()
            try {
                val db = KladdeDatabaseFactory.openForSession(context, session, VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val draft = checkNotNull(entries.begin(DraftSlot.New, EntryMoment.fromInstant(whenSaved, zone)))
                val saved =
                    checkNotNull(
                        entries.autosave(
                            draft.stamp.id,
                            1,
                            draft.payload.copy(
                                body = post,
                                place = DraftPlace(13_000_000, 21_000_000, PlaceSource.MANUAL.code, "Synthetic place"),
                            ),
                        ),
                    )
                assertTrue(entries.publish(saved.stamp) is PublishResult.Published)
                val store = VaultSourceConsentStore(db, session)

                suspend fun newGate() =
                    SourceConsentGate.open(store) { SourceAccess.READY }.also {
                        it.setForeground(true)
                        session.registerResource(it)
                    }
                val firstGate = newGate()
                var consent by mutableStateOf(firstGate)
                var showingDay by mutableStateOf(false)
                val photoContext = isolatedPhotoContext(context, calls)
                val calendar =
                    object : CalendarProvider {
                        override suspend fun visibleCalendars(): List<VisibleCalendar> {
                            calls.calendars.incrementAndGet()
                            return listOf(VisibleCalendar(CalendarId(7), "Synthetic"))
                        }

                        override suspend fun instances(
                            range: CalendarRange,
                            selected: Set<CalendarId>,
                            occurrence: CalendarOccurrenceId?,
                        ): List<CalendarInstance> {
                            calls.events.incrementAndGet()
                            val end = whenSaved.plusSeconds(1_800)
                            check(CalendarId(7) in selected && whenSaved >= range.start && end <= range.endExclusive)
                            return listOf(
                                CalendarInstance(
                                    calendarId = CalendarId(7),
                                    eventId = 11,
                                    beginMs = whenSaved.plusSeconds(60).toEpochMilli(),
                                    endMs = end.toEpochMilli(),
                                    allDay = false,
                                    title = event,
                                    canceled = false,
                                ),
                            )
                        }
                    }
                val visits =
                    SavedVisits { _, _ ->
                        calls.visitReads.incrementAndGet()
                        emptyList()
                    }
                val weather =
                    WeatherClient(
                        transport = {
                            calls.weather.incrementAndGet()
                            WeatherHttpResponse(404)
                        },
                        todayProvider = { day.plusDays(7) },
                    )
                val clock = FeedClock(day, true, context.resources.configuration.locales[0], zone)
                val repo = DayRepository(db, session)
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        if (!showingDay) {
                            Button(onClick = { showingDay = true }) { Text(openDay) }
                        } else {
                            val active = consent
                            val initial = remember { DayTimeline.open(day, zone) }
                            val sources = remember(initial.request) { DayTimelineLanes(initial) }
                            val timeline by sources.timeline.collectAsState()
                            val journal by remember(initial.request) { repo.observe(initial.request) }.collectAsState(null)
                            val gallery = remember(active) { MediaStoreDayGallery(photoContext, active) }
                            val photoLane = rememberDayPhotoLane(gallery, sources) { showingDay }
                            val calendarOpener =
                                rememberDayCalendarOpener(
                                    active,
                                    calendar,
                                    sources,
                                    0,
                                    { showingDay },
                                    remember { MutableStateFlow(CalendarSelection(setOf(CalendarId(7)))) },
                                ) {
                                    error("No external viewer is part of this fixture")
                                }
                            rememberDayHealthLane(
                                active,
                                { kind, _ ->
                                    calls.health.getValue(kind).incrementAndGet()
                                    HealthResult.Missing
                                },
                                sources,
                                0,
                                {
                                    calls.healthAvailability.incrementAndGet()
                                    true
                                },
                            )
                            LaunchedEffect(active, sources) {
                                observeVisitDayLane(
                                    active,
                                    {
                                        calls.visitChanges.incrementAndGet()
                                        flowOf(Unit)
                                    },
                                    visits,
                                    newTicket = { sources.load(DaySource.VISITS) },
                                    publish = { ticket, result -> sources.publish(ticket, result) },
                                    invalidate = { ticket -> sources.invalidate(ticket) },
                                )
                            }
                            DayDetailScreen(
                                timeline = journal?.let(timeline::updateJournal) ?: timeline,
                                failed = false,
                                clock = clock,
                                author = "Synthetic",
                                authorPortrait = null,
                                media = db.media,
                                useFahrenheit = false,
                                onBack = { showingDay = false },
                                onPreviousDay = null,
                                onNextDay = null,
                                onAdd = {},
                                onOpenEntry = {},
                                onOpenPerson = {},
                                onOpenTag = {},
                                onOpenMood = { _, _ -> },
                                onRetry = {},
                                onOpenSource = calendarOpener,
                                libraryCount = { DayLibraryCount(photoLane) },
                                weatherContent = {
                                    DayWeather(
                                        initial.request,
                                        it.weatherPlaces,
                                        active,
                                        TemperatureUnit.CELSIUS,
                                        routeIsCurrent = { showingDay },
                                        client = weather,
                                    )
                                },
                            )
                        }
                    }
                }

                fun showDay() {
                    compose.onNodeWithText(openDay).performClick()
                    compose.waitUntil(8_000) { shown(post) }
                    compose.onNodeWithText(post).assertIsDisplayed()
                }

                fun assertStillOff() {
                    compose.waitForIdle()
                    assertFalse(shown(event))
                    assertFalse(shown(context.getString(R.string.weather_show_action)))
                    assertTrue(
                        consent.states.value.values
                            .all { !it.enabled && it.access == SourceAccess.DISABLED },
                    )
                    calls.assertNoNonCalendarReads()
                }

                assertStillOff()
                showDay()
                assertStillOff()
                assertEquals(listOf(0, 0), calls.calendar())
                assertExplicitNetworkGuards(firstGate, calls)

                assertTrue(firstGate.setEnabled(JournalSource.CALENDAR, true))
                compose.waitUntil(8_000) { shown(event) }
                compose.onNodeWithText(event).assertIsDisplayed()
                assertEquals(listOf(1, 1), calls.calendar())
                calls.assertNoNonCalendarReads()
                assertTrue(firstGate.setEnabled(JournalSource.CALENDAR, false))
                compose.waitUntil(8_000) { !shown(event) }
                assertStillOff()
                compose.onNodeWithText(post).assertIsDisplayed()

                compose.onNodeWithContentDescription(context.getString(R.string.action_back)).performClick()
                compose.onNodeWithText(openDay).assertIsDisplayed()
                val reopened = newGate()
                compose.runOnIdle { consent = reopened }
                firstGate.close()
                assertStillOff()
                showDay()
                assertStillOff()
                assertExplicitNetworkGuards(reopened, calls)
                assertEquals(listOf(1, 1), calls.calendar())
                calls.assertNoNonCalendarReads()
                Log.i("K47_SOURCES_OFF", "savedDayReopened=true allOffReads=0 calendarOnlyControl=1 revokedAndPersisted=true")
            } finally {
                session.close()
                context.deleteDatabase(KladdeDatabase.fileNameForGeneration(generation))
                key.fill(0)
            }
        }

    private fun shown(label: String) = compose.onAllNodesWithText(label).fetchSemanticsNodes().isNotEmpty()

    private suspend fun assertExplicitNetworkGuards(
        consent: SourceConsentGate,
        calls: Calls,
    ) {
        MapTileSession(consent, transport = {
            calls.maps.incrementAndGet()
            null
        }).use { tiles ->
            assertEquals(TileResult.Unavailable, tiles.loadTile(TileKey(0, 0, 0)))
        }
        val link = journalLinks("https://example.com/journal").single()
        val preview =
            LinkPreviewSession(
                consent,
                LinkPreviewClient(transport = { _, _, _ ->
                    calls.links.incrementAndGet()
                    null
                }),
            )
        assertFalse(preview.fetch(link) { error("Disabled preview published a result") })
    }

    private class Calls {
        val photos = AtomicInteger()
        val calendars = AtomicInteger()
        val events = AtomicInteger()
        val health = HealthKind.entries.associateWith { AtomicInteger() }
        val healthAvailability = AtomicInteger()
        val visitChanges = AtomicInteger()
        val visitReads = AtomicInteger()
        val weather = AtomicInteger()
        val maps = AtomicInteger()
        val links = AtomicInteger()

        fun calendar() = listOf(calendars.get(), events.get())

        fun assertNoNonCalendarReads() {
            val reads =
                mapOf(
                    "photos" to photos,
                    "health availability" to healthAvailability,
                    "visit subscription" to visitChanges,
                    "visit read" to visitReads,
                    "weather" to weather,
                    "tiles" to maps,
                    "link preview" to links,
                ) + health.mapKeys { (kind, _) -> kind.name }
            reads.forEach { (lane, calls) -> assertEquals("$lane must not be read", 0, calls.get()) }
        }
    }

    private fun isolatedPhotoContext(
        context: Context,
        calls: Calls,
    ): Context {
        val provider =
            object : ContentProvider() {
                override fun onCreate() = true

                override fun query(
                    uri: Uri,
                    projection: Array<out String>?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                    sortOrder: String?,
                ): MatrixCursor {
                    calls.photos.incrementAndGet()
                    return MatrixCursor(projection.orEmpty())
                }

                override fun getType(uri: Uri): String? = null

                override fun insert(
                    uri: Uri,
                    values: ContentValues?,
                ): Uri? = error("Unexpected photo write")

                override fun update(
                    uri: Uri,
                    values: ContentValues?,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = error("Unexpected photo write")

                override fun delete(
                    uri: Uri,
                    selection: String?,
                    selectionArgs: Array<out String>?,
                ): Int = error("Unexpected photo write")
            }
        val isolatedResolver = ContentResolver.wrap(provider)
        return object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this

            override fun getContentResolver(): ContentResolver = isolatedResolver
        }
    }
}
