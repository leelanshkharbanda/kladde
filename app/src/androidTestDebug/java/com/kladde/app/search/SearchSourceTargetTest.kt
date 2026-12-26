package com.kladde.app.search

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.room.withTransaction
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceMediaDeviceTest
import com.kladde.app.audio.syntheticVoiceTone
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSpan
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

class SearchSourceTargetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun physicalSourceExcerptAndExplicitSourceActionOpenDistinctExactTargets() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val db = fixture.open(VaultOpenMode.CREATE)
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                val entries = EntriesRepository(db)
                val tagName = "cedaronly"
                val personName = "irisnameonly"
                val recordingText = "goldenvoiceonly"
                val person = (PeopleRepository(db).create("iris", personName) as PersonWriteResult.Saved).personId
                val tag = (TagsRepository(db).add(tagName) as TagWriteResult.Saved).tag.id
                val body = "@iris walked along the boardwalk"
                val draft = checkNotNull(entries.begin(DraftSlot.New))
                checkNotNull(
                    entries.autosave(
                        draft.stamp.id,
                        1,
                        draft.payload.copy(
                            body = body,
                            mentions = listOf(DraftMention(DraftIdentity.Existing(person), TextSpan(0, 5))),
                            tags = listOf(DraftTag(DraftIdentity.Existing(tag), picked = true)),
                        ),
                    ),
                )
                val recording = syntheticVoiceTone(400, 440.0).use { VaultVoiceNotes(db.media, fixture.session).attach(draft.stamp.id, it) }
                val entry = (entries.publish(checkNotNull(entries.recover(DraftSlot.New)).stamp) as PublishResult.Published).entryId
                db.withTransaction {
                    db.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = recording.id,
                            state = TranscriptState.COMPLETE.code,
                            locale = "en-US",
                            engine = "generated_fixture",
                            text = recordingText,
                            updatedMs = 1,
                        ),
                    )
                    SearchIndex(db).refreshForMedia(recording.id)
                }
                val repository = SearchRepository(db, fixture.session)
                val state = SearchUiState(fixture.session)
                state.takeInitialFocus()
                val received = mutableListOf<KladdeRoute>()
                compose.setContent {
                    KladdeTheme(reducedMotion = true) {
                        SearchScreen(
                            repository,
                            state,
                            SearchActions(
                                openEntry = { received += KladdeRoute.EntryDetail(it) },
                                openPerson = { received += KladdeRoute.PersonDetail(it) },
                                openTag = { received += KladdeRoute.TagDetail(it) },
                                openRecording = { entryId, mediaId -> received += KladdeRoute.EntryRecording(entryId, mediaId) },
                                close = {},
                            ),
                        )
                    }
                }

                fun tapText(text: String) {
                    // The exact highlight is distinct from both editable query and directory shortcut.
                    // Unmerged semantics targets the actual text geometry, not a parent's abstract click action.
                    val target =
                        compose.onNode(
                            hasText(text) and !hasSetTextAction() and !hasAnyAncestor(hasSetTextAction()),
                            useUnmergedTree = true,
                        )
                    compose.waitUntil(8_000) { target.isDisplayed() }
                    target.assertIsDisplayed().performTouchInput { click() }
                }

                fun expectRoute(route: KladdeRoute) =
                    compose.runOnIdle {
                        assertEquals(listOf(route), received)
                        received.clear()
                    }

                fun checkSource(
                    query: String,
                    action: Int,
                    destination: KladdeRoute,
                ) {
                    compose.runOnIdle { state.query(query) }
                    val button = compose.onNodeWithText(context.getString(action))
                    compose.waitUntil(8_000) { button.isDisplayed() }
                    tapText(query)
                    expectRoute(KladdeRoute.EntryDetail(entry))
                    button.assertIsDisplayed().performTouchInput { click() }
                    expectRoute(destination)
                }

                checkSource(tagName, R.string.search_tag_match, KladdeRoute.TagDetail(tag))
                checkSource(personName, R.string.search_person_match, KladdeRoute.PersonDetail(person))
                checkSource(recordingText, R.string.search_transcript_match, KladdeRoute.EntryRecording(entry, recording.id))
                compose.runOnIdle { state.query("boardwalk") }
                tapText(body)
                expectRoute(KladdeRoute.EntryDetail(entry))
            }
        }
}
