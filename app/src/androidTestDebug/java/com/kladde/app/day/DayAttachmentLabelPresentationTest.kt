package com.kladde.app.day

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.media.MediaOwner
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class DayAttachmentLabelPresentationTest {
    @get:Rule val compose = createComposeRule()

    /** Control and candidate use the same actual saved rows and fixture. */
    @Test
    fun exactSavedDayLabelsDistinguishPhotoVoiceAndOrdinaryTextWithoutDrafts(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val voice = VaultVoiceNotes(db.media, fixture.session)
                val date = LocalDate.of(2026, 12, 10)
                val zone = ZoneId.of("Europe/Berlin")
                val clock = FeedClock(date.plusDays(1), true, Locale.US, zone)
                val photoBody = "A blue notebook and coffee on the table."
                val plain = "The walk home was peaceful."
                val otherDay = "Other archived date"
                val png =
                    ByteArrayOutputStream().use { out ->
                        val bitmap = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
                        bitmap.eraseColor(Color.rgb(38, 99, 163))
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out))
                        bitmap.recycle()
                        out.toByteArray()
                    }

                suspend fun save(
                    day: LocalDate,
                    hour: Int,
                    body: String?,
                    image: Boolean,
                    audio: Boolean,
                ): String {
                    val moment = EntryMoment.fromInstant(day.atTime(hour, 0).atZone(zone).toInstant(), zone)
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    if (body != null) checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    if (image) db.media.importImage(MediaOwner.Draft(draft.stamp.id.value), png.inputStream(), 64, 48, "image/png")
                    if (audio) syntheticVoiceTone(1_500, 0.0).use { voice.attach(draft.stamp.id, it) }
                    return (entries.publish(checkNotNull(entries.recover(DraftSlot.New)).stamp) as PublishResult.Published).entryId
                }
                val photo = save(date, 8, photoBody, image = true, audio = false)
                val recording = save(date, 10, null, image = false, audio = true)
                val textOnly = save(date, 12, plain, image = false, audio = false)
                save(date.minusDays(1), 8, otherDay, image = true, audio = false)
                val draft =
                    checkNotNull(
                        entries.begin(
                            DraftSlot.New,
                            EntryMoment.fromInstant(date.atTime(14, 0).atZone(zone).toInstant(), zone),
                        ),
                    )
                db.media.importImage(MediaOwner.Draft(draft.stamp.id.value), png.inputStream(), 64, 48, "image/png")
                val initial = DayTimeline.open(date, zone)
                val days = DayRepository(db, fixture.session)
                val exact = days.observe(initial.request).first()
                assertEquals(listOf(photo, recording, textOnly), exact.rows.map { it.id })
                assertEquals(1, exact.ownedPhotoCount)
                assertEquals(0, days.observe(DayTimeline.open(date.plusDays(1), zone).request).first().ownedPhotoCount)
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val arguments = InstrumentationRegistry.getArguments()
                val control = arguments.getString("kladdeDayAttachmentControl") == "true"
                val opened = mutableStateOf<String?>(null)
                val mounted = mutableStateOf(true)
                val detail = DetailRepository(db, fixture.session)

                fun capture(name: String) {
                    if (arguments.getString("kladdeDayAttachmentEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                try {
                    compose.setContent {
                        if (mounted.value) {
                            KladdeTheme(reducedMotion = true) {
                                val child = opened.value
                                if (child == null) {
                                    val journal by remember { days.observe(initial.request) }.collectAsState(initial = null)
                                    DayDetailScreen(
                                        timeline = journal?.let(initial::updateJournal) ?: initial,
                                        failed = false,
                                        clock = clock,
                                        author = "Robin",
                                        authorPortrait = null,
                                        media = db.media,
                                        useFahrenheit = false,
                                        onBack = {},
                                        onPreviousDay = null,
                                        onNextDay = null,
                                        onAdd = {},
                                        onOpenEntry = { opened.value = it },
                                        onOpenPerson = {},
                                        onOpenTag = {},
                                        onOpenMood = { _, _ -> },
                                        onRetry = {},
                                    )
                                } else {
                                    EntryDetailScreen(
                                        child,
                                        detail,
                                        entries,
                                        onClose = { opened.value = null },
                                        onEdit = {},
                                        voiceNotes = voice,
                                        media = db.media,
                                        use24Hours = true,
                                    )
                                }
                            }
                        }
                    }
                    compose.waitUntil(8_000) { compose.onAllNodesWithText(photoBody).fetchSemanticsNodes().isNotEmpty() }
                    val photoLabel = context.resources.getQuantityString(R.plurals.feed_photos_count, 1, 1)
                    val voiceLabel = context.resources.getQuantityString(R.plurals.feed_voice_count, 1, 1)
                    val total = context.resources.getQuantityString(R.plurals.day_owned_photos, 1, 1)
                    compose.onNodeWithText(total).assertIsDisplayed()
                    compose.onNodeWithText(photoBody).assertIsDisplayed()
                    compose.onNodeWithText(plain).assertIsDisplayed()
                    compose.onNodeWithText(otherDay).assertDoesNotExist()
                    if (control) {
                        compose.onAllNodesWithText(photoLabel).assertCountEquals(0)
                        compose.onAllNodesWithText(voiceLabel).assertCountEquals(0)
                        compose.onNodeWithText(context.getString(R.string.feed_has_attachment)).assertIsDisplayed()
                    } else {
                        compose.onNode(hasText(photoBody) and hasText(photoLabel)).assertIsDisplayed()
                        compose.onNodeWithText(voiceLabel).assertIsDisplayed()
                        compose.onAllNodesWithText(photoLabel).assertCountEquals(1)
                        compose.onAllNodesWithText(voiceLabel).assertCountEquals(1)
                        compose.onAllNodesWithText(context.getString(R.string.feed_has_attachment)).assertCountEquals(0)
                    }
                    capture("day-owned-attachment-labels.png")
                    // The existing voice row still opens the exact saved recording, not a separate source.
                    compose
                        .onNodeWithText(if (control) context.getString(R.string.feed_has_attachment) else voiceLabel)
                        .performTouchInput { click(center) }
                    compose.waitUntil(8_000) {
                        opened.value == recording &&
                            compose
                                .onAllNodesWithContentDescription(context.getString(R.string.voice_play))
                                .fetchSemanticsNodes()
                                .isNotEmpty()
                    }
                    compose.onNodeWithContentDescription(context.getString(R.string.voice_play)).assertIsDisplayed()
                    capture("day-owned-voice-child.png")
                    assertEquals(recording, opened.value)
                } finally {
                    compose.runOnIdle { mounted.value = false }
                    compose.waitForIdle()
                }
            }
        }
}
