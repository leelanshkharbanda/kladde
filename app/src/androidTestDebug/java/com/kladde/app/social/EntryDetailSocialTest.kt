package com.kladde.app.social

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.PlaceSource
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DeleteResult
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.media.MediaOwner
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId

@RunWith(AndroidJUnit4::class)
class EntryDetailSocialTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun privatePostReaderShowsRealContentAndQuietArchivedContext(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(com.kladde.app.vault.VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val notes = VaultVoiceNotes(db.media, fixture.session)
                val body = """Walked home as the afternoon rain cleared. The streets were quiet and every window reflected the last light.

I stopped near the old bridge for a moment. It reminded me to slow down.

That was the best part of my day."""
                val moment = EntryMoment.fromInstant(Instant.parse("2026-12-10T17:10:00Z"), ZoneId.of("Europe/Berlin"))
                val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                checkNotNull(
                    entries.autosave(
                        draft.stamp.id,
                        1,
                        draft.payload.copy(
                            body = body,
                            mood = 4,
                            place = DraftPlace(null, null, PlaceSource.MANUAL.code, label = "Old town"),
                            tags = listOf(DraftTag(DraftIdentity.Pending("little-things"), picked = true)),
                        ),
                    ),
                )
                val png =
                    ByteArrayOutputStream().use { output ->
                        val bitmap = Bitmap.createBitmap(480, 320, Bitmap.Config.ARGB_8888)
                        val canvas = Canvas(bitmap)
                        val paint = Paint()
                        canvas.drawColor(Color.rgb(177, 193, 200))
                        paint.color = Color.rgb(95, 107, 115)
                        canvas.drawRect(0f, 160f, 480f, 320f, paint)
                        paint.color = Color.rgb(234, 205, 152)
                        canvas.drawCircle(355f, 75f, 25f, paint)
                        paint.color = Color.rgb(64, 76, 81)
                        canvas.drawRect(70f, 112f, 260f, 270f, paint)
                        paint.color = Color.rgb(227, 210, 171)
                        for (column in 0..2) canvas.drawRect(93f + column * 53, 133f, 115f + column * 53, 185f, paint)
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                        bitmap.recycle()
                        output.toByteArray()
                    }
                db.media.importImage(MediaOwner.Draft(draft.stamp.id.value), png.inputStream(), 480, 320, "image/png")
                syntheticVoiceTone(1_300, 440.0).use { notes.attach(draft.stamp.id, it) }
                val root = (entries.publish(checkNotNull(entries.recover(DraftSlot.New)).stamp) as PublishResult.Published).entryId
                val followUp = checkNotNull(entries.begin(DraftSlot.Reply(root)))
                val draftText = "Remember how the light changed after the rain."
                checkNotNull(entries.autosave(followUp.stamp.id, 1, followUp.payload.copy(body = draftText)))
                val dark = mutableStateOf(false)
                val visible = mutableStateOf(true)
                val openedDays = mutableListOf<String>()
                val replies = mutableListOf<String>()
                val detail = DetailRepository(db, fixture.session)
                val social = SocialRepository(db)
                val tags = TaggingRepository(db)
                val context = InstrumentationRegistry.getInstrumentation().targetContext

                fun label(id: Int) = context.getString(id)

                fun awaitText(text: String) =
                    compose.waitUntil(8_000) {
                        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
                    }

                fun capture(name: String) {
                    if (InstrumentationRegistry.getArguments().getString("kladdeReadingEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                try {
                    compose.setContent {
                        key(dark.value) {
                            KladdeTheme(darkTheme = dark.value, reducedMotion = true) {
                                if (visible.value) {
                                    EntryDetailScreen(
                                        root,
                                        detail,
                                        entries,
                                        onClose = {},
                                        onEdit = {},
                                        use24Hours = true,
                                        social = social,
                                        media = db.media,
                                        voiceNotes = notes,
                                        tagging = tags,
                                        author = "Robin",
                                        onOpenDay = { openedDays += it },
                                        onReply = { replies += it },
                                    )
                                }
                            }
                        }
                    }
                    val resume = label(R.string.social_continue_follow_up)
                    val info = label(R.string.composer_group_details)
                    awaitText(resume)
                    compose.onNodeWithText("Robin").assertIsDisplayed()
                    compose.onNodeWithText(draftText).assertDoesNotExist()
                    compose.onNodeWithText(body).assertIsDisplayed()
                    capture("reader-light-post.png")

                    compose.onNodeWithContentDescription(label(R.string.feed_entry_options)).performClick()
                    compose.onNodeWithText(info).performClick()
                    val exactTime = context.getString(R.string.detail_time_and_zone, "18:10", "Europe/Berlin")
                    compose.onNodeWithText(exactTime).assertIsDisplayed()
                    capture("reader-light-details.png")
                    compose.onNodeWithText(label(R.string.action_close)).performClick()
                    compose.onNodeWithText(resume).performClick()
                    compose.runOnIdle { assertEquals(listOf(root), replies) }

                    val play = label(R.string.voice_play)
                    compose.waitUntil(8_000) { compose.onAllNodesWithContentDescription(play).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithContentDescription(play).performScrollTo().assertIsDisplayed()
                    compose
                        .onNodeWithContentDescription(
                            context.getString(R.string.photo_open_preview, 1),
                        ).performScrollTo()
                        .assertIsDisplayed()
                    capture("reader-light-media.png")
                    compose.onNodeWithText(label(R.string.mood_good)).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("Old town", substring = true).performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("little-things").performScrollTo().assertIsDisplayed()

                    compose.runOnIdle { dark.value = true }
                    awaitText(resume)
                    compose.onNodeWithText(body).assertIsDisplayed()
                    capture("reader-dark-post.png")
                    compose.onNodeWithContentDescription(play).performScrollTo().assertIsDisplayed()
                    capture("reader-dark-media.png")
                    compose.onNodeWithText("Robin").performScrollTo().performClick()
                    compose.runOnIdle { assertEquals(listOf("2026-12-10"), openedDays) }
                } finally {
                    compose.runOnIdle { visible.value = false }
                    compose.waitForIdle()
                }
            }
        }

    @Test
    fun detailAndMenuUpdateTheBookmarkAndReplyingFromAChildSelectsTheSavedRoot() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic root")
            val reply = entry("76163358-4ba9-4365-8c04-01c967b3e94c", "Synthetic reply", root.id)
            runBlocking {
                database.entryDao().insert(root)
                database.entryDao().insert(reply)
            }
            val detail = DetailRepository(database)
            val entries = EntriesRepository(database)
            val social = SocialRepository(database) { 1_800_000_000_000L }
            val opened = mutableListOf<String>()
            val replyRoots = mutableListOf<String>()
            val selected = mutableStateOf(root.id)
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryDetailScreen(
                            selected.value,
                            detail,
                            entries,
                            onClose = {},
                            onEdit = {},
                            social = social,
                            onOpenRelatedEntry = {
                                opened += it
                                selected.value = it
                            },
                            onReply = { replyRoots += it },
                        )
                    }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val bookmark = context.getString(R.string.social_bookmark)
            val remove = context.getString(R.string.social_remove_bookmark)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(bookmark).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(bookmark).performScrollTo().performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(remove).fetchSemanticsNodes().size == 1 }
            assertEquals(1_800_000_000_000L, runBlocking { database.entryDao().getById(root.id)?.bookmarkedMs })
            assertNull(runBlocking { database.entryDao().getById(reply.id)?.bookmarkedMs })

            compose.onNodeWithContentDescription(context.getString(R.string.feed_entry_options)).performScrollTo().performClick()
            compose.onNode(hasText(remove) and hasAnyAncestor(isPopup())).performClick()
            compose.waitUntil(8_000) { compose.onAllNodesWithText(bookmark).fetchSemanticsNodes().size == 1 }
            assertNull(runBlocking { database.entryDao().getById(root.id)?.bookmarkedMs })

            compose.waitUntil(8_000) { compose.onAllNodesWithText(reply.body).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(reply.body).performScrollTo().performClick()
            compose.runOnIdle { assertEquals(listOf(reply.id), opened) }
            val original = context.getString(R.string.social_original_entry)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(original).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(root.body).assertIsDisplayed()
            val followUp = context.getString(R.string.social_add_follow_up)
            compose
                .onNodeWithText(followUp)
                .performScrollTo()
                .assertIsDisplayed()
                .assertIsEnabled()
                .performClick()
            compose.runOnIdle { assertEquals(listOf(root.id), replyRoots) }
            compose.onNodeWithContentDescription(context.getString(R.string.feed_entry_options)).performScrollTo().performClick()
            compose.onNode(hasText(followUp) and hasAnyAncestor(isPopup())).performClick()
            compose.runOnIdle { assertEquals(listOf(root.id, root.id), replyRoots) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun savedFollowUpAppearsBeforeLongEntryTextOnlyForItsOwnThread() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Long synthetic entry. ".repeat(150))
            val unrelated = entry("516c06d0-c6f5-4ad7-a6c9-fa5b4a616ec3", "Another synthetic thread")
            val reply = entry("76163358-4ba9-4365-8c04-01c967b3e94c", "A later entry on this thread", root.id)
            val entries = EntriesRepository(database)
            val empty =
                runBlocking {
                    database.entryDao().insert(root)
                    database.entryDao().insert(unrelated)
                    database.entryDao().insert(reply)
                    checkNotNull(entries.begin(DraftSlot.Reply(root.id)))
                }
            val detail = DetailRepository(database)
            val social = SocialRepository(database)
            val opened = mutableListOf<String>()
            val selected = mutableStateOf(root.id)
            compose.setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    KladdeTheme(reducedMotion = true) {
                        if (visible.value) {
                            EntryDetailScreen(
                                selected.value,
                                detail,
                                entries,
                                onClose = {},
                                onEdit = {},
                                social = social,
                                onReply = { opened += it },
                            )
                        }
                    }
                }
            }
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val add = context.getString(R.string.social_add_follow_up)
            val resume = context.getString(R.string.social_continue_follow_up)

            fun awaitLabel(label: String) {
                compose.waitUntil(8_000) { compose.onAllNodesWithText(label).fetchSemanticsNodes().size == 1 }
            }
            awaitLabel(add)
            compose.onNodeWithText(resume).assertDoesNotExist()

            val unsent = "Private fixture that only belongs in the editor"
            val saved =
                runBlocking {
                    checkNotNull(entries.autosave(empty.stamp.id, 1, empty.payload.copy(body = unsent)))
                }
            awaitLabel(resume)
            compose.onNodeWithText(resume).assertIsDisplayed().assertIsEnabled()
            if (InstrumentationRegistry.getArguments().getString("kladdeRecallEvidence") == "true") {
                val image = compose.onRoot().captureToImage().asAndroidBitmap()
                context.openFileOutput("recall-follow-up.png", 0).use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            compose.onNodeWithText(resume).performClick()
            compose.onNodeWithText(add).assertDoesNotExist()
            compose.onNodeWithText(unsent).assertDoesNotExist()
            compose.runOnIdle { assertEquals(listOf(root.id), opened) }

            compose.runOnIdle { selected.value = unrelated.id }
            awaitLabel(add)
            compose.onNodeWithText(resume).assertDoesNotExist()

            compose.runOnIdle { selected.value = reply.id }
            awaitLabel(resume)
            compose.onNodeWithText(resume).assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(listOf(root.id, root.id), opened) }

            val cleared =
                runBlocking {
                    checkNotNull(entries.autosave(saved.stamp.id, 2, saved.payload.copy(body = "")))
                }
            awaitLabel(add)
            compose.onNodeWithText(resume).assertDoesNotExist()

            runBlocking { checkNotNull(entries.autosave(cleared.stamp.id, 3, cleared.payload.copy(mood = 3))) }
            awaitLabel(resume)
            runBlocking { check(entries.discard(cleared.stamp.id)) }
            awaitLabel(add)
            compose.onNodeWithText(resume).assertDoesNotExist()
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun replyEditorStopsShowingItsQuoteAndWriterWhenTheSavedRootDisappears() {
        val database =
            Room
                .inMemoryDatabaseBuilder(
                    ApplicationProvider.getApplicationContext(),
                    KladdeDatabase::class.java,
                ).build()
        val visible = mutableStateOf(true)
        try {
            val root = entry("d7ef1f89-4f56-4a3b-8e54-67ba1ef4f3bd", "Synthetic root awaiting a reply")
            runBlocking { database.entryDao().insert(root) }
            val entries = EntriesRepository(database)
            val writer = "Synthetic editor marker"
            var closed = false
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryReplyScreen(root.id, entries, onClose = { closed = true }) {
                            Text(writer)
                        }
                    }
                }
            }
            compose.waitUntil(8_000) { compose.onAllNodesWithText(root.body).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(writer).assertIsDisplayed()

            val impact = runBlocking { checkNotNull(entries.deletionImpact(root.id)) }
            assertEquals(DeleteResult.DELETED, runBlocking { entries.deleteConfirmed(impact) })
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val missing = context.getString(R.string.social_reply_unavailable)
            compose.waitUntil(8_000) { compose.onAllNodesWithText(missing).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(root.body).assertDoesNotExist()
            compose.onNodeWithText(writer).assertDoesNotExist()
            compose.onNodeWithText(context.getString(R.string.action_back)).performClick()
            compose.runOnIdle { assertTrue(closed) }
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private fun entry(
        id: String,
        body: String,
        parent: String? = null,
    ) = EntryEntity(
        id = id,
        body = body,
        occurredMs = 1_796_922_600_000L,
        zoneId = "Europe/Berlin",
        offsetSec = 3600,
        localDay = "2026-12-10",
        minute = 1090,
        parentId = parent,
        createdMs = 1_796_922_600_000L,
        updatedMs = 1_796_922_600_000L,
    )
}
