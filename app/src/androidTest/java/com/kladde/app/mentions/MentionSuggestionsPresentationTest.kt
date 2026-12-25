package com.kladde.app.mentions

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerDraftStore
import com.kladde.app.composer.composerMoment
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class MentionSuggestionsPresentationTest {
    @get:Rule
    val compose = createComposeRule()

    private val annas =
        listOf(
            MentionPerson("one", "anna-west", "anna-west", "Anna", null, displayNameKey = "anna"),
            MentionPerson("two", "ann2", "ann2", "Anna", null, displayNameKey = "anna"),
        )

    @Test
    fun suggestionCardDisplaysDistinctHandlesAndCancelLeavesTextUntouched() {
        val selected = mutableListOf<MentionChoice>()
        var dismissed = false
        val prompt =
            MentionPrompt(
                TextSpan(0, 4),
                listOf(MentionChoice.Existing(annas[0]), MentionChoice.Existing(annas[1]), MentionChoice.Create("anna")),
            )
        compose.setContent {
            KladdeTheme(darkTheme = true, reducedMotion = true) {
                MentionSuggestionCard(
                    prompt = prompt,
                    matchedText = "Anna",
                    isNamePrompt = true,
                    enabled = true,
                    onSelect = { selected += it },
                    onDismiss = { dismissed = true },
                )
            }
        }
        compose.onNodeWithText("@anna-west").assertIsDisplayed()
        compose.onNodeWithText("@ann2").assertIsDisplayed().performClick()
        assertEquals(listOf(MentionChoice.Existing(annas[1])), selected)

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.onNodeWithText(context.getString(R.string.action_cancel)).performClick()
        assertTrue(dismissed)
    }

    @Test
    fun composerLinksSelectedHandleWithoutCreatingPeopleUntilSave() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val store =
            InMemoryDraftStore(
                DraftPayload(
                    moment = composerMoment(null, Instant.parse("2026-10-20T12:00:00Z"), ZoneId.of("UTC")),
                    body = "☕😀 @an",
                    selection = TextSelection(7, 7),
                ),
            )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = ComposerController(store, scope)
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    ComposerBar(
                        controller = controller,
                        preferences = PortablePreferences(),
                        collapse = false,
                        availableHeight = 400.dp,
                        people = annas,
                    )
                }
            }
            compose.onNodeWithText("@ann2").assertIsDisplayed().performClick()
            compose.runOnIdle {
                val payload = checkNotNull(controller.state.value.payload)
                assertEquals("☕😀 @ann2", payload.body)
                assertEquals(9, payload.selection.anchor)
                assertEquals(9, payload.selection.focus)
                assertEquals(DraftIdentity.Existing("two"), payload.mentions.single().identity)
                assertEquals(TextSpan(4, 9), payload.mentions.single().span)
                assertEquals(0, store.publishedCount)
            }
            compose.onNodeWithContentDescription(context.getString(R.string.mentions_suggestions)).assertDoesNotExist()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun typingTrailingHyphenOffersLongerHandleWithoutChangingEarlierEmailOrLineEnd() {
        val initial = "Anna@example.test"
        val store = InMemoryDraftStore(DraftPayload(composerMoment(null)))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        try {
            val controller = ComposerController(store, scope)
            val alice = MentionPerson("alice-id", "alice-smith", "alice-smith", "Alice Smith", null, "alice smith")
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    ComposerBar(controller, PortablePreferences(), false, 400.dp, people = annas + alice)
                }
            }
            compose.onNode(hasSetTextAction()).performClick().performTextInput("$initial\n😀 @alice-")
            compose.onNodeWithText("@alice-smith").assertIsDisplayed().performClick()
            compose.runOnIdle {
                val payload = checkNotNull(controller.state.value.payload)
                assertEquals("$initial\n😀 @alice-smith", payload.body)
                assertEquals(TextSelection(33, 33), payload.selection)
                assertEquals(listOf(DraftMention(DraftIdentity.Existing("alice-id"), TextSpan(21, 33))), payload.mentions)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun germanLargeFontDarkModeKeepsCreateProfileActionVisible() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply { setLocale(Locale.GERMAN) }
        val localized = base.createConfigurationContext(config)
        val prompt = MentionPrompt(TextSpan(0, 10), listOf(MentionChoice.Create("newperson")))
        compose.setContent {
            CompositionLocalProvider(
                LocalConfiguration provides config,
                LocalContext provides localized,
                LocalDensity provides Density(LocalDensity.current.density, fontScale = 2.0f),
            ) {
                KladdeTheme(darkTheme = true, reducedMotion = true) {
                    MentionSuggestionCard(
                        prompt = prompt,
                        matchedText = "@newperson",
                        isNamePrompt = false,
                        enabled = true,
                        onSelect = {},
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText(localized.getString(R.string.mentions_create, "newperson")).assertIsDisplayed()
    }

    private class InMemoryDraftStore(
        initial: DraftPayload,
    ) : ComposerDraftStore {
        private var draft: JournalDraft? =
            JournalDraft(DraftStamp(DraftId("11111111-1111-4111-8111-111111111111"), 1, emptyList()), initial)
        var publishedCount = 0

        override suspend fun recover(): JournalDraft? = draft

        override suspend fun begin(moment: EntryMoment): JournalDraft? = draft

        override suspend fun write(
            id: DraftId,
            revision: Int,
            payload: DraftPayload,
        ): JournalDraft? = draft?.copy(stamp = draft!!.stamp.copy(revision = revision), payload = payload)?.also { draft = it }

        override suspend fun discard(id: DraftId): Boolean {
            draft = null
            return true
        }

        override suspend fun orderAttachments(
            stamp: DraftStamp,
            orderedIds: List<String>,
        ): JournalDraft? = draft

        override suspend fun publish(stamp: DraftStamp): PublishResult {
            publishedCount++
            val current = draft ?: return PublishResult.DraftClosed
            draft = null
            return PublishResult.Published(current.stamp.id.value, current.payload.moment.localDay)
        }
    }
}
