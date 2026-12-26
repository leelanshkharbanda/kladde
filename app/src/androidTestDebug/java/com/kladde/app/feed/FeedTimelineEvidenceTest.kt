package com.kladde.app.feed

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.EntryTagEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.TagEntity
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Native FeedScreen with a synthetic database and real composer; media links test counts, not playback. */
class FeedTimelineEvidenceTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun ordinaryTimelineKeepsContentMediaAndDateActions() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val args = InstrumentationRegistry.getArguments()
        val evidence = args.getString("kladdeFeedTimelineEvidence") == "true"
        val dark = args.getString("kladdeFeedTimelineTheme") == "dark"
        val theme = if (dark) "dark" else "light"
        val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val showing = mutableStateOf(true)
        try {
            val today = LocalDate.now()
            val short = entry("timeline-short", today, 582, "Coffee outside before the city woke up.")
            val photo =
                entry(
                    "timeline-photo",
                    today,
                    497,
                    "Found this little bookshop on the way back. The sunlight was unreal.",
                ).copy(mood = 4, bookmarkedMs = 12L)
            val voice = entry("timeline-voice", today, 428, "Recorded the melody while it was still in my head.")
            val prose =
                entry(
                    "timeline-prose",
                    today,
                    395,
                    "I'd been rushing through these mornings without really noticing. Today I made breakfast, left the phone beside the bed, and sat next to the window for a while.\n\nNothing dramatic happened. The ordinary part is what I wanted to remember.",
                )
            val previous = entry("timeline-previous", today.minusDays(1), 1296, "Walked the longer way home again.")
            runBlocking {
                listOf(short, photo, voice, prose, previous).forEach { db.entryDao().insert(it) }
                listOf("timeline-p1", "timeline-p2").forEach {
                    db.mediaDao().insert(MediaEntity(it, "image", "image/png", 8, 1, 1, createdMs = 1))
                }
                db.mediaDao().insert(MediaEntity("timeline-v1", "audio", "audio/wav", 64, durationMs = 500, createdMs = 1))
                db.mediaDao().insertEntryMedia(
                    listOf(
                        EntryMediaEntity(photo.id, 0, "timeline-p1"),
                        EntryMediaEntity(photo.id, 1, "timeline-p2"),
                        EntryMediaEntity(voice.id, 0, "timeline-v1"),
                    ),
                )
                db.tagDao().insertTag(TagEntity("timeline-riya", "Riya", "riya", createdMs = 1, updatedMs = 1))
                db.tagDao().insertEntryTags(listOf(EntryTagEntity(photo.id, "timeline-riya", 0, 1)))
            }
            val opened = mutableListOf<String>()
            val days = mutableListOf<String>()
            val maps = mutableListOf<String>()
            val moods = mutableListOf<Pair<String, String>>()
            val tags = mutableListOf<String>()
            val repository = FeedRepository(db)
            val position = FeedPosition()
            val writer = ComposerController(VaultComposerDrafts(EntriesRepository(db)), scope)
            compose.setContent {
                if (showing.value) {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        FeedScreen(
                            repository,
                            position,
                            "synthetic-timeline",
                            "Me",
                            null,
                            actions =
                                FeedActions(
                                    profile = {},
                                    search = {},
                                    calendar = {},
                                    openDay = { days += it },
                                    mapDay = { maps += it },
                                    openEntry = { opened += it },
                                    openMood = { id, day -> moods += id to day },
                                    openTag = { tags += it },
                                ),
                            use24Hours = true,
                            editor = { collapsed, height -> ComposerBar(writer, PortablePreferences(), collapsed, height) },
                        )
                    }
                }
            }
            compose.waitUntil(8_000) {
                writer.state.value.editable &&
                    compose.onAllNodes(hasText(short.body)).fetchSemanticsNodes().isNotEmpty()
            }
            val shortNode = compose.onNodeWithText(short.body)
            shortNode.assertIsDisplayed()
            compose.onNodeWithText(photo.body).assertIsDisplayed()
            compose
                .onNodeWithText(
                    context.resources.getQuantityString(R.plurals.feed_photos_count, 2, 2),
                    useUnmergedTree = true,
                ).assertIsDisplayed()
            compose.onNodeWithTag("feed-saved-mark").assertIsDisplayed()
            if (evidence) save(context, "feed-timeline-$theme-top.png")
            shortNode.performTouchInput { click() }
            compose.onNodeWithText(context.getString(R.string.mood_good)).assertIsDisplayed().performClick()
            compose.onNodeWithText("Riya").assertIsDisplayed().performClick()
            compose.runOnIdle {
                assertEquals(listOf(short.id), opened)
                assertEquals(listOf(photo.id to photo.localDay), moods)
                assertEquals(listOf("timeline-riya"), tags)
            }
            val clock = FeedClock(today, true, context.resources.configuration.locales[0])
            val dateSummary =
                context.getString(
                    R.string.feed_day_summary_photos,
                    "${context.getString(R.string.label_today)}, ${clock.date(today.toString())}",
                    context.resources.getQuantityString(R.plurals.feed_entries_count, 4, 4),
                    context.resources.getQuantityString(R.plurals.feed_photos_count, 2, 2),
                )
            val day =
                compose
                    .onNodeWithContentDescription(dateSummary)
                    .assertIsDisplayed()
                    .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                    .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick))
            day.performClick()
            compose.runOnIdle { assertEquals(listOf(today.toString()), days) }
            day.performSemanticsAction(SemanticsActions.OnLongClick)
            compose.onNodeWithText(context.getString(R.string.feed_view_map)).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(listOf(today.toString()), maps) }
            val feed = compose.onNodeWithTag("journal-feed")
            feed.performScrollToNode(hasText(voice.body))
            compose
                .onNodeWithText(
                    context.resources.getQuantityString(R.plurals.feed_voice_count, 1, 1),
                    useUnmergedTree = true,
                ).assertIsDisplayed()
            feed.performScrollToNode(hasText(prose.body))
            compose.onNodeWithText(prose.body).assertIsDisplayed()
            if (evidence) save(context, "feed-timeline-$theme-prose.png")
            feed.performScrollToNode(hasText(previous.body))
            compose.onNodeWithText(previous.body).assertIsDisplayed()
            if (evidence) save(context, "feed-timeline-$theme-older.png")
        } finally {
            compose.runOnIdle { showing.value = false }
            compose.waitForIdle()
            scope.cancel()
            db.close()
        }
    }

    private fun save(
        context: Context,
        filename: String,
    ) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    private fun entry(
        id: String,
        day: LocalDate,
        minute: Int,
        body: String,
    ): EntryEntity {
        val time =
            day
                .atStartOfDay()
                .plusMinutes(minute.toLong())
                .toInstant(ZoneOffset.UTC)
                .toEpochMilli()
        return EntryEntity(
            id = id,
            body = body,
            localDay = day.toString(),
            minute = minute,
            occurredMs = time,
            zoneId = "UTC",
            offsetSec = 0,
            createdMs = time,
            updatedMs = time,
        )
    }
}
