package com.kladde.app.feed

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

class FeedLatestRecoveryTest {
    @get:Rule val compose = createComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val args get() = InstrumentationRegistry.getArguments()
    private val evidence get() = args.getString("kladdeLatestEvidence") == "true"
    private val dark get() = args.getString("kladdeLatestTheme") == "dark"
    private val theme get() = if (dark) "dark" else "light"
    private val generation = "synthetic-historical-recovery"

    @Test
    fun historicalBoundaryReturnsToLatestInOnePressAndRetainsDraft() {
        val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        val latestDay = LocalDate.now().minusDays(1)
        val oldDay = latestDay.minusDays(20)
        val rows = history(latestDay, oldDay)
        try {
            val entries = EntriesRepository(db)
            val draft =
                runBlocking {
                    rows.forEach { db.entryDao().insert(it) }
                    val created = checkNotNull(entries.begin(DraftSlot.New))
                    checkNotNull(entries.autosave(created.stamp.id, 1, created.payload.copy(body = "An unsaved synthetic draft")))
                }
            val position = FeedPosition()
            val writer = ComposerController(VaultComposerDrafts(entries), scope)
            val repository = FeedRepository(db)
            val latestLabel = context.getString(R.string.feed_back_to_latest)
            val newerLabel = context.getString(R.string.feed_load_newer)
            compose.setContent {
                if (visible.value) {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        FeedScreen(
                            repository,
                            position,
                            generation,
                            "Me",
                            null,
                            FeedActions(profile = {}),
                            editor = { collapsed, height ->
                                ComposerBar(writer, PortablePreferences(), collapsed, height, homeCapture = true)
                            },
                        )
                    }
                }
            }
            compose.waitUntil(12_000) {
                writer.state.value.editable && compose.onAllNodesWithText(rows.first().body).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(latestLabel).assertDoesNotExist()
            val jumpLabel = context.getString(R.string.feed_jump)
            compose.onNodeWithContentDescription(jumpLabel).performTouchInput { click() }
            val oldLabel =
                oldDay.format(
                    DateTimeFormatter
                        .ofLocalizedDate(FormatStyle.MEDIUM)
                        .withLocale(context.resources.configuration.locales[0]),
                )
            val pane = SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, jumpLabel)
            val oldChoice = hasText(oldLabel) and hasAnyAncestor(isDialog() or pane)
            compose.waitUntil(12_000) { compose.onAllNodes(oldChoice).fetchSemanticsNodes().size == 1 }
            compose.onNode(oldChoice).assertIsDisplayed().performTouchInput { click() }
            compose.waitUntil(12_000) {
                compose.onAllNodes(oldChoice).fetchSemanticsNodes().isEmpty() &&
                    runCatching {
                        compose.onNodeWithText(rows.last().body).assertIsDisplayed()
                        true
                    }.getOrDefault(false)
            }
            if (evidence) save("history-latest-$theme-old-day-selected.png")
            val feed = compose.onNodeWithTag("journal-feed")
            feed.performScrollToNode(hasText(newerLabel))
            compose.onNodeWithText(newerLabel).assertIsDisplayed()
            compose.onNodeWithText(rows[51].body).assertIsDisplayed()
            compose.onNodeWithText(latestLabel).assertIsDisplayed()
            if (evidence) save("history-latest-$theme-before.png")
            // The existing page action remains a distinct physical target.
            compose.onNodeWithText(newerLabel).performTouchInput { click() }
            compose.waitUntil(12_000) {
                runCatching {
                    feed.performScrollToNode(hasText(latestLabel))
                    compose.onNodeWithText(rows[27].body).assertIsDisplayed()
                    compose.onNodeWithText(latestLabel).assertIsEnabled()
                    true
                }.getOrDefault(false)
            }
            compose.onNodeWithText(latestLabel).assertIsDisplayed().performTouchInput { click() }
            compose.waitUntil(12_000) {
                compose.runOnIdle { position.read(generation)?.cursor?.id == rows.first().id } &&
                    compose.onAllNodesWithText(rows.first().body).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(rows.first().body).assertIsDisplayed()
            compose.onNodeWithText(latestLabel).assertDoesNotExist()
            assertEquals(draft, runBlocking { entries.recover(DraftSlot.New) })
            if (evidence) save("history-latest-$theme-after.png")
            val inserted = entry(76, latestDay, 901, "A newly published synthetic recent note.")
            runBlocking { db.entryDao().insert(inserted) }
            compose.waitUntil(12_000) {
                compose.onAllNodesWithText(inserted.body).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(inserted.body).assertIsDisplayed()
            compose.onNodeWithText(latestLabel).assertDoesNotExist()
            assertEquals(draft, runBlocking { entries.recover(DraftSlot.New) })
        } finally {
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun actualPageBoundaryNeedsMultipleNewerReadsAndLatestRejectsStaleOrFailedRequests() {
        val db = Room.inMemoryDatabaseBuilder(context, KladdeDatabase::class.java).build()
        try {
            runBlocking {
                val latestDay = LocalDate.now().minusDays(1)
                val oldDay = latestDay.minusDays(20)
                val rows = history(latestDay, oldDay)
                rows.forEach { db.entryDao().insert(it) }
                val controller = FeedController(FeedRepository(db))
                controller.load(FeedRequest.Refresh) { null }
                controller.openPicker()
                controller.load(FeedRequest.Jump(oldDay.toString())) { null }
                val historical = controller.state.value
                val first = checkNotNull(historical.window?.edge(FeedDirection.Newer))
                assertEquals(oldDay.toString(), historical.anchor?.cursor?.day)
                assertTrue(historical.window?.hasNewer == true)
                assertFalse(historical.window!!.rows.any { it.id == rows.first().id })
                controller.load(FeedRequest.Extend(FeedDirection.Newer, first)) { historical.anchor }
                val paged = controller.state.value
                val next = checkNotNull(paged.window?.edge(FeedDirection.Newer))
                assertTrue(paged.window?.hasNewer == true)
                assertFalse(paged.window!!.rows.any { it.id == rows.first().id })
                controller.load(FeedRequest.Latest(first)) { historical.anchor }
                assertEquals(paged, controller.state.value)
                controller.load(FeedRequest.Latest(next)) { historical.anchor }
                val newest = controller.state.value
                assertEquals(
                    rows.first().id,
                    newest.window
                        ?.rows
                        ?.first()
                        ?.id,
                )
                assertFalse(newest.window!!.hasNewer)
                assertNull(newest.anchor)
                // Real failing read keeps the exact old window/anchor and Retry identity.
                controller.openPicker()
                controller.load(FeedRequest.Jump(oldDay.toString())) { null }
                val old = controller.state.value
                val request = FeedRequest.Latest(checkNotNull(old.window?.edge(FeedDirection.Newer)))
                db.openHelper.writableDatabase.execSQL("ALTER TABLE entry RENAME TO injected_read_failure")
                controller.load(request) { old.anchor }
                assertEquals(old.copy(pending = null, failed = request), controller.state.value)
            }
        } finally {
            if (db.isOpen) db.close()
        }
    }

    @Test
    fun plainLatestControlUsesDistinctAccessiblePhysicalActionAndHonorsDisabledState() {
        var page = 0
        var latest = 0
        val enabled = mutableStateOf(true)
        compose.setContent {
            KladdeTheme(darkTheme = dark, reducedMotion = true) {
                Column(
                    Modifier.fillMaxSize().background(KladdeTheme.colors.canvas).padding(horizontal = 16.dp, vertical = 32.dp),
                ) {
                    FeedHistoryActions({ page++ }, { latest++ }, enabled = enabled.value)
                }
            }
        }
        val latestControl = compose.onNodeWithText(context.getString(R.string.feed_back_to_latest))
        val pageControl = compose.onNodeWithText(context.getString(R.string.feed_load_newer))
        latestControl.assertIsDisplayed().assertIsEnabled()
        pageControl.assertIsDisplayed().assertIsEnabled()
        if (evidence) save("history-latest-$theme-component-plain.png")
        latestControl.performTouchInput { click() }
        pageControl.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, latest)
            assertEquals(1, page)
            enabled.value = false
        }
        latestControl.assertIsNotEnabled().performTouchInput { click() }
        pageControl.assertIsNotEnabled().performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(1, latest)
            assertEquals(1, page)
        }
    }

    private fun save(filename: String) {
        context.openFileOutput(filename, Context.MODE_PRIVATE).use {
            check(
                compose
                    .onRoot()
                    .captureToImage()
                    .asAndroidBitmap()
                    .compress(Bitmap.CompressFormat.PNG, 100, it),
            )
        }
    }

    private companion object {
        fun history(
            latestDay: LocalDate,
            oldDay: LocalDate,
        ): List<EntryEntity> =
            List(75) { index -> entry(index, latestDay, 900 - index, "Synthetic recent note $index.") } +
                entry(75, oldDay, 720, "A historical synthetic entry.")

        fun entry(
            index: Int,
            day: LocalDate,
            minute: Int,
            body: String,
        ): EntryEntity {
            val instant =
                day
                    .atStartOfDay()
                    .plusMinutes(minute.toLong())
                    .toInstant(ZoneOffset.UTC)
                    .toEpochMilli()
            return EntryEntity(
                id = "a1a1a1a1-0000-4000-8000-${index.toString().padStart(12, '0')}",
                body = body,
                localDay = day.toString(),
                minute = minute,
                occurredMs = instant,
                zoneId = "UTC",
                offsetSec = 0,
                createdMs = instant,
                updatedMs = instant,
            )
        }
    }
}
