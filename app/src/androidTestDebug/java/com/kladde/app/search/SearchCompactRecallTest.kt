package com.kladde.app.search

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
import com.kladde.app.navigation.KladdeNavigationState
import com.kladde.app.navigation.KladdeRoute
import com.kladde.app.people.PeopleRepository
import com.kladde.app.people.PersonWriteResult
import com.kladde.app.tags.TagWriteResult
import com.kladde.app.tags.TagsRepository
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class SearchCompactRecallTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun entryCanBeFoundAndBackReturnsToItDespiteSixDirectoryMatches() =
        runBlocking {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val context = instrumentation.targetContext
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val people = PeopleRepository(db)
                val tags = TagsRepository(db)
                val entries = EntriesRepository(db)
                val detail = DetailRepository(db, fixture.session)
                val search = SearchRepository(db, fixture.session)
                val state = SearchUiState(fixture.session)
                val personNames = listOf("Amelia Field", "Miles Field", "Nora Fielding")
                for (name in personNames) {
                    check(people.create(name.lowercase().replace(' ', '-') + "-photography", name) is PersonWriteResult.Saved)
                }
                val tagNames = listOf("field-notes", "field-research", "field-trip")
                for (name in tagNames) check(tags.add(name) is TagWriteResult.Saved)

                val body = "Field notes from the lakeside"
                val matching =
                    listOf(
                        body,
                        "Field notes from school",
                        "Field notes from work",
                        "Field notes from the park",
                        "Field notes from the train",
                    )
                val ids =
                    matching.mapIndexed { i, text ->
                        val moment = EntryMoment.fromInstant(Instant.parse("2024-02-29T0${i + 1}:00:00Z"), ZoneOffset.UTC)
                        val draft = checkNotNull(entries.begin(DraftSlot.New, moment))
                        val stamp = checkNotNull(entries.autosave(draft.stamp.id, 1, draft.payload.copy(body = text))).stamp
                        (entries.publish(stamp) as PublishResult.Published).entryId
                    }
                val filter = SearchFilters(dates = SearchDates(from = LocalDate.of(2024, 2, 28)))
                state.openWithFilters(filter)
                val nav =
                    KladdeNavigationState().apply {
                        setPrivateVisible(true)
                        navigate(KladdeRoute.Search)
                    }
                val showing = mutableStateOf(true)
                val imeBottom = mutableIntStateOf(0)
                compose.setContent {
                    val density = LocalDensity.current
                    val bottom = WindowInsets.ime.getBottom(density)
                    SideEffect { imeBottom.intValue = bottom }
                    if (showing.value) {
                        CompositionLocalProvider(
                            LocalDensity provides
                                if (density.fontScale == 2f) density else Density(density.density, 2f),
                        ) {
                            KladdeTheme(reducedMotion = true) {
                                val visible by nav.visible.collectAsState()
                                BackHandler(visible.canGoBack, nav::back)
                                Box(Modifier.width(300.dp).height(360.dp).testTag("compact-recall")) {
                                    when (val route = visible.route) {
                                        KladdeRoute.Search -> {
                                            SearchScreen(
                                                search,
                                                state,
                                                SearchActions(
                                                    openEntry = { nav.navigate(KladdeRoute.EntryDetail(it)) },
                                                    openPerson = { nav.navigate(KladdeRoute.PersonDetail(it)) },
                                                    openTag = { nav.navigate(KladdeRoute.TagDetail(it)) },
                                                    openRecording = { _, _ -> error("Unexpected recording") },
                                                    close = nav::back,
                                                ),
                                            )
                                        }

                                        is KladdeRoute.EntryDetail -> {
                                            EntryDetailScreen(
                                                route.entryId,
                                                detail,
                                                entries,
                                                onClose = nav::back,
                                                onEdit = {},
                                            )
                                        }

                                        else -> {
                                            error("Unexpected route $route")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                try {
                    val field = compose.onNodeWithContentDescription(context.getString(R.string.search_hint))
                    field.performTextInput("Field")
                    compose.waitUntil(8_000) { imeBottom.intValue > 0 }
                    // The 360 dp box models a compact available viewport. Do not subtract an actual IME a second time.
                    field.performImeAction()
                    compose.waitUntil(8_000) { imeBottom.intValue == 0 }
                    val firstShortcut = context.getString(R.string.search_open_person, "Amelia Field (@amelia-field-photography)")
                    compose.waitUntil(8_000) { compose.onAllNodesWithText(firstShortcut).fetchSemanticsNodes().size == 1 }
                    val target = compose.onNodeWithText(body)
                    repeat(12) {
                        if (!target.isDisplayed()) compose.onNodeWithTag("compact-recall").performTouchInput { swipeUp() }
                    }
                    try {
                        compose.waitUntil(8_000) { target.isDisplayed() }
                    } catch (timeout: ComposeTimeoutException) {
                        throw AssertionError(
                            "A saved journal entry must remain reachable by scrolling past matching people and tags",
                            timeout,
                        )
                    }
                    val beforeBack = target.getUnclippedBoundsInRoot().top
                    target.assertIsDisplayed().performTouchInput { click() }
                    compose.runOnIdle { assertEquals(KladdeRoute.EntryDetail(ids.first()), nav.visible.value.route) }
                    // The full date header can occupy the compact detail viewport; read by scrolling it normally.
                    repeat(6) {
                        if (!target.isDisplayed()) compose.onNodeWithTag("compact-recall").performTouchInput { swipeUp() }
                    }
                    compose.waitUntil(8_000) { target.isDisplayed() }
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(8_000) { nav.visible.value.route == KladdeRoute.Search && target.isDisplayed() }
                    assertEquals(SearchRequest("Field", filter), state.requests.value)
                    assertEquals(beforeBack.value, target.getUnclippedBoundsInRoot().top.value, 1f)
                } finally {
                    compose.runOnIdle { showing.value = false }
                    compose.waitForIdle()
                }
            }
        }
}
