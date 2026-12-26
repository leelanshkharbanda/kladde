package com.kladde.app.audio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import com.kladde.app.detail.DetailRepository
import com.kladde.app.detail.EntryDetailScreen
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.PublishResult
import com.kladde.app.search.SearchActions
import com.kladde.app.search.SearchIndex
import com.kladde.app.search.SearchRepository
import com.kladde.app.search.SearchScreen
import com.kladde.app.search.SearchUiState
import com.kladde.app.vault.VaultOpenMode
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchRecordingPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun realSearchOpensOnlyTheSecondSavedClipWithoutStartingPlayback() =
        runBlocking {
            VoiceMediaDeviceTest.Fixture().use { fixture ->
                val database = fixture.open(VaultOpenMode.CREATE)
                val entries = EntriesRepository(database)
                val draft = checkNotNull(entries.begin(DraftSlot.New))
                val voice = VaultVoiceNotes(database.media, fixture.session)
                val first = syntheticVoiceTone(320, 385.0).use { voice.attach(draft.stamp.id, it) }
                val matched = syntheticVoiceTone(1_300, 675.0).use { voice.attach(draft.stamp.id, it) }
                assertNotEquals(first.id, matched.id)
                val savedDraft = checkNotNull(entries.recover(DraftSlot.New))
                assertEquals(listOf(first.id, matched.id), savedDraft.stamp.mediaIds)
                val posted = entries.publish(savedDraft.stamp) as PublishResult.Published
                val text = "syntheticstation"
                database.withTransaction {
                    database.mediaDao().upsertTranscript(
                        TranscriptEntity(
                            mediaId = matched.id,
                            state = TranscriptState.COMPLETE.code,
                            locale = "en-US",
                            engine = "generated_fixture",
                            text = text,
                            updatedMs = 1,
                        ),
                    )
                    SearchIndex(database).refreshForMedia(matched.id)
                }
                val repository = SearchRepository(database, fixture.session)
                val state = SearchUiState(fixture.session)
                val detail = DetailRepository(database, fixture.session)
                val context = InstrumentationRegistry.getInstrumentation().targetContext
                var picked: Pair<String, String>? = null

                compose.setContent {
                    var recording by remember { mutableStateOf<Pair<String, String>?>(null) }
                    KladdeTheme(reducedMotion = true) {
                        val target = recording
                        if (target == null) {
                            SearchScreen(
                                repository,
                                state,
                                SearchActions(
                                    openEntry = { error("A transcript click must not fall back to ordinary entry navigation") },
                                    openPerson = {},
                                    openTag = {},
                                    openRecording = { entryId, mediaId ->
                                        picked = entryId to mediaId
                                        recording = picked
                                    },
                                    close = {},
                                ),
                            )
                        } else {
                            EntryDetailScreen(
                                target.first,
                                detail,
                                entries,
                                onClose = {},
                                onEdit = {},
                                voiceNotes = voice,
                                requestedRecordingId = target.second,
                            )
                        }
                    }
                }

                compose.onNodeWithContentDescription(context.getString(R.string.search_hint)).performTextInput(text)
                val transcriptAction = context.getString(R.string.search_transcript_match)
                compose.waitUntil(8_000) {
                    compose.onAllNodesWithText(transcriptAction).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(transcriptAction).performClick()
                val good = context.getString(R.string.voice_search_recording_match, 2)
                compose.waitUntil(8_000) { compose.onAllNodesWithText(good).fetchSemanticsNodes().isNotEmpty() }
                compose.onNodeWithText(good).assertIsDisplayed()
                compose.onNodeWithText(context.getString(R.string.voice_search_recording_match, 1)).assertDoesNotExist()
                compose.onAllNodesWithContentDescription(context.getString(R.string.voice_play)).assertCountEquals(2)
                compose.onAllNodesWithContentDescription(context.getString(R.string.voice_pause)).assertCountEquals(0)
                compose.runOnIdle { assertEquals(posted.entryId to matched.id, picked) }
            }
        }
}
