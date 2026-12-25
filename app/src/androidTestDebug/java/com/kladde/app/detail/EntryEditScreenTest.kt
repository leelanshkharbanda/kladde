package com.kladde.app.detail

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.kladde.app.R
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerDraftStore
import com.kladde.app.composer.VaultComposerDrafts
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.consent.SourceConsentStore
import com.kladde.app.database.EntryEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.entries.PublishResult
import com.kladde.app.maps.MapTilePolicy
import com.kladde.app.maps.MapTileSession
import com.kladde.app.settings.PortablePreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.time.Instant
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class EntryEditScreenTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun editReviewUsesTheSavedRecordAndOnlyExplicitCopyReturnsTheNewId() =
        withEditor { store, saved, closed ->
            compose.onNodeWithText(label(R.string.detail_edit)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.detail_save_as_new)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.detail_save_changes)).performClick()

            compose.onNodeWithText(label(R.string.detail_review_changes)).assertIsEnabled().performClick()
            compose.onNodeWithText(label(R.string.detail_saved_version), useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.detail_edit_version), useUnmergedTree = true).assertIsDisplayed()
            compose.waitUntil(8_000) {
                compose.onAllNodesWithText(ORIGINAL, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText(ORIGINAL, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            compose.onNodeWithText(label(R.string.action_done)).performClick()
            compose.onNodeWithText(label(R.string.detail_saved_version), useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(listOf(store.initial.stamp), store.normalRequests)
                assertEquals(emptyList<DraftStamp>(), store.copyRequests)
                assertEquals(emptyList<String>(), saved)
            }

            compose.onNodeWithText(label(R.string.detail_save_as_new)).performClick()
            compose.waitUntil(8_000) { compose.runOnIdle { saved.isNotEmpty() } }
            compose.runOnIdle {
                assertEquals(listOf(store.initial.stamp), store.copyRequests)
                assertEquals(listOf(COPY_ID), saved)
                assertEquals(emptyList<Unit>(), closed)
            }
        }

    @Test
    fun cancelEditingClosesOnlyAfterTheRealDiscardConfirmation() =
        withEditor { store, saved, closed ->
            compose.onNodeWithText(label(R.string.action_cancel)).performClick()
            compose.runOnIdle {
                assertEquals(emptyList<DraftId>(), store.discardRequests)
                assertEquals(emptyList<Unit>(), closed)
            }
            compose.onNode(hasText(label(R.string.composer_discard)) and hasClickAction()).performClick()
            compose.waitUntil(8_000) { compose.runOnIdle { closed.isNotEmpty() } }
            compose.runOnIdle {
                assertEquals(listOf(store.initial.stamp.id), store.discardRequests)
                assertEquals(listOf(Unit), closed)
                assertEquals(emptyList<String>(), saved)
            }
        }

    @Test
    fun freshUnchangedEditCancelsInOneActionWithoutLeavingDraft() =
        withRealEditor { entries, original, closed ->
            compose.onNodeWithText(label(R.string.action_cancel)).performClick()
            compose.waitUntil(8_000) { compose.runOnIdle { closed.isNotEmpty() } }
            compose.onNodeWithText(label(R.string.composer_discard_warning)).assertDoesNotExist()
            assertNull(runBlocking { entries.recover(DraftSlot.Edit(original.id)) })
            assertEquals(original, runBlocking { entries.getEntry(original.id) })
        }

    @Test
    fun modifiedFreshEditStillRequiresExplicitDiscard() =
        withRealEditor { entries, original, closed ->
            val changed = "An unsaved new thought."
            compose.onNode(hasSetTextAction()).performTextReplacement(changed)
            compose.onNodeWithText(label(R.string.action_cancel)).performScrollTo().performClick()
            compose.onNodeWithText(label(R.string.composer_discard_warning)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(emptyList<Unit>(), closed) }
            assertEquals(original, runBlocking { entries.getEntry(original.id) })
            compose.onNode(hasText(label(R.string.composer_discard)) and hasClickAction()).performClick()
            compose.waitUntil(8_000) { compose.runOnIdle { closed.isNotEmpty() } }
            assertNull(runBlocking { entries.recover(DraftSlot.Edit(original.id)) })
            assertEquals(original, runBlocking { entries.getEntry(original.id) })
        }

    @Test
    fun recoveredRevisionZeroEditStillRequiresExplicitDiscard() =
        withRealEditor(recovered = true) { entries, original, closed ->
            compose.onNodeWithText(label(R.string.action_cancel)).performClick()
            compose.onNodeWithText(label(R.string.composer_discard_warning)).assertIsDisplayed()
            compose.runOnIdle { assertEquals(emptyList<Unit>(), closed) }
            assertEquals(0, runBlocking { entries.recover(DraftSlot.Edit(original.id)) }?.stamp?.revision)
            assertEquals(original, runBlocking { entries.getEntry(original.id) })
        }

    private fun withRealEditor(
        recovered: Boolean = false,
        verify: (EntriesRepository, EntryEntity, List<Unit>) -> Unit,
    ) {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        try {
            val moment = EntryMoment.fromInstant(Instant.parse("2026-12-17T17:00:00Z"), ZoneOffset.UTC)
            val original =
                EntryEntity(
                    ENTRY_ID,
                    ORIGINAL,
                    moment.occurredMs,
                    moment.zoneId,
                    moment.offsetSec,
                    moment.localDay,
                    moment.minute,
                    revision = SAVED_REVISION,
                    createdMs = 1,
                    updatedMs = 1,
                )
            val entries = EntriesRepository(database)
            val slot = DraftSlot.Edit(ENTRY_ID)
            runBlocking {
                database.entryDao().insert(original)
                if (recovered) checkNotNull(entries.begin(slot, moment))
            }
            val controller = ComposerController(VaultComposerDrafts(entries, slot), scope)
            val closed = mutableListOf<Unit>()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryEditScreen(
                            ENTRY_ID,
                            controller,
                            entries,
                            PortablePreferences(),
                            onClose = {
                                closed += Unit
                                visible.value = false
                            },
                            onSaved = {},
                        )
                    }
                }
            }
            compose.waitUntil(8_000) { controller.state.value.editable }
            compose.waitForIdle()
            verify(entries, original, closed)
        } finally {
            scope.cancel()
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    @Test
    fun placePickerUsesVisibleTilesOnlyWhileOnlineMapsAreEnabled() {
        val store =
            object : SourceConsentStore {
                private val sources = mutableSetOf<JournalSource>()

                override suspend fun enabled(): Set<JournalSource> = sources.toSet()

                override suspend fun write(
                    source: JournalSource,
                    enabled: Boolean,
                ) {
                    if (enabled) sources.add(source) else sources.remove(source)
                }
            }
        val gate = runBlocking { SourceConsentGate.open(store) { SourceAccess.READY } }
        gate.setForeground(true)
        val requests = AtomicInteger()
        val tile = ImageBitmap(8, 8)
        val session =
            MapTileSession(gate, transport = {
                requests.incrementAndGet()
                byteArrayOf(1)
            }, decode = { tile })
        val offline = label(R.string.maps_offline_attribution)
        try {
            withEditor(mapTiles = session) { _, _, _ ->
                compose.onNodeWithText(label(R.string.placement_add_location)).performScrollTo().performClick()
                compose.onNodeWithText(label(R.string.placement_select_on_map)).performClick()
                compose.onNodeWithText(offline).assertIsDisplayed()
                assertEquals(0, requests.get())

                runBlocking { assertTrue(gate.setEnabled(JournalSource.MAPS, true)) }
                compose.waitUntil(8_000) { requests.get() > 0 && session.cachedTileCount() > 0 }
                compose.onNodeWithText(MapTilePolicy.ATTRIBUTION).assertIsDisplayed()

                runBlocking { assertTrue(gate.setEnabled(JournalSource.MAPS, false)) }
                compose.onNodeWithText(offline).assertIsDisplayed()
                val countAfterRevoke = requests.get()
                compose.onNodeWithContentDescription(label(R.string.maps_zoom_in)).performClick()
                compose.waitForIdle()
                assertEquals(0, session.cachedTileCount())
                assertEquals(countAfterRevoke, requests.get())
            }
        } finally {
            session.close()
            gate.close()
        }
    }

    private fun withEditor(
        mapTiles: MapTileSession? = null,
        verify: (FixtureStore, List<String>, List<Unit>) -> Unit,
    ) {
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), KladdeDatabase::class.java).build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val visible = mutableStateOf(true)
        try {
            val instant = Instant.parse("2026-12-17T17:00:00Z")
            val moment = EntryMoment.fromInstant(instant, ZoneOffset.UTC)
            val timestamp = instant.toEpochMilli()
            runBlocking {
                database.entryDao().insert(
                    EntryEntity(
                        ENTRY_ID,
                        ORIGINAL,
                        moment.occurredMs,
                        moment.zoneId,
                        moment.offsetSec,
                        moment.localDay,
                        moment.minute,
                        revision = SAVED_REVISION,
                        createdMs = timestamp,
                        updatedMs = timestamp,
                    ),
                )
            }
            val store =
                FixtureStore(
                    JournalDraft(DraftStamp(DraftId("synthetic-edit"), 2, emptyList()), DraftPayload(moment, body = "My revised version.")),
                )
            val controller = ComposerController(store, scope)
            val entries = EntriesRepository(database)
            runBlocking {
                val observed = withTimeout(8_000) { entries.observeEntry(ENTRY_ID).first() }
                assertEquals(ORIGINAL, observed?.body)
                assertEquals(SAVED_REVISION, observed?.revision)
            }
            val saved = mutableListOf<String>()
            val closed = mutableListOf<Unit>()
            compose.setContent {
                KladdeTheme(reducedMotion = true) {
                    if (visible.value) {
                        EntryEditScreen(
                            ENTRY_ID,
                            controller,
                            entries,
                            PortablePreferences(),
                            onClose = { closed += Unit },
                            onSaved = { saved += it },
                            mapTiles = mapTiles,
                        )
                    }
                }
            }

            compose.waitUntil(8_000) { controller.state.value.editable }
            verify(store, saved, closed)
        } finally {
            scope.cancel()
            compose.runOnIdle { visible.value = false }
            compose.waitForIdle()
            database.close()
        }
    }

    private class FixtureStore(
        val initial: JournalDraft,
    ) : ComposerDraftStore {
        override val slot = DraftSlot.Edit(ENTRY_ID)
        val normalRequests = mutableListOf<DraftStamp>()
        val copyRequests = mutableListOf<DraftStamp>()
        val discardRequests = mutableListOf<DraftId>()

        override suspend fun recover() = initial

        override suspend fun begin(moment: EntryMoment) = initial

        override suspend fun write(
            id: DraftId,
            revision: Int,
            payload: DraftPayload,
        ) = initial.copy(stamp = initial.stamp.copy(revision = revision), payload = payload)

        override suspend fun orderAttachments(
            stamp: DraftStamp,
            orderedIds: List<String>,
        ): JournalDraft? = null

        override suspend fun discard(id: DraftId): Boolean {
            discardRequests += id
            return initial.stamp.id == id
        }

        override suspend fun publish(stamp: DraftStamp): PublishResult {
            normalRequests += stamp
            return PublishResult.EditConflict(ENTRY_ID, SAVED_REVISION)
        }

        override suspend fun publishEditAsNew(stamp: DraftStamp): PublishResult {
            copyRequests += stamp
            return PublishResult.Published(COPY_ID, initial.payload.moment.localDay)
        }
    }

    private fun label(id: Int) = InstrumentationRegistry.getInstrumentation().targetContext.getString(id)

    private companion object {
        const val ENTRY_ID = "d4fefccd-7c68-4daa-bc38-bd78e1628727"
        const val COPY_ID = "cf8ad8e0-3dee-4292-9f04-cbca1b0e377b"
        const val ORIGINAL = "The saved version stays in the journal."
        const val SAVED_REVISION = 3
    }
}
