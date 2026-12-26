package com.kladde.app.day

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class DayReturnPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun realLowerPostReturnsToSameViewportAfterDelayedJournalAndAdjacentDayStartsFresh(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val detail = DetailRepository(db, fixture.session)
                val days = DayRepository(db, fixture.session)
                val day = LocalDate.of(2026, 12, 10)
                val zone = ZoneId.of("Europe/Berlin")
                val locale = Locale.US
                val clock = FeedClock(day.plusDays(1), true, locale, zone)
                val label = "Archive post "
                val bodies =
                    (0..13).map { i ->
                        if (i == 10) {
                            "A distinct lower post to reread"
                        } else {
                            "${label}$i: A quiet walk along the river helped me remember the morning. " +
                                "I stopped by the bridge and took time to notice the light."
                        }
                    }

                suspend fun post(
                    date: LocalDate,
                    minute: Int,
                    body: String,
                ): String {
                    val moment = EntryMoment.fromInstant(date.atTime(8, minute).atZone(zone).toInstant(), zone)
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    return (entries.publish(saved.stamp) as PublishResult.Published).entryId
                }
                val ids = bodies.mapIndexed { i, body -> post(day, i, body) }
                val priorBody = "Previous day's complete different post"
                post(day.minusDays(1), 0, priorBody)
                val route = KladdeRoute.DayDetail(day.toString())
                val target = KladdeRoute.EntryDetail(ids[10])
                val navigation =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(route)
                    }
                val positions = DayReturnPositions()
                val waitForReturn = AtomicBoolean(false)
                val resume = CompletableDeferred<Unit>()
                val context = InstrumentationRegistry.getInstrumentation().targetContext

                fun sees(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

                fun await(text: String) = compose.waitUntil(8_000) { sees(text) }

                fun capture(name: String) {
                    if (InstrumentationRegistry.getArguments().getString("kladdeDayReturnEvidence") != "true") return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
                compose.setContent {
                    val visible by navigation.visible.collectAsState()
                    LaunchedEffect(visible.route) { if (visible.route != null) positions.retain(navigation.activeDayRoutes()) }
                    BackHandler(enabled = visible.canGoBack) { navigation.back() }
                    KladdeTheme(reducedMotion = true) {
                        key(visible.route) {
                            when (val shown = visible.route) {
                                is KladdeRoute.DayDetail -> {
                                    val shownDay = LocalDate.parse(shown.localDay)
                                    val initial = remember(shown) { DayTimeline.open(shownDay, zone) }
                                    val journal by produceState<DayJournal?>(null, initial.request) {
                                        if (shownDay == day && waitForReturn.get()) resume.await()
                                        days.observe(initial.request).collect { value = it }
                                    }
                                    DayDetailScreen(
                                        timeline = journal?.let(initial::updateJournal) ?: initial,
                                        failed = false,
                                        clock = clock,
                                        author = "Robin",
                                        authorPortrait = null,
                                        media = db.media,
                                        useFahrenheit = false,
                                        onBack = navigation::back,
                                        onPreviousDay = {
                                            navigation.moveDay(shown, KladdeRoute.DayDetail(shownDay.minusDays(1).toString()))
                                        },
                                        onNextDay = {
                                            navigation.moveDay(shown, KladdeRoute.DayDetail(shownDay.plusDays(1).toString()))
                                        },
                                        onAdd = {},
                                        onOpenEntry = { navigation.navigate(KladdeRoute.EntryDetail(it)) },
                                        onOpenPerson = {},
                                        onOpenTag = {},
                                        onOpenMood = { _, _ -> },
                                        onRetry = {},
                                        returnPosition = positions.position(shown),
                                    )
                                }

                                is KladdeRoute.EntryDetail -> {
                                    EntryDetailScreen(
                                        shown.entryId,
                                        detail,
                                        entries,
                                        onClose = navigation::back,
                                        onEdit = {},
                                        use24Hours = true,
                                    )
                                }

                                else -> {
                                    Unit
                                }
                            }
                        }
                    }
                }
                await(bodies[0])
                val body = bodies[10]
                val scroll = compose.onNode(hasScrollAction())
                scroll.performScrollToNode(hasText(body))
                scroll.performTouchInput { swipeUp(startY = height * 0.60f, endY = height * 0.49f, durationMillis = 450) }
                val before =
                    compose
                        .onNodeWithText(body)
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                        .boundsInRoot
                capture("day-return-before-child.png")
                waitForReturn.set(true)
                compose.onNodeWithText(body).performTouchInput { click(center) }
                compose.waitUntil(8_000) { navigation.visible.value.route == target && sees(body) }
                compose.onNodeWithText(body).assertIsDisplayed()
                pressBack()
                compose.waitUntil(8_000) { navigation.visible.value.route == route && !sees(body) }
                resume.complete(Unit)
                await(body)
                val returned =
                    compose
                        .onNodeWithText(body)
                        .assertIsDisplayed()
                        .fetchSemanticsNode()
                        .boundsInRoot
                assertTrue("Before=$before, Back=$returned", abs(before.top - returned.top) <= 2f)
                capture("day-return-after-child.png")

                compose.onNodeWithContentDescription(context.getString(R.string.day_previous)).performTouchInput { click(center) }
                await(priorBody)
                assertEquals(KladdeRoute.DayDetail(day.minusDays(1).toString()), navigation.visible.value.route)
                capture("day-return-previous-top.png")
                compose.onNodeWithContentDescription(context.getString(R.string.day_next)).performTouchInput { click(center) }
                await(bodies[0])
                compose.onNodeWithText(bodies[0]).assertIsDisplayed()
                assertEquals(route, navigation.visible.value.route)
                capture("day-return-next-fresh-top.png")
            }
        }
}
