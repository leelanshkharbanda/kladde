package com.kladde.app.journeys

import android.graphics.Bitmap
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.withTransaction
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
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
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
import com.kladde.app.feed.FeedRepository
import com.kladde.app.media.MediaOwner
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.profile.ProfileRepository
import com.kladde.app.search.SearchExcerptSource
import com.kladde.app.search.SearchFilters
import com.kladde.app.search.SearchIndex
import com.kladde.app.search.SearchMedia
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchRequest
import com.kladde.app.settings.TemperatureUnit
import com.kladde.app.tagging.TaggingRepository
import com.kladde.app.tags.TagActivityRange
import com.kladde.app.tags.TagWriteResult
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.VaultOpenMode
import com.kladde.app.weather.DayWeather
import com.kladde.app.weather.OPEN_METEO_ATTRIBUTION
import com.kladde.app.weather.WeatherClient
import com.kladde.app.weather.WeatherHttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class CrossScreenEntryJourneyTest {
    @get:Rule val compose = createComposeRule()

    @Test fun aReplyReconcilesSavedDaysAndAnOpenDetailAfterEditAndDelete() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val feed = FeedRepository(db)
                val details = DetailRepository(db, fixture.session)
                val people = PeopleRepository(db)
                val tags = TagsRepository(db)
                val profile = ProfileRepository(db)
                val search = SearchRepository(db, fixture.session)
                val day = DayRepository(db, fixture.session)
                val voiceNotes = VaultVoiceNotes(db.media, fixture.session)
                val tagging = TaggingRepository(db)
                val zone = ZoneId.of("Asia/Kolkata")
                val today = LocalDate.of(2026, 10, 21)
                val yesterday = today.minusDays(1)
                val month = YearMonth.from(today)

                fun moment(
                    date: LocalDate,
                    hour: Int,
                ) = EntryMoment.fromInstant(date.atTime(hour, 0).atZone(zone).toInstant(), zone)

                suspend fun savedDay(date: LocalDate) = withTimeout(5_000) { day.observe(DayTimeline.open(date, zone).request).first() }

                val parentDraft = checkNotNull(entries.begin(DraftSlot.New, moment(today, 8)))
                val parent =
                    entries.publish(
                        checkNotNull(
                            entries.autosave(
                                parentDraft.stamp.id,
                                1,
                                parentDraft.payload.copy(body = "Unrelated saved root"),
                            ),
                        ).stamp,
                    ) as PublishResult.Published
                val person = (people.create("ana", "Anna") as PersonWriteResult.Saved).personId
                val tag = (tags.add("Walk") as TagWriteResult.Saved).tag.id
                val slot = DraftSlot.Reply(parent.entryId)
                val replyDraft = checkNotNull(entries.begin(slot, moment(today, 11)))
                val body = "☕😀 @ana walked to the library"
                val start = body.indexOf("@ana")
                checkNotNull(
                    entries.autosave(
                        replyDraft.stamp.id,
                        1,
                        replyDraft.payload.copy(
                            body = body,
                            mood = 3,
                            mentions = listOf(DraftMention(DraftIdentity.Existing(person), TextSpan(start, start + 4))),
                            tags = listOf(DraftTag(DraftIdentity.Existing(tag), picked = true)),
                        ),
                    ),
                )
                val photo =
                    db.media.importImage(
                        MediaOwner.Draft(replyDraft.stamp.id.value),
                        thumbnail().inputStream(),
                        2,
                        2,
                        "image/png",
                    )
                val voice = syntheticVoiceTone(500, 440.0).use { voiceNotes.attach(replyDraft.stamp.id, it) }
                val reply = entries.publish(checkNotNull(entries.recover(slot)).stamp) as PublishResult.Published
                db.withTransaction {
                    db.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = voice.id,
                            state = TranscriptState.COMPLETE.code,
                            locale = "en-US",
                            engine = "generated_fixture",
                            text = "station",
                            updatedMs = 1,
                        ),
                    )
                    SearchIndex(db).refreshForMedia(voice.id)
                }

                val request =
                    SearchRequest(
                        "station",
                        SearchFilters(
                            personIds = setOf(person),
                            tagIds = setOf(tag),
                            moods = setOf(3),
                            media = setOf(SearchMedia.AUDIO, SearchMedia.IMAGE),
                        ),
                    )
                val calendarRequest = checkNotNull(request.inCalendarMonth(month))
                assertEquals(
                    listOf(reply.entryId, parent.entryId),
                    feed
                        .read(null)
                        .window.rows
                        .map { it.id },
                )
                assertEquals(listOf(parent.entryId, reply.entryId), savedDay(today).rows.map { it.id })
                assertEquals(1, savedDay(today).ownedPhotoCount)
                assertEquals(
                    listOf(today),
                    search
                        .search(calendarRequest)
                        .toCalendarDays()
                        .keys
                        .toList(),
                )
                assertEquals(listOf(reply.entryId), search.search(request).matches.map { it.entryId })
                val firstDetail = checkNotNull(details.read(reply.entryId))
                assertEquals(parent.entryId, firstDetail.entry.parentId)
                assertEquals(listOf(photo.id, voice.id), firstDetail.attachments.map { it.id })

                val edit = checkNotNull(entries.begin(DraftSlot.Edit(reply.entryId)))
                val edited =
                    checkNotNull(
                        entries.autosave(
                            edit.stamp.id,
                            1,
                            edit.payload.copy(
                                moment = moment(yesterday, 12),
                                manualTime = true,
                                body = "$body again",
                            ),
                        ),
                    )
                assertEquals(PublishResult.Published(reply.entryId, yesterday.toString()), entries.publish(edited.stamp))
                assertEquals(PersonWriteResult.Saved(person), people.update(person, "ana", "Mina"))
                assertEquals(tag, (tags.rename(tag, "River") as TagWriteResult.Saved).tag.id)

                assertEquals(listOf(parent.entryId), savedDay(today).rows.map { it.id })
                assertEquals(0, savedDay(today).ownedPhotoCount)
                val movedDay = savedDay(yesterday)
                assertEquals(listOf(reply.entryId), movedDay.rows.map { it.id })
                assertEquals(listOf("Mina"), movedDay.people.map { it.displayName })
                assertEquals(1, movedDay.ownedPhotoCount)
                assertEquals(
                    listOf(yesterday),
                    search
                        .search(calendarRequest)
                        .toCalendarDays()
                        .keys
                        .toList(),
                )
                val personHistory = withTimeout(5_000) { people.observeHistory(person, day = null).first() }
                assertEquals(listOf(reply.entryId), personHistory.map { it.id })
                val tagDetails = withTimeout(5_000) { tags.observeDetail(tag, TagActivityRange.month(month)).first() }
                assertEquals(listOf(reply.entryId), tagDetails?.entries?.map { it.id })
                val statistics = withTimeout(5_000) { profile.observeMonth(month).first() }
                assertEquals(2, statistics.postCount)
                assertEquals(1, statistics.people.single().postCount)
                assertEquals("Mina", statistics.people.single().displayName)
                assertEquals("River", statistics.tags.single().name)
                val oldMatches = search.search(request).matches
                assertEquals(listOf(reply.entryId), oldMatches.map { it.entryId })
                assertEquals(
                    listOf(SearchExcerptSource.Recording(voice.id)),
                    search.excerpts(request.query, oldMatches).getValue(reply.entryId).map { it.source },
                )

                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val play = context.getString(R.string.voice_play)
                val missing = context.getString(R.string.detail_unavailable)
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        EntryDetailScreen(
                            reply.entryId,
                            details,
                            entries,
                            onClose = {},
                            onEdit = {},
                            media = db.media,
                            voiceNotes = voiceNotes,
                            requestedRecordingId = voice.id,
                            tagging = tagging,
                        )
                    }
                }
                compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(play).fetchSemanticsNodes().size == 1 }
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                val delayedViewport =
                    async {
                        started.complete(Unit)
                        release.await()
                        search.excerpts(request.query, oldMatches)
                    }
                started.await()
                try {
                    assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(checkNotNull(entries.deletionImpact(reply.entryId))))
                } finally {
                    release.complete(Unit)
                }
                assertEquals(emptyMap<String, List<*>>(), withTimeout(5_000) { delayedViewport.await() })
                compose.waitUntil(8_000) { compose.onAllNodesWithText(missing).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(missing).assertIsDisplayed()
                compose.onAllNodesWithContentDescription(play).assertCountEquals(0)
                compose.onAllNodesWithText("River").assertCountEquals(0)
                assertNull(details.read(reply.entryId))
                assertEquals(emptyList<String>(), savedDay(yesterday).rows.map { it.id })
                assertEquals(0, savedDay(yesterday).ownedPhotoCount)
                assertEquals(emptySet<LocalDate>(), search.search(calendarRequest).toCalendarDays().keys)
                val afterDelete = withTimeout(5_000) { profile.observeMonth(month).first() }
                assertEquals(1, afterDelete.postCount)
                assertEquals(0, afterDelete.tags.size)
                assertEquals(0, afterDelete.people.size)
                assertEquals(
                    listOf(parent.entryId),
                    feed
                        .read(null)
                        .window.rows
                        .map { it.id },
                )
            }
        }

    @Test fun deletingTheLastSavedPlaceCancelsAnAlreadyStartedDayRead() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val date = LocalDate.of(2026, 10, 21)
                val zone = ZoneId.of("Asia/Kolkata")
                val request = DayTimeline.open(date, zone).request
                val reads = DayRepository(db, fixture.session).observe(request)
                val moment = EntryMoment.fromInstant(date.atTime(8, 0).atZone(zone).toInstant(), zone)

                suspend fun savePlace(
                    label: String,
                    latitude: Int,
                ): String {
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val edited =
                        checkNotNull(
                            entries.autosave(
                                draft.stamp.id,
                                1,
                                draft.payload.copy(
                                    body = label,
                                    place = DraftPlace(latitude, 0, PlaceSource.MANUAL.code, label),
                                    manualPlace = true,
                                ),
                            ),
                        )
                    return (entries.publish(edited.stamp) as PublishResult.Published).entryId
                }

                val removed = savePlace("Original fictional location", 0)
                val observedEmptyDay = CompletableDeferred<Unit>()
                val composedEmptyDay = CompletableDeferred<Unit>()
                val visibleReads =
                    reads.onEach { saved ->
                        if (saved.rows.isEmpty() && saved.weatherPlaces.isEmpty()) observedEmptyDay.complete(Unit)
                    }
                val started = CompletableDeferred<Unit>()
                val cancelled = CompletableDeferred<Unit>()
                val releaseResponse = CompletableDeferred<Unit>()
                val calls = AtomicInteger()
                val client =
                    WeatherClient(
                        transport = {
                            if (calls.incrementAndGet() == 1) {
                                started.complete(Unit)
                                try {
                                    releaseResponse.await()
                                } catch (interrupted: CancellationException) {
                                    cancelled.complete(Unit)
                                    throw interrupted
                                }
                            }
                            WeatherHttpResponse(
                                200,
                                """{"timezone":"UTC","daily":{"time":["$date"],"temperature_2m_min":[2],"temperature_2m_max":[8],"weather_code":[0]}}""",
                            )
                        },
                        todayProvider = { date.plusDays(15) },
                        timeoutMs = 20_000L,
                    )
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val show = context.getString(R.string.weather_show_action)
                val attribution = context.getString(R.string.weather_attribution_short, OPEN_METEO_ATTRIBUTION)
                SourceConsentGate
                    .open(VaultSourceConsentStore(db, fixture.session)) { source ->
                        if (source == JournalSource.WEATHER) SourceAccess.READY else SourceAccess.DISABLED
                    }.use { gate ->
                        gate.setForeground(true)
                        check(gate.setEnabled(JournalSource.WEATHER, true))
                        compose.setContent {
                            val journal by visibleReads.collectAsState(initial = null)
                            KladdeTheme(reducedMotion = true) {
                                journal?.let {
                                    DayWeather(request, it.weatherPlaces, gate, TemperatureUnit.CELSIUS, { true }, client)
                                    if (it.rows.isEmpty() && it.weatherPlaces.isEmpty()) {
                                        SideEffect { composedEmptyDay.complete(Unit) }
                                    }
                                }
                            }
                        }
                        compose.waitUntil(8_000) { compose.onAllNodesWithText(show).fetchSemanticsNodes().size == 1 }
                        assertEquals(0, calls.get())
                        compose.onNodeWithText(show).performClick()
                        withTimeout(5_000) { started.await() }
                        try {
                            assertEquals(DeleteResult.DELETED, entries.deleteConfirmed(checkNotNull(entries.deletionImpact(removed))))
                            // Applying the empty Day state needs a frame from Compose's test clock.
                            compose.waitUntil(8_000) {
                                observedEmptyDay.isCompleted && composedEmptyDay.isCompleted && cancelled.isCompleted
                            }
                        } catch (timeout: ComposeTimeoutException) {
                            throw AssertionError(
                                "After deleting the last place: observedEmptyDay=${observedEmptyDay.isCompleted}, " +
                                    "composedEmptyDay=${composedEmptyDay.isCompleted}, transportCancelled=${cancelled.isCompleted}",
                                timeout,
                            )
                        } finally {
                            releaseResponse.complete(Unit)
                        }
                        compose.onAllNodesWithText(attribution).assertCountEquals(0)
                        compose.onAllNodesWithText(show).assertCountEquals(0)

                        val replacement = savePlace("Replacement fictional location", 25_000_000)
                        withTimeout(5_000) { reads.first { journal -> journal.weatherPlaces.singleOrNull()?.id == replacement } }
                        compose.waitUntil(8_000) { compose.onAllNodesWithText(show).fetchSemanticsNodes().size == 1 }
                        compose.onNodeWithText(show).performClick()
                        compose.waitUntil(8_000) { compose.onAllNodesWithText(attribution).fetchSemanticsNodes().size == 1 }
                        compose.onNodeWithText(attribution).assertIsDisplayed()
                        assertEquals(2, calls.get())
                    }
            }
        }

    private fun thumbnail(): ByteArray {
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        return try {
            ByteArrayOutputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                it.toByteArray()
            }
        } finally {
            bitmap.recycle()
        }
    }
}
