package com.kladde.app.tags

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Disposable actual Tag route control and action continuity, shared for any future visual alternative. */
class TagContentFirstControlTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val arguments get() = InstrumentationRegistry.getArguments()
    private val capture get() = arguments.getString("kladdeTagRecallEvidence") == "true"
    private val dark get() = arguments.getString("kladdeTagRecallDark") == "true"
    private val captureTheme get() = if (dark) "dark" else "light"

    private fun label(id: Int) = context.getString(id)

    @Test
    fun actualTagInitialViewportAndExactDayWriteEntryActions() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val tags = TagsRepository(db)
                val entries = EntriesRepository(db)
                val details = DetailRepository(db, fixture.session)
                val tagName = "cedaronly"
                val emoji = if (arguments.getString("kladdeTagRecallEmoji") == "true") "🍵" else null
                val tag = AlbumTagId((tags.add(tagName, emoji) as TagWriteResult.Saved).tag.id)
                val today = LocalDate.of(2026, 12, 26)
                val recentDay = today.minusDays(1)
                val olderDay = today.minusDays(2)
                val recent = "A quiet historical walk among the redwoodonly trees."
                val older = "A fictional reading room before the rain."
                val newestId = publish(entries, tag, recentDay, recent)
                val olderId = publish(entries, tag, olderDay, older)
                val state = AlbumTagDetailState()
                val route = KladdeRoute.TagDetail(tag.value)
                val navigation =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(route)
                    }
                val writes = mutableListOf<AlbumTaggedPost>()
                compose.setContent {
                    KladdeTheme(darkTheme = dark, reducedMotion = true) {
                        val visible by navigation.visible.collectAsState()
                        BackHandler(enabled = visible.canGoBack, onBack = navigation::back)
                        when (val current = visible.route) {
                            route -> {
                                AlbumTagDetailRoute(
                                    tags,
                                    tag,
                                    today,
                                    state,
                                    AlbumTagActions(
                                        back = navigation::back,
                                        openPost = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                                        write = { writes += it },
                                    ),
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

                fun waitFor(text: String) {
                    compose.waitUntil(8_000) { compose.onNodeWithText(text).isDisplayed() }
                }

                fun tap(text: String) = compose.onNodeWithText(text).assertIsDisplayed().performTouchInput { click() }

                fun reveal(
                    text: String,
                    towardOlder: Boolean,
                ) {
                    repeat(5) {
                        if (!compose.onNodeWithText(text).isDisplayed()) {
                            if (towardOlder) {
                                compose.onRoot().performTouchInput { swipeUp() }
                            } else {
                                compose.onRoot().performTouchInput { swipeDown() }
                            }
                        }
                    }
                    waitFor(text)
                }
                waitFor(tagName)
                waitFor(label(R.string.album_tags_choose_day))
                compose.waitForIdle()
                // Real initial history viewport excludes the system safe drawing bottom, unlike the window root.
                val linked = compose.onNodeWithText(recent)
                val root = compose.onRoot().getUnclippedBoundsInRoot()
                val viewport = compose.onNode(hasScrollAction()).getUnclippedBoundsInRoot()
                val bounds = if (linked.isDisplayed()) linked.getUnclippedBoundsInRoot() else null
                val completeInitialBody = bounds != null && bounds.top >= viewport.top && bounds.bottom <= viewport.bottom
                Log.i(
                    "KladdeTagRecall",
                    "theme=$captureTheme tag initial first body bounds=$bounds root=$root viewport=$viewport " +
                        "complete=$completeInitialBody; no scroll yet",
                )
                if (capture) save("tag-initial-$captureTheme.png")
                assertTrue("The exact first saved body should fit in the initial normal viewport", completeInitialBody)

                compose.waitUntil(8_000) { state.month != null }
                val month = checkNotNull(state.month)
                compose
                    .onNodeWithContentDescription(label(R.string.album_tags_prev_month))
                    .assertIsDisplayed()
                    .performTouchInput { click() }
                compose.waitUntil(8_000) { state.month == month.minusMonths(1) }
                compose
                    .onNodeWithContentDescription(label(R.string.album_tags_next_month))
                    .assertIsDisplayed()
                    .performTouchInput { click() }
                compose.waitUntil(8_000) { state.month == month }
                waitFor(label(R.string.album_tags_choose_day))

                reveal(recent, towardOlder = true)
                tap(recent)
                compose.waitUntil(8_000) { navigation.visible.value.route == KladdeRoute.EntryDetail(newestId) }
                waitFor(recent)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) { navigation.visible.value.route == route }
                waitFor(recent)
                reveal(label(R.string.album_tags_choose_day), towardOlder = false)
                tap(label(R.string.album_tags_choose_day))
                val olderLabel =
                    olderDay.format(
                        DateTimeFormatter
                            .ofLocalizedDate(FormatStyle.LONG)
                            .withLocale(context.resources.configuration.locales[0]),
                    )
                waitFor(olderLabel)
                tap(olderLabel)
                waitFor(older)
                compose.runOnIdle { assertEquals(olderDay, state.day) }
                if (capture) save("tag-selected-day-$captureTheme.png")
                tap(label(R.string.album_tags_write))
                compose.runOnIdle { assertEquals(listOf(AlbumTaggedPost(tag, olderDay)), writes) }
                tap(older)
                compose.waitUntil(8_000) { navigation.visible.value.route == KladdeRoute.EntryDetail(olderId) }
                waitFor(older)
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                compose.waitUntil(8_000) { navigation.visible.value.route == route }
                waitFor(older)
                compose.runOnIdle { assertEquals(olderDay, state.day) }
                reveal(label(R.string.album_tags_all_posts), towardOlder = false)
                tap(label(R.string.album_tags_all_posts))
                waitFor(recent)
                compose.runOnIdle { assertNull(state.day) }
            }
        }

    private fun save(name: String) {
        val image = compose.onRoot().captureToImage().asAndroidBitmap()
        context.openFileOutput(name, Context.MODE_PRIVATE).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    }

    private suspend fun publish(
        entries: EntriesRepository,
        tag: AlbumTagId,
        day: LocalDate,
        body: String,
    ): String {
        val moment = EntryMoment.fromInstant(day.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC)
        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
        val selected = DraftTag(DraftIdentity.Existing(tag.value), picked = true)
        val stamp = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body, tags = listOf(selected)))).stamp
        return (entries.publish(stamp) as PublishResult.Published).entryId
    }
}
