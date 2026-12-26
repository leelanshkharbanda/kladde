package com.kladde.app.journeys

import android.graphics.Bitmap
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.calendar.inCalendarMonth
import com.kladde.app.calendar.toCalendarDays
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.VaultSourceConsentStore
import com.kladde.app.database.PlaceSource
import com.kladde.app.day.DayDetailScreen
import com.kladde.app.day.DayRepository
import com.kladde.app.day.DayTimeline
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
import com.kladde.app.feed.FeedClock
import com.kladde.app.feed.FeedRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.profile.ProfileRepository
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.settings.TemperatureUnit
import com.kladde.app.tags.TagWriteResult
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.weather.DayWeather
import com.kladde.app.weather.WeatherClient
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class K45TwoModeRouteTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savedReplyRoutesAndBackWithAllOptionalSourcesOff() = runBlocking { journey(weatherEnabled = false) }

    @Test fun savedReplyRoutesAndBackWithOnlyExplicitWeatherOptIn() = runBlocking { journey(weatherEnabled = true) }

    private suspend fun journey(weatherEnabled: Boolean) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("k45SyntheticJourney") == "disposable")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assertEquals("com.kladde.app.debug", context.packageName)
        assertEquals(37, Build.VERSION.SDK_INT)
        assertEquals("ranchu", Build.HARDWARE)
        val today = LocalDate.of(2026, 10, 21)
        val yesterday = today.minusDays(1)
        val zone = ZoneId.of("Asia/Kolkata")
        val month = YearMonth.from(today)
        val rootBody = "Unrelated synthetic root"
        val replyBody = "☕ @mira went to the synthetic station"
        val editedBody = "$replyBody again"

        fun text(id: Int) = context.getString(id)

        fun moment(
            date: LocalDate,
            hour: Int,
        ) = EntryMoment.fromInstant(date.atTime(hour, 0).atZone(zone).toInstant(), zone)

        fun sees(line: String) = compose.onAllNodesWithText(line, substring = true).fetchSemanticsNodes().isNotEmpty()

        VoiceMediaDeviceTest.Fixture().use { fixture ->
            val db = withTimeout(5_000) { fixture.open(VaultOpenMode.CREATE) }
            val entries = EntriesRepository(db)
            val people = PeopleRepository(db)
            val tags = TagsRepository(db)
            val details = DetailRepository(db, fixture.session)
            val day = DayRepository(db, fixture.session)
            val feed = FeedRepository(db)
            val search = SearchRepository(db, fixture.session)
            val profile = ProfileRepository(db)
            val voice = VaultVoiceNotes(db.media, fixture.session)
            val rootDraft = checkNotNull(entries.begin(DraftSlot.New, moment(today, 8)))
            val root =
                entries.publish(
                    checkNotNull(
                        entries.autosave(
                            rootDraft.stamp.id,
                            1,
                            rootDraft.payload.copy(body = rootBody),
                        ),
                    ).stamp,
                ) as PublishResult.Published
            val person = (people.create("mira", "Mira Before") as PersonWriteResult.Saved).personId
            val tag = (tags.add("Station") as TagWriteResult.Saved).tag.id
            val slot = DraftSlot.Reply(root.entryId)
            val draft = checkNotNull(entries.begin(slot, moment(today, 11)))
            val mention = replyBody.indexOf("@mira")
            checkNotNull(
                entries.autosave(
                    draft.stamp.id,
                    1,
                    draft.payload.copy(
                        body = replyBody,
                        mood = 3,
                        manualPlace = true,
                        place = DraftPlace(0, 0, PlaceSource.MANUAL.code, "Synthetic Station"),
                        mentions = listOf(DraftMention(DraftIdentity.Existing(person), TextSpan(mention, mention + 5))),
                        tags = listOf(DraftTag(DraftIdentity.Existing(tag), picked = true)),
                    ),
                ),
            )
            val photo = db.media.importImage(MediaOwner.Draft(draft.stamp.id.value), png().inputStream(), 2, 2, "image/png")
            val recording = syntheticVoiceTone(350, 440.0).use { voice.attach(draft.stamp.id, it) }
            val reply = entries.publish(checkNotNull(entries.recover(slot)).stamp) as PublishResult.Published
            val request = SearchRequest("station", SearchFilters(personIds = setOf(person), tagIds = setOf(tag), moods = setOf(3)))
            val calendar = checkNotNull(request.inCalendarMonth(month))

            suspend fun assertSaved(
                selectedDate: LocalDate,
                displayName: String,
            ) {
                val selection = withTimeout(5_000) { day.observe(DayTimeline.open(selectedDate, zone).request).first() }
                assertEquals(listOf(reply.entryId), selection.rows.filter { it.parentId == root.entryId }.map { it.id })
                assertEquals(listOf(displayName), selection.people.map { it.displayName })
                assertEquals(
                    listOf(selectedDate),
                    search
                        .search(calendar)
                        .toCalendarDays()
                        .keys
                        .toList(),
                )
                assertEquals(listOf(reply.entryId), search.search(request).matches.map { it.entryId })
                assertEquals(listOf(photo.id, recording.id), details.read(reply.entryId)?.attachments?.map { it.id })
                assertEquals(
                    setOf(root.entryId, reply.entryId),
                    feed
                        .read(null)
                        .window.rows
                        .map { it.id }
                        .toSet(),
                )
            }
            assertSaved(today, "Mira Before")

            val calls = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val weather =
                WeatherClient(
                    transport = {
                        check(calls.incrementAndGet() == 1) { "Unexpected additional synthetic weather call" }
                        started.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    },
                    todayProvider = { today.plusDays(15) },
                    timeoutMs = 20_000L,
                )
            val todayRoute = KladdeRoute.DayDetail(today.toString())
            val earlierRoute = KladdeRoute.DayDetail(yesterday.toString())
            val detailRoute = KladdeRoute.EntryDetail(reply.entryId)
            val navigation =
                KladdeNavigationState().apply {
                    setPrivateVisible(true) // Test-component host owns its isolated session; not MainActivity authentication.
                    navigate(todayRoute)
                }
            val clock = FeedClock(today, is24Hour = true, locale = context.resources.configuration.locales[0], zone = zone)
            SourceConsentGate
                .open(VaultSourceConsentStore(db, fixture.session)) { source ->
                    if (weatherEnabled && source == JournalSource.WEATHER) SourceAccess.READY else SourceAccess.DISABLED
                }.use { consent ->
                    consent.setForeground(true)
                    assertEquals(
                        emptySet<JournalSource>(),
                        consent.states.value
                            .filterValues { it.enabled }
                            .keys,
                    )
                    if (weatherEnabled) check(consent.setEnabled(JournalSource.WEATHER, true))
                    val expectedEnabled = if (weatherEnabled) setOf(JournalSource.WEATHER) else emptySet()
                    try {
                        compose.setContent {
                            val visible by navigation.visible.collectAsState()
                            KladdeTheme(reducedMotion = true) {
                                when (val route = visible.route) {
                                    is KladdeRoute.DayDetail -> {
                                        val timeline = remember(route) { DayTimeline.open(LocalDate.parse(route.localDay), zone) }
                                        val saved by remember(timeline) { day.observe(timeline.request) }.collectAsState(initial = null)
                                        DayDetailScreen(
                                            timeline = saved?.let(timeline::updateJournal) ?: timeline,
                                            failed = false,
                                            clock = clock,
                                            author = "Synthetic Owner",
                                            authorPortrait = null,
                                            media = db.media,
                                            useFahrenheit = false,
                                            onBack = navigation::back,
                                            onPreviousDay =
                                                if (route == todayRoute) {
                                                    { navigation.moveDay(route, earlierRoute) }
                                                } else {
                                                    null
                                                },
                                            onNextDay =
                                                if (route == earlierRoute) {
                                                    { navigation.moveDay(route, todayRoute) }
                                                } else {
                                                    null
                                                },
                                            onAdd = {},
                                            onOpenEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                                            onOpenPerson = {},
                                            onOpenTag = {},
                                            onOpenMood = { _, _ -> },
                                            onRetry = {},
                                            weatherContent = { journal ->
                                                DayWeather(
                                                    timeline.request,
                                                    journal.weatherPlaces,
                                                    consent,
                                                    TemperatureUnit.CELSIUS,
                                                    { navigation.visible.value.route == route },
                                                    weather,
                                                )
                                            },
                                        )
                                    }

                                    is KladdeRoute.EntryDetail -> {
                                        EntryDetailScreen(
                                            route.entryId,
                                            details,
                                            entries,
                                            onClose = navigation::back,
                                            onEdit = {},
                                            media = db.media,
                                            voiceNotes = voice,
                                        )
                                    }

                                    else -> {
                                        Unit
                                    }
                                }
                            }
                        }
                        compose.waitUntil(8_000) { sees(replyBody) }
                        assertEquals(0, calls.get())
                        compose.onNodeWithText(replyBody, substring = true).performClick()
                        compose.waitUntil(8_000) {
                            navigation.visible.value.route == detailRoute &&
                                compose
                                    .onAllNodesWithContentDescription(text(R.string.voice_play))
                                    .fetchSemanticsNodes()
                                    .isNotEmpty()
                        }
                        compose.onNodeWithText(text(R.string.action_back)).performClick()
                        compose.waitUntil(8_000) { navigation.visible.value.route == todayRoute && sees(replyBody) }

                        val edit = checkNotNull(entries.begin(DraftSlot.Edit(reply.entryId)))
                        val edited =
                            checkNotNull(
                                entries.autosave(
                                    edit.stamp.id,
                                    1,
                                    edit.payload.copy(
                                        body = editedBody,
                                        moment = moment(yesterday, 12),
                                        manualTime = true,
                                    ),
                                ),
                            )
                        assertEquals(PublishResult.Published(reply.entryId, yesterday.toString()), entries.publish(edited.stamp))
                        assertEquals(PersonWriteResult.Saved(person), people.update(person, "mira", "Mira After"))
                        compose.waitUntil(8_000) { sees(rootBody) && !sees(replyBody) }
                        compose.onNodeWithContentDescription(text(R.string.day_previous)).performClick()
                        compose.waitUntil(8_000) { navigation.visible.value.route == earlierRoute && sees(editedBody) }
                        assertSaved(yesterday, "Mira After")
                        assertEquals(
                            expectedEnabled,
                            consent.states.value
                                .filterValues { it.enabled }
                                .keys,
                        )
                        assertEquals(0, calls.get())

                        val showWeather = text(R.string.weather_show_action)
                        if (weatherEnabled) {
                            compose.onNodeWithText(showWeather).assertIsDisplayed().performClick()
                            compose.waitUntil(5_000) { started.isCompleted }
                            assertEquals(1, calls.get())
                            assertFalse(cancelled.isCompleted)
                        } else {
                            assertFalse(sees(showWeather))
                        }
                        assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(checkNotNull(entries.deletionImpact(reply.entryId))))
                        compose.waitUntil(8_000) {
                            navigation.visible.value.route == earlierRoute && !sees(editedBody) &&
                                sees(text(R.string.day_no_posts)) && (!weatherEnabled || cancelled.isCompleted)
                        }
                        assertEquals(if (weatherEnabled) 1 else 0, calls.get())
                        assertEquals(
                            expectedEnabled,
                            consent.states.value
                                .filterValues { it.enabled }
                                .keys,
                        )
                        assertNull(details.read(reply.entryId))
                        assertEquals(emptyList<String>(), search.search(request).matches.map { it.entryId })
                        assertEquals(emptySet<LocalDate>(), search.search(calendar).toCalendarDays().keys)
                        assertEquals(
                            listOf(root.entryId),
                            feed
                                .read(null)
                                .window.rows
                                .map { it.id },
                        )
                        assertEquals(1, withTimeout(5_000) { profile.observeMonth(month).first() }.postCount)
                        compose.onNodeWithContentDescription(text(R.string.day_next)).performClick()
                        compose.waitUntil(8_000) { navigation.visible.value.route == todayRoute && sees(rootBody) }
                    } finally {
                        compose.runOnIdle { navigation.setPrivateVisible(false) }
                        compose.waitForIdle()
                    }
                }
        }
    }

    private fun png(): ByteArray {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use { sink ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, sink))
                sink.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
