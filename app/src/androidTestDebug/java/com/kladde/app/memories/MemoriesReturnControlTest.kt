package com.kladde.app.memories

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.PublishResult
import com.kladde.app.feed.FeedClock
import com.kladde.app.gallery.MediaStoreDayGallery
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class MemoriesReturnControlTest {
    @get:Rule val compose = createComposeRule()

    /** The real lower-year row must return at the same viewport; no gallery permission. */
    @Test
    fun lowerPriorYearChildBackReportsActualViewportAndExplicitTodayStartsFresh(): Unit =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(db)
                val details = DetailRepository(db, fixture.session)
                val memories = MemoriesRepository(db, fixture.session)
                val today = LocalDate.of(2026, 12, 11)
                val monthDay = MonthDay.of(12, 10)
                val zone = ZoneId.of("Europe/Berlin")
                val clock = FeedClock(today, true, Locale.US, zone)
                val seeded = linkedMapOf<String, String>()

                suspend fun save(
                    date: LocalDate,
                    minute: Int,
                    body: String,
                ): String {
                    val moment = EntryMoment.fromInstant(date.atTime(8, minute).atZone(zone).toInstant(), zone)
                    val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                    val saved = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = body)))
                    return (entries.publish(saved.stamp) as PublishResult.Published).entryId
                }
                for (year in 2025 downTo 2018) {
                    for (index in 0..1) {
                        val body =
                            "Archive $year, note $index: A quiet winter walk by the old bridge. " +
                                "I stopped to look at the trees and remembered an ordinary day."
                        seeded[body] = save(monthDay.atYear(year), index, body)
                    }
                }
                val target = seeded.keys.first { it.startsWith("Archive 2019, note 0:") }
                val exact = KladdeRoute.EntryDetail(seeded.getValue(target))
                val alternate = "A different chosen anniversary at the library."
                save(MonthDay.from(today).atYear(2025), 0, alternate)
                save(monthDay.atYear(2026), 0, "Current year must not appear in memories.")
                val firstYear = seeded.keys.first()
                val verified = memories.observe(Anniversary(monthDay, today, zone)).first()
                assertEquals(16, verified.size)
                assertEquals(seeded.values.toSet(), verified.map { it.id }.toSet())
                val gate =
                    SourceConsentGate
                        .open(
                            object : SourceConsentStore {
                                override suspend fun enabled() = emptySet<JournalSource>()

                                override suspend fun write(
                                    source: JournalSource,
                                    enabled: Boolean,
                                ) = Unit
                            },
                        ) { SourceAccess.READY }
                        .also { it.setForeground(true) }
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val gallery = MediaStoreDayGallery(context, gate)
                assertFalse(gallery.status().enabled)
                val nav =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(KladdeRoute.OnThisDay)
                    }
                val positions = MemoriesReturnPositions()
                val selected = mutableStateOf(monthDay)
                val mounted = mutableStateOf(true)
                val evidence = InstrumentationRegistry.getArguments().getString("kladdeMemoriesReturnEvidence") == "true"

                fun displayed(text: String) = runCatching { compose.onNodeWithText(text).isDisplayed() }.getOrDefault(false)

                fun await(text: String) = compose.waitUntil(8_000) { displayed(text) }

                fun capture(name: String) {
                    if (!evidence) return
                    val image = compose.onRoot().captureToImage().asAndroidBitmap()
                    context.openFileOutput(name, 0).use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }

                fun findTarget(): Int {
                    var count = 0
                    while (!displayed(target) && count < 16) {
                        compose.onNode(hasScrollAction()).performTouchInput {
                            swipeUp(startY = height * 0.80f, endY = height * 0.32f, durationMillis = 650)
                        }
                        compose.waitForIdle()
                        count++
                    }
                    compose.onNodeWithText(target).assertIsDisplayed()
                    return count
                }
                try {
                    compose.setContent {
                        if (mounted.value) {
                            KladdeTheme(reducedMotion = true) {
                                val visible by nav.visible.collectAsState()
                                LaunchedEffect(visible.route) { positions.retain(nav.hasActiveMemoriesRoute()) }
                                BackHandler(enabled = visible.canGoBack, onBack = nav::back)
                                when (val route = visible.route) {
                                    KladdeRoute.OnThisDay -> {
                                        val anniversary = Anniversary(selected.value, today, zone)
                                        val posts = remember(anniversary) { memories.observe(anniversary) }
                                        val returnPosition = remember(anniversary) { positions.position(anniversary) }
                                        MemoriesScreen(
                                            anniversary,
                                            clock,
                                            posts,
                                            gallery,
                                            isCurrent = { nav.visible.value.route == KladdeRoute.OnThisDay },
                                            onBack = nav::back,
                                            onChooseDate = {},
                                            onToday = { selected.value = MonthDay.from(today) },
                                            onCalendar = {},
                                            onOpenDay = { nav.navigate(KladdeRoute.DayDetail(it.toString())) },
                                            onOpenEntry = { nav.navigate(KladdeRoute.EntryDetail(it)) },
                                            returnPosition = returnPosition,
                                        )
                                    }

                                    is KladdeRoute.EntryDetail -> {
                                        EntryDetailScreen(
                                            route.entryId,
                                            details,
                                            entries,
                                            onClose = nav::back,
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
                    await(firstYear)
                    capture("memories-return-initial.png")
                    val initialSwipes = findTarget()
                    assertTrue(initialSwipes > 0)
                    val before = compose.onNodeWithText(target).fetchSemanticsNode().boundsInRoot
                    capture("memories-return-before-child.png")
                    compose.onNodeWithText(target).performTouchInput { click(center) }
                    compose.waitUntil(8_000) { nav.visible.value.route == exact && displayed(target) }
                    capture("memories-return-exact-child.png")
                    pressBack()
                    compose.waitUntil(8_000) {
                        nav.visible.value.route == KladdeRoute.OnThisDay && seeded.keys.any { displayed(it) }
                    }
                    compose.waitForIdle()
                    val retained = displayed(target)
                    val after = if (retained) compose.onNodeWithText(target).fetchSemanticsNode().boundsInRoot else null
                    val firstVisible = displayed(firstYear)
                    capture("memories-return-after-back.png")
                    val recovery = if (retained) 0 else findTarget()
                    if (!retained) capture("memories-return-recovered.png")
                    if (evidence) {
                        val report =
                            """
                            initialSwipes=$initialSwipes
                            targetBefore=$before
                            targetVisibleAfterBack=$retained
                            targetAfter=$after
                            firstYearVisibleAfterBack=$firstVisible
                            recoverySwipes=$recovery
                            """.trimIndent()
                        context.openFileOutput("memories-return-measurement.txt", 0).use { it.write(report.toByteArray()) }
                    }
                    assertTrue("Exact lower-year target must remain visible after Back", retained)
                    assertEquals(0, recovery)
                    assertFalse(firstVisible)
                    val returned = checkNotNull(after)
                    assertTrue(abs(before.top - returned.top) <= 2f)
                    assertTrue(abs(before.bottom - returned.bottom) <= 2f)

                    // Closing and reopening the same chosen anniversary is a fresh visit.
                    pressBack()
                    compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.Home }
                    compose.waitForIdle()
                    compose.runOnIdle { nav.navigate(KladdeRoute.OnThisDay) }
                    await(firstYear)
                    compose.onNodeWithText(target).assertDoesNotExist()
                    capture("memories-return-reopened-top.png")

                    // An intentional anniversary change starts fresh; no separate gallery source.
                    compose.onNode(hasScrollAction()).performScrollToIndex(0)
                    compose.onNodeWithText(context.getString(R.string.label_today)).performTouchInput { click(center) }
                    await(alternate)
                    compose.onNodeWithText(target).assertDoesNotExist()
                    compose.onNodeWithText(context.getString(R.string.memories_title)).assertIsDisplayed()
                    capture("memories-return-explicit-today.png")
                    assertFalse(gallery.status().enabled)
                } finally {
                    compose.runOnIdle { mounted.value = false }
                    compose.waitForIdle()
                    gate.close()
                }
            }
        }
}
