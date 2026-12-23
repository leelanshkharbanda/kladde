package com.kladde.app.composer

import com.kladde.app.database.PlaceSource
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.DraftIdentity
import com.kladde.app.entries.DraftMention
import com.kladde.app.entries.DraftPayload
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.DraftSlot
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.DraftTag
import com.kladde.app.entries.EntryMoment
import com.kladde.app.entries.JournalDraft
import com.kladde.app.entries.PublishResult
import com.kladde.app.entries.TextSelection
import com.kladde.app.entries.TextSpan
import com.kladde.app.gallery.GalleryAttachment
import com.kladde.app.mentions.MentionChoice
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.mentions.MentionPrompt
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoMetadata
import com.kladde.app.photos.PhotoMetadataSuggestion
import com.kladde.app.photos.PhotoRejection
import com.kladde.app.tagging.TagOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class ComposerContractTest {
    @Test
    fun selectionPreservesDirectionWithoutSplittingAnEmoji() {
        val body = "a😀e\u0301\nnext"
        assertEquals(ComposerText(body, TextSelection(10, 1)), ComposerText.at(body, 90, 2))
        assertEquals(ComposerText(body, TextSelection(3, 5)), ComposerText.at(body, 3, 5))
    }

    @Test
    fun promptsFollowOrderAndCancelKeepsTheDraft() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.edit(ComposerText.at("First line\nnext", 4, 2), composer.state.value.editorEpoch)
            advanceUntilIdle()
            assertEquals("First line\nnext", store.recover()?.payload?.body)
            composer.save(ComposerPrompts(mood = true, tags = true))
            val moodPrompt = composer.state.value.panel as ComposerPanel.Mood
            composer.stageMood(moodPrompt, 4)
            composer.acceptMood(moodPrompt)
            assertEquals(ComposerPanel.Tags(saving = true), composer.state.value.panel)
            composer.show(null)
            advanceUntilIdle()
            val recovered = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()
            assertEquals(
                "First line\nnext",
                recovered.state.value.payload
                    ?.body,
            )
            assertEquals(
                TextSelection(4, 2),
                recovered.state.value.payload
                    ?.selection,
            )
            assertEquals(
                4,
                recovered.state.value.payload
                    ?.mood,
            )
            recovered.save(ComposerPrompts(mood = true, tags = true), bypass = true)
            advanceUntilIdle()
            assertEquals(listOf("First line\nnext" to 4), store.posts.values.map { it.body to it.mood })
            assertNull(recovered.state.value.panel)
            assertNull(store.recover())
        }

    @Test
    fun saveNowFromTagPromptPublishesOnceWithTheExistingMood() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.edit(ComposerText.at("First line\nnext", 4, 2), composer.state.value.editorEpoch)
            composer.openMood()
            val picker = composer.state.value.panel as ComposerPanel.Mood
            composer.stageMood(picker, 4)
            composer.acceptMood(picker)
            advanceUntilIdle()
            val prompts = ComposerPrompts(mood = true, tags = true)
            composer.save(prompts)
            assertEquals(ComposerPanel.Tags(saving = true), composer.state.value.panel)
            composer.save(prompts, bypass = true)
            composer.save(prompts, bypass = true)
            advanceUntilIdle()
            assertEquals(listOf("First line\nnext" to 4), store.posts.values.map { it.body to it.mood })
            assertNull(composer.state.value.panel)
            assertNull(store.recover())
        }

    @Test
    fun retiredMoodSheetCannotClearOrCommitIntoTheNextSheet() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.openMood()
            val retired = composer.state.value.panel as ComposerPanel.Mood
            composer.stageMood(retired, 5)
            composer.cancelMood(retired)
            composer.openMood()
            val current = composer.state.value.panel as ComposerPanel.Mood

            composer.stageMood(current, 1)
            composer.stageMood(current, 6)
            composer.stageMood(retired, null)
            composer.cancelMood(retired)
            composer.acceptMood(retired)
            advanceUntilIdle()

            assertNull(store.recover())
            assertEquals(1, (composer.state.value.panel as ComposerPanel.Mood).selection.level)
            composer.acceptMood(current)
            advanceUntilIdle()
            assertEquals(1, store.recover()?.payload?.mood)
            assertEquals("", store.recover()?.payload?.body)
        }

    @Test
    fun reopeningAfterLockRecoversOnlyTheAcceptedMood() =
        runTest {
            val store = DraftMemory()
            val owner = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            val controller = ComposerController(store, owner, ::fixedMoment)
            runCurrent()
            controller.openMood()
            val first = controller.state.value.panel as ComposerPanel.Mood
            controller.stageMood(first, 2)
            controller.acceptMood(first)
            advanceUntilIdle()
            controller.openMood()
            val last = controller.state.value.panel as ComposerPanel.Mood
            controller.stageMood(last, 5)
            owner.cancel()
            controller.acceptMood(last)

            val reopened = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()
            assertNull(reopened.state.value.panel)
            assertEquals(
                2,
                reopened.state.value.payload
                    ?.mood,
            )
            reopened.save(ComposerPrompts(mood = true, tags = true), bypass = true)
            advanceUntilIdle()
            assertEquals(listOf("" to 2), store.posts.values.map { it.body to it.mood })
        }

    @Test
    fun skippingAPromptDoesNotApplyItsPreview() =
        runTest {
            val store = DraftMemory()
            val controller = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            controller.edit(ComposerText.at("Walked home", 11, 11), controller.state.value.editorEpoch)
            controller.save(ComposerPrompts(mood = true, tags = false))
            val active = controller.state.value.panel as ComposerPanel.Mood
            controller.stageMood(active, 5)
            controller.skipMood(active)
            controller.acceptMood(active)
            advanceUntilIdle()

            assertEquals(listOf("Walked home" to null), store.posts.values.map { it.body to it.mood })
        }

    @Test
    fun cancelledTagsCannotLeakIntoTheLongPressSaveOrTheNextPost() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            val prompts = ComposerPrompts(mood = false, tags = true)
            runCurrent()
            composer.edit(ComposerText.at("Diary line", 5, 2), composer.state.value.editorEpoch)
            composer.save(prompts)
            val cancelled = composer.state.value.panel as ComposerPanel.Tags
            composer.show(null)
            assertEquals(
                TextSelection(5, 2),
                composer.state.value.payload
                    ?.selection,
            )
            composer.save(prompts)
            val next = composer.state.value.panel as ComposerPanel.Tags
            val pending = listOf(DraftTag(DraftIdentity.Pending("Tea"), true))
            assertFalse(composer.applyTags(cancelled, emptyList(), pending))
            composer.show(null)
            composer.save(prompts, bypass = true)
            advanceUntilIdle()
            assertEquals(listOf("Diary line" to emptyList<DraftTag>()), store.posts.values.map { it.body to it.tags })

            composer.edit(ComposerText.at("Tomorrow", 8, 8), composer.state.value.editorEpoch)
            composer.save(prompts)
            val current = composer.state.value.panel as ComposerPanel.Tags
            assertFalse(composer.applyTags(next, emptyList(), pending))
            assertTrue(composer.applyTags(current, emptyList(), pending))
            advanceUntilIdle()
            assertEquals(
                listOf("Diary line" to emptyList<DraftTag>(), "Tomorrow" to pending),
                store.posts.values.map { it.body to it.tags },
            )
        }

    @Test
    fun tagShortcutPicksTheStoredIdWithoutDuplicatingAnInlineTagOrChangingTheCaret() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.edit(ComposerText.at("Walk #Trail", 4, 1), composer.state.value.editorEpoch)
            val tag = TagOption("stored-trail", "Trail", "trail", "🌿")
            composer.show(ComposerPanel.Tags())
            val panel = composer.state.value.panel as ComposerPanel.Tags
            val pending = checkNotNull(composer.state.value.payload).tags
            val linked = listOf(DraftTag(DraftIdentity.Existing(tag.id), false, listOf(TextSpan(5, 11))))
            assertTrue(composer.applyTags(panel, pending, linked))
            composer.prefillTag(tag, null)
            composer.prefillTag(tag, null)
            advanceUntilIdle()

            val saved = checkNotNull(store.recover()).payload
            assertEquals("Walk #Trail", saved.body)
            assertEquals(TextSelection(4, 1), saved.selection)
            assertEquals(listOf(DraftTag(DraftIdentity.Existing("stored-trail"), true, listOf(TextSpan(5, 11)))), saved.tags)
            assertTrue(store.posts.isEmpty())
        }

    @Test
    fun datedTagShortcutRequiresConfirmationBeforeReplacingAnExistingDraft() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            val tag = TagOption("stored-trail", "Trail", "trail", null)
            val date = LocalDate.of(2026, 12, 1)
            runCurrent()
            composer.edit(ComposerText.at("Do not replace", 14, 14), composer.state.value.editorEpoch)
            advanceUntilIdle()
            val original = checkNotNull(store.recover())
            composer.prefillTag(tag, date)
            assertTrue(composer.state.value.panel is ComposerPanel.Replace)
            composer.show(null)
            advanceUntilIdle()
            assertEquals(original, store.recover())
            assertTrue(store.posts.isEmpty())

            composer.prefillTag(tag, date)
            composer.discard()
            advanceUntilIdle()
            val staged = checkNotNull(store.recover())
            assertFalse(staged.stamp.id == original.stamp.id)
            assertFalse(composer.state.value.canSave)
            assertTrue(store.posts.isEmpty())
            composer.edit(ComposerText.at("A new walk", 10, 10), composer.state.value.editorEpoch)
            composer.save(ComposerPrompts(mood = false, tags = false), bypass = true)
            advanceUntilIdle()

            val saved = store.posts.values.single()
            assertEquals("A new walk", saved.body)
            assertEquals("2026-12-01", saved.moment.localDay)
            assertEquals(listOf(DraftTag(DraftIdentity.Existing("stored-trail"), true)), saved.tags)
        }

    @Test
    fun failedSaveCanRetryOnceWithTheOriginalDraftId() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.edit(ComposerText.at("Bus window", 10, 10), composer.state.value.editorEpoch)
            store.rejectNextSave = true
            composer.save(ComposerPrompts(mood = false, tags = false))
            advanceUntilIdle()
            assertEquals(ComposerProblem.SAVE, composer.state.value.problem)
            assertEquals("Bus window", store.recover()?.payload?.body)
            val id = checkNotNull(store.recover()).stamp.id
            composer.retry()
            composer.retry()
            composer.save(ComposerPrompts(mood = false, tags = false), bypass = true)
            advanceUntilIdle()
            assertEquals(listOf(id), store.posts.keys.toList())
            assertEquals("Bus window", store.posts[id]?.body)
            composer.edit(ComposerText.at("Stale IME callback", 17, 17), epoch = 0)
            advanceUntilIdle()
            assertNull(store.recover())
            assertFalse(composer.state.value.canSave)
            assertEquals(PublishResult.Published(id.value, "2026-12-19"), composer.state.value.posted)
        }

    @Test
    fun pickerFlushAndCompetingDatedDraftKeepOrDiscardOnlyOnRequest() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            composer.edit(ComposerText.at("Cafe\u0301", 5, 5), composer.state.value.editorEpoch)
            var requested: DraftId? = null
            composer.preparePicker { id ->
                requested = id
                true
            }
            advanceUntilIdle()
            assertEquals(checkNotNull(store.recover()).stamp.id, requested)
            assertEquals("Cafe\u0301", store.recover()?.payload?.body)
            val day = LocalDate.parse("2024-10-21")
            composer.requestDay(day)
            assertEquals(ComposerPanel.Replace(day), composer.state.value.panel)
            composer.show(null)
            assertEquals(
                "Cafe\u0301",
                composer.state.value.payload
                    ?.body,
            )
            composer.requestDay(day)
            composer.discard()
            advanceUntilIdle()
            assertNull(store.recover())
            composer.edit(ComposerText.at("An earlier day", 14, 14), composer.state.value.editorEpoch)
            composer.save(ComposerPrompts(mood = false, tags = false))
            advanceUntilIdle()
            val saved = store.posts.entries.single()
            assertEquals("2024-10-21", saved.value.moment.localDay)
            assertEquals("An earlier day", saved.value.body)
            assertTrue(saved.key != requested)
        }

    @Test
    fun cancelledPhotoSelectionKeepsTheEditUsableButCurrentFailuresAreReported() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val original = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, original, rejectEditWithConflict = false)
            val editor = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            editor.edit(ComposerText.at("Private edit", 7, 3), editor.state.value.editorEpoch)
            advanceUntilIdle()
            val saved = checkNotNull(store.recover())

            editor.finishPicker(saved.stamp.id) { throw CancellationException("The photo request retired") }
            advanceUntilIdle()
            assertNull(editor.state.value.work)
            assertNull(editor.state.value.problem)
            assertEquals(saved, store.recover())
            assertEquals(saved.payload, editor.state.value.payload)
            assertNull(editor.state.value.posted)

            editor.finishPicker(saved.stamp.id) { error("The chosen image could not be read") }
            advanceUntilIdle()
            assertNull(editor.state.value.work)
            assertEquals(ComposerProblem.MEDIA, editor.state.value.problem)
            assertEquals(saved, store.recover())

            editor.retry()
            editor.save(ComposerPrompts(mood = false, tags = false))
            advanceUntilIdle()
            assertEquals(saved.payload, store.posts[saved.stamp.id])
            assertEquals(PublishResult.Published(saved.stamp.id.value, "2026-12-19"), editor.state.value.posted)
        }

    @Test
    fun partialPhotoImportKeepsTheSavedOrderAndReportsOnlyTheFailedSelections() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val store = DraftMemory(slot, DraftPayload(fixedMoment(null), body = "Original entry"))
            val saved = checkNotNull(store.begin(fixedMoment(null)))
            store.addAttachments("existing")
            val editor = ComposerController(store, this, ::fixedMoment)
            runCurrent()

            editor.finishPicker(saved.stamp.id) {
                store.addAttachments("third-image", "first-image")
                listOf(
                    PhotoItem.Attached("first-image"),
                    PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE),
                    PhotoItem.Attached("third-image"),
                )
            }
            advanceUntilIdle()
            assertEquals(listOf("existing", "third-image", "first-image"), editor.state.value.mediaIds)
            assertEquals(ComposerProblem.PARTIAL_MEDIA, editor.state.value.problem)
            assertEquals(mapOf(2 to PhotoRejection.SOURCE_UNAVAILABLE), editor.state.value.photoImportRejections)
            assertNull(editor.state.value.work)
            assertEquals(saved.payload, editor.state.value.payload)

            editor.preparePicker { id ->
                assertEquals(saved.stamp.id, id)
                true
            }
            advanceUntilIdle()
            assertNull(editor.state.value.problem)
            assertTrue(
                editor.state.value.photoImportRejections
                    .isEmpty(),
            )

            editor.finishPicker(saved.stamp.id) {
                listOf(PhotoItem.Rejected(PhotoRejection.INVALID_IMAGE))
            }
            advanceUntilIdle()
            assertEquals(ComposerProblem.MEDIA, editor.state.value.problem)
            assertEquals(mapOf(1 to PhotoRejection.INVALID_IMAGE), editor.state.value.photoImportRejections)
            assertEquals(listOf("existing", "third-image", "first-image"), editor.state.value.mediaIds)

            editor.retry()
            assertNull(editor.state.value.problem)
            assertTrue(
                editor.state.value.photoImportRejections
                    .isEmpty(),
            )
            assertEquals(listOf("existing", "third-image", "first-image"), editor.state.value.mediaIds)
            val reads = store.recoveryReads
            editor.finishPicker(saved.stamp.id) { listOf(PhotoItem.Rejected(PhotoRejection.DRAFT_CLOSED)) }
            advanceUntilIdle()
            assertEquals(reads, store.recoveryReads)
            assertNull(editor.state.value.problem)
            assertTrue(
                editor.state.value.photoImportRejections
                    .isEmpty(),
            )

            editor.finishPicker(saved.stamp.id) {
                store.addAttachments("last-image")
                listOf(PhotoItem.Attached("last-image"))
            }
            advanceUntilIdle()
            assertNull(editor.state.value.problem)
            assertTrue(
                editor.state.value.photoImportRejections
                    .isEmpty(),
            )
            assertEquals(listOf("existing", "third-image", "first-image", "last-image"), editor.state.value.mediaIds)
        }

    @Test
    fun movingAnAttachmentKeepsTheOtherIdsAndTheDraftBody() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val payload = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, payload)
            requireNotNull(store.begin(payload.moment))
            store.addAttachments("a", "b", "c")
            val active = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            try {
                val editor = ComposerController(store, active, ::fixedMoment)
                runCurrent()
                editor.moveMedia("not attached", 1)
                editor.moveMedia("a", -1)
                editor.moveMedia("c", 1)
                editor.moveMedia("a", 2)
                assertEquals(0, store.attachmentOrderCalls)

                editor.moveMedia("b", -1)
                editor.moveMedia("c", -1)
                advanceUntilIdle()
                assertEquals(1, store.attachmentOrderCalls)
                assertEquals(listOf("b", "a", "c"), editor.state.value.mediaIds)
                assertEquals(listOf("b", "a", "c"), store.recover()?.stamp?.mediaIds)
                assertEquals(payload, store.recover()?.payload)

                editor.removeMedia("a")
                advanceUntilIdle()
                assertEquals(listOf("b", "c"), editor.state.value.mediaIds)
                active.cancel()
                editor.moveMedia("b", 1)
                advanceUntilIdle()
                assertEquals(2, store.attachmentOrderCalls)
                assertEquals(listOf("b", "c"), store.recover()?.stamp?.mediaIds)
            } finally {
                active.cancel()
            }
        }

    @Test
    fun aMoveDoesNotRemoveAnAttachmentAddedWhileSavingTheText() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val payload = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, payload)
            requireNotNull(store.begin(payload.moment))
            store.addAttachments("a", "b")
            val editor = ComposerController(store, this, ::fixedMoment)
            runCurrent()

            store.beforeWrite = { store.addAttachments("arrived-later") }
            editor.edit(ComposerText.at("Edited entry", 8, 2), editor.state.value.editorEpoch)
            editor.moveMedia("b", -1)
            advanceUntilIdle()

            assertEquals(0, store.attachmentOrderCalls)
            assertEquals(listOf("a", "b", "arrived-later"), store.recover()?.stamp?.mediaIds)
            assertEquals(listOf("a", "b", "arrived-later"), editor.state.value.mediaIds)
            assertEquals("Edited entry", store.recover()?.payload?.body)
            assertEquals(TextSelection(8, 2), store.recover()?.payload?.selection)
            assertEquals(ComposerProblem.MEDIA, editor.state.value.problem)

            editor.moveMedia("b", -1)
            advanceUntilIdle()
            assertEquals(1, store.attachmentOrderCalls)
            assertEquals(listOf("b", "a", "arrived-later"), editor.state.value.mediaIds)
        }

    @Test
    fun editCopyRequiresTheCurrentConfirmationAndAStillActiveEditor() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val original = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, original)
            val prompts = ComposerPrompts(mood = false, tags = false)
            val oldScope = CoroutineScope(coroutineContext + Job(coroutineContext[Job]))
            val editor = ComposerController(store, oldScope, ::fixedMoment)
            val active =
                try {
                    runCurrent()
                    assertEquals(
                        "Original entry",
                        editor.state.value.payload
                            ?.body,
                    )
                    editor.edit(ComposerText.at("Updated entry", 13, 13), editor.state.value.editorEpoch)
                    editor.save(prompts)
                    advanceUntilIdle()
                    val dismissed = checkNotNull(editor.state.value.editConflict)
                    assertEquals(PublishResult.EditConflict(slot.entryId, 2), dismissed.result)
                    assertEquals("Updated entry", store.recover()?.payload?.body)
                    assertTrue(store.posts.isEmpty())

                    editor.dismissEditConflict(dismissed)
                    editor.save(prompts)
                    advanceUntilIdle()
                    val active = checkNotNull(editor.state.value.editConflict)
                    assertEquals(dismissed.stamp, active.stamp)
                    editor.saveEditAsNew(dismissed)
                    assertSame(active, editor.state.value.editConflict)
                    active
                } finally {
                    oldScope.cancel()
                }
            editor.saveEditAsNew(active)
            advanceUntilIdle()
            assertTrue(store.posts.isEmpty())

            val reopened = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            reopened.save(prompts)
            advanceUntilIdle()
            val confirmed = checkNotNull(reopened.state.value.editConflict)
            reopened.saveEditAsNew(active)
            assertSame(confirmed, reopened.state.value.editConflict)
            reopened.saveEditAsNew(confirmed)
            reopened.saveEditAsNew(confirmed)
            advanceUntilIdle()
            assertEquals(listOf(confirmed.stamp.id to "Updated entry"), store.posts.map { it.key to it.value.body })
            assertEquals(PublishResult.Published(confirmed.stamp.id.value, "2026-12-19"), reopened.state.value.posted)
            assertNull(store.recover())
        }

    @Test
    fun onlyConfirmedEditDiscardEndsThatEditorAndKeepsTheOriginal() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val original = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, original)
            val editor = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            assertEquals(slot.entryId, editor.editEntryId)
            val epoch = editor.state.value.editorEpoch
            editor.edit(ComposerText.at("Unsaved change", 4, 4), epoch)
            advanceUntilIdle()
            val stamp = checkNotNull(store.recover()).stamp

            editor.show(ComposerPanel.Discard)
            editor.show(null)
            editor.discard()
            advanceUntilIdle()
            assertEquals(stamp, store.recover()?.stamp)
            assertNull(editor.state.value.editDiscarded)

            editor.show(ComposerPanel.Discard)
            editor.discard()
            editor.discard()
            advanceUntilIdle()
            assertEquals(stamp, editor.state.value.editDiscarded)
            assertFalse(editor.state.value.editable)
            assertNull(store.recover())
            editor.edit(ComposerText.at("Late text", 1, 1), epoch)
            editor.save(ComposerPrompts(mood = false, tags = false))
            advanceUntilIdle()
            assertNull(store.recover())
            assertTrue(store.posts.isEmpty())

            val reopened = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            assertEquals(original, reopened.state.value.payload)
        }

    @Test
    fun editDiscardDoesNotReportSuccessWhenItsDraftIsAlreadyGone() =
        runTest {
            val store =
                DraftMemory(
                    DraftSlot.Edit("12345678-1234-1234-1234-123456789abc"),
                    DraftPayload(fixedMoment(null), body = "Original entry"),
                )
            val editor = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            editor.show(ComposerPanel.Discard)
            assertTrue(store.discard(checkNotNull(store.recover()).stamp.id))

            editor.discard()
            advanceUntilIdle()

            assertNull(editor.state.value.editDiscarded)
            assertEquals(ComposerProblem.DISCARD, editor.state.value.problem)
            assertEquals(ComposerPanel.Discard, editor.state.value.panel)
        }

    @Test
    fun movingAnEditKeepsItsFieldsAndRequiresAConfirmationForTheNewDraftRevision() =
        runTest {
            val zone = ZoneId.of("America/New_York")
            val originalMoment = EntryMoment.fromInstant(Instant.parse("2026-11-01T06:30:00Z"), zone)
            val original = DraftPayload(originalMoment, body = "Original entry", mood = 4, selection = TextSelection(4, 1))
            val store = DraftMemory(DraftSlot.Edit("12345678-1234-1234-1234-123456789abc"), original)
            val editor = ComposerController(store, this, ::fixedMoment)
            val prompts = ComposerPrompts(mood = false, tags = false)
            runCurrent()
            editor.save(prompts)
            advanceUntilIdle()
            val oldOffer = checkNotNull(editor.state.value.editConflict)
            val day = LocalDate.parse("2025-11-02")
            val clockTime = LocalTime.of(1, 30)
            assertNull(EntryMoment.fromLocal(day, clockTime, zone))
            val chosen = checkNotNull(EntryMoment.fromLocal(day, clockTime, zone, ZoneOffset.ofHours(-5)))
            editor.changeEditMoment(chosen)
            editor.saveEditAsNew(oldOffer)
            advanceUntilIdle()

            val saved = checkNotNull(store.recover())
            assertEquals(oldOffer.stamp.id, saved.stamp.id)
            assertEquals(oldOffer.stamp.revision + 1, saved.stamp.revision)
            assertEquals(original.copy(moment = chosen, manualTime = true), saved.payload)
            assertEquals("2025-11-02", saved.payload.moment.localDay)
            assertEquals("America/New_York", saved.payload.moment.zoneId)
            assertEquals(-18_000, saved.payload.moment.offsetSec)
            assertEquals(Instant.parse("2025-11-02T06:30:00Z").toEpochMilli(), saved.payload.moment.occurredMs)
            assertNull(editor.state.value.editConflict)
            assertTrue(store.posts.isEmpty())
        }

    @Test
    fun leavingTheEditRouteCancelsPausedAutosaveAndQueuedPublicationBeforeReopening() =
        runTest {
            val slot = DraftSlot.Edit("12345678-1234-1234-1234-123456789abc")
            val original = DraftPayload(fixedMoment(null), body = "Original entry")
            val store = DraftMemory(slot, original, rejectEditWithConflict = false)
            val prompts = ComposerPrompts(mood = false, tags = false)
            val route = Job(coroutineContext[Job])
            val editorScope = CoroutineScope(coroutineContext + Job(route))
            val oldEditor = ComposerController(store, editorScope, ::fixedMoment)
            try {
                runCurrent()
                oldEditor.edit(ComposerText.at("Last saved draft", 4, 2), oldEditor.state.value.editorEpoch)
                advanceUntilIdle()
                val committed = checkNotNull(store.recover())
                val writeStarted = CompletableDeferred<Unit>()
                val finishWrite = CompletableDeferred<Unit>()
                store.beforeWrite = {
                    writeStarted.complete(Unit)
                    finishWrite.await()
                }
                oldEditor.edit(ComposerText.at("Still writing", 13, 13), oldEditor.state.value.editorEpoch)
                runCurrent()
                assertTrue(writeStarted.isCompleted)
                oldEditor.save(prompts)
                runCurrent()
                assertEquals(ComposerWork.SAVE, oldEditor.state.value.work)

                route.cancel()
                val reopened = ComposerController(store, this, ::fixedMoment)
                runCurrent()
                oldEditor.save(prompts)
                finishWrite.complete(Unit)
                advanceUntilIdle()

                assertEquals(slot.entryId, reopened.editEntryId)
                assertEquals(committed.payload, reopened.state.value.payload)
                assertEquals(committed, store.recover())
                assertNull(oldEditor.state.value.posted)
                assertNull(reopened.state.value.posted)
                assertTrue(store.posts.isEmpty())

                reopened.edit(ComposerText.at("Edit after reopening", 20, 20), reopened.state.value.editorEpoch)
                reopened.save(prompts)
                advanceUntilIdle()
                assertEquals(
                    listOf(committed.stamp.id to "Edit after reopening"),
                    store.posts.map { it.key to it.value.body },
                )
                assertEquals(PublishResult.Published(committed.stamp.id.value, "2026-12-19"), reopened.state.value.posted)
                assertNull(store.recover())
            } finally {
                route.cancel()
            }
        }

    @Test
    fun mentionSelectionAndExactDuplicateEditPreserveOnlyTheLinkedPerson() =
        runTest {
            val store = DraftMemory()
            val composer =
                ComposerController(store, this, ::fixedMoment) { text ->
                    val boundaries = Regex("""\X""").findAll(text).map { it.range.last + 1 }.toSet() + 0
                    boundaries::contains
                }
            runCurrent()
            val epoch = composer.state.value.editorEpoch
            composer.edit(ComposerText.at("@ana @ana", 4, 4), epoch)
            val firstPerson = MentionPerson("person-one", "ana", "ana", "Anna", null, displayNameKey = "anna")
            val secondPerson = MentionPerson("person-two", "ana", "ana", "Anna", null, displayNameKey = "anna")
            val firstPrompt = MentionPrompt(TextSpan(0, 4), listOf(MentionChoice.Existing(firstPerson)))
            val secondPrompt = MentionPrompt(TextSpan(5, 9), listOf(MentionChoice.Existing(secondPerson)))

            assertEquals(TextSpan(0, 4), composer.selectMention(firstPrompt, firstPrompt.choices.single(), epoch)?.span)
            assertNull(composer.selectMention(firstPrompt, firstPrompt.choices.single(), epoch))
            assertEquals(TextSpan(5, 9), composer.selectMention(secondPrompt, secondPrompt.choices.single(), epoch)?.span)

            composer.edit(ComposerText.at("@ana", 0, 0), epoch, replaced = TextSpan(0, 5))
            advanceUntilIdle()
            val saved = checkNotNull(store.recover())
            assertEquals(
                listOf(DraftMention(DraftIdentity.Existing("person-two"), TextSpan(0, 4))),
                saved.payload.mentions,
            )
        }

    @Test
    fun voiceOnlyDraftBecomesPublishableAndRetainsOtherAttachmentsWhenAnotherTakeFails() =
        runTest {
            val store = DraftMemory()
            val composer = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()
            composer.addVoice { id ->
                assertEquals(id, store.recover()?.stamp?.id)
                store.addAttachments("kept-voice")
                true
            }
            advanceUntilIdle()
            assertTrue(composer.state.value.canSave)
            assertEquals(
                "",
                composer.state.value.payload
                    ?.body,
            )
            assertEquals(listOf("kept-voice"), composer.state.value.mediaIds)
            composer.addVoice { false }
            advanceUntilIdle()
            assertTrue(composer.state.value.canSave)
            assertEquals(listOf("kept-voice"), store.recover()?.stamp?.mediaIds)
            composer.save(ComposerPrompts(mood = false, tags = false), bypass = true)
            advanceUntilIdle()
            assertEquals(1, store.posts.size)
            assertNull(store.recover())
        }

    @Test
    fun explicitGalleryCopyUsesTheChosenDayAndDoesNotRewriteAnotherDraft() =
        runTest {
            val fixture = DraftMemory()
            val composer = ComposerController(fixture, this, ::fixedMoment)
            runCurrent()
            val selected = LocalDate.parse("2024-02-29")
            val other = selected.minusDays(1)
            assertEquals(
                GalleryAttachment.UNAVAILABLE,
                composer.attachGalleryPhoto(selected, { false }) {
                    error("Obsolete photo must never reach attachment")
                },
            )
            assertNull(fixture.recover())
            assertEquals(
                GalleryAttachment.ATTACHED,
                composer.attachGalleryPhoto(selected, { true }) {
                    assertEquals(it, fixture.recover()?.stamp?.id)
                    fixture.addAttachments("owned-synthetic-copy")
                    true
                },
            )
            val attached = checkNotNull(fixture.recover())
            assertEquals("2024-02-29", attached.payload.moment.localDay)
            assertEquals(listOf("owned-synthetic-copy"), composer.state.value.mediaIds)
            assertNull(attached.payload.place)
            assertEquals(
                GalleryAttachment.OTHER_DAY_DRAFT,
                composer.attachGalleryPhoto(other, { true }) {
                    error("Unrelated draft must never receive attachment")
                },
            )
            assertEquals(attached, fixture.recover())
            assertTrue(fixture.posts.isEmpty())
            composer.save(ComposerPrompts(mood = false, tags = false), bypass = true)
            advanceUntilIdle()
            assertEquals(
                "2024-02-29",
                fixture.posts.values
                    .single()
                    .moment.localDay,
            )
        }

    @Test
    fun aMissingOriginalCannotTrapAnEmptyDraftOnAnUnrelatedDay() =
        runTest {
            val fixture = DraftMemory()
            val composer = ComposerController(fixture, this, ::fixedMoment)
            runCurrent()
            val before = LocalDate.parse("2025-06-14")
            assertEquals(GalleryAttachment.UNAVAILABLE, composer.attachGalleryPhoto(before, { true }) { false })
            assertEquals(emptyList<String>(), composer.state.value.mediaIds)
            val otherDay = before.plusDays(1)
            assertEquals(
                GalleryAttachment.ATTACHED,
                composer.attachGalleryPhoto(otherDay, { true }) {
                    fixture.addAttachments("different-available-photo")
                    true
                },
            )
            assertEquals(
                "2025-06-15",
                fixture
                    .recover()
                    ?.payload
                    ?.moment
                    ?.localDay,
            )
        }

    @Test
    fun photoMetadataConfirmationIsIndependentAndSurvivesReorderAndRemoval() =
        runTest {
            val store = DraftMemory()
            val controller = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()

            var draftId: DraftId? = null
            controller.preparePicker {
                draftId = it
                true
            }
            advanceUntilIdle()

            val photoTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 10), LocalTime.of(8, 15), ZoneOffset.UTC))
            val photoPlace = DraftPlace(525_200_000, 134_050_000, PlaceSource.PHOTO.code)
            controller.finishPicker(
                id = checkNotNull(draftId),
                autoUsePhotoTimestamp = false,
                extractedMetadata = { PhotoMetadata(photoTime, photoPlace) },
            ) {
                store.addAttachments("photo-a", "photo-b")
                listOf(PhotoItem.Attached("photo-a"), PhotoItem.Attached("photo-b"))
            }
            advanceUntilIdle()

            assertEquals(PhotoMetadataSuggestion(photoTime, photoPlace), controller.state.value.photoMetadata)
            assertEquals(
                fixedMoment(null),
                controller.state.value.payload
                    ?.moment,
            )
            assertNull(
                controller.state.value.payload
                    ?.place,
            )

            controller.applyPhotoMoment(photoTime)
            advanceUntilIdle()
            assertEquals(
                photoTime,
                controller.state.value.payload
                    ?.moment,
            )
            assertEquals(PhotoMetadataSuggestion(null, photoPlace), controller.state.value.photoMetadata)

            controller.dismissPhotoPlace()
            advanceUntilIdle()
            assertNull(
                controller.state.value.payload
                    ?.place,
            )
            assertNull(controller.state.value.photoMetadata)

            controller.moveMedia("photo-b", -1)
            advanceUntilIdle()
            assertEquals(listOf("photo-b", "photo-a"), controller.state.value.mediaIds)
            assertEquals(
                photoTime,
                controller.state.value.payload
                    ?.moment,
            )

            controller.removeMedia("photo-a")
            advanceUntilIdle()
            assertEquals(listOf("photo-b"), controller.state.value.mediaIds)
            assertEquals(
                photoTime,
                controller.state.value.payload
                    ?.moment,
            )
        }

    @Test
    fun photoTimestampPreferenceAutoAppliesOnceWithoutOverwritingOnSecondBatch() =
        runTest {
            val store = DraftMemory()
            val controller = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()

            var draftId: DraftId? = null
            controller.preparePicker {
                draftId = it
                true
            }
            advanceUntilIdle()

            val firstTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 11), LocalTime.of(10, 0), ZoneOffset.UTC))
            val secondTime = checkNotNull(EntryMoment.fromLocal(LocalDate.of(2026, 12, 12), LocalTime.of(14, 0), ZoneOffset.UTC))
            val place = DraftPlace(400_000_000, -700_000_000, PlaceSource.PHOTO.code)
            controller.finishPicker(
                id = checkNotNull(draftId),
                autoUsePhotoTimestamp = true,
                extractedMetadata = { PhotoMetadata(firstTime, place) },
            ) {
                store.addAttachments("first")
                listOf(PhotoItem.Attached("first"))
            }
            advanceUntilIdle()

            assertEquals(
                firstTime,
                controller.state.value.payload
                    ?.moment,
            )
            assertNull(
                controller.state.value.payload
                    ?.place,
            )
            assertEquals(PhotoMetadataSuggestion(null, place), controller.state.value.photoMetadata)

            controller.dismissPhotoPlace()
            controller.preparePicker {
                draftId = it
                true
            }
            advanceUntilIdle()
            controller.finishPicker(
                id = checkNotNull(draftId),
                autoUsePhotoTimestamp = true,
                extractedMetadata = { PhotoMetadata(secondTime, null) },
            ) {
                store.addAttachments("second")
                listOf(PhotoItem.Attached("second"))
            }
            advanceUntilIdle()

            assertEquals(
                firstTime,
                controller.state.value.payload
                    ?.moment,
            )
            assertNull(controller.state.value.photoMetadata)
        }

    @Test
    fun manualTimeAndExplicitPlaceClearSurviveSubsequentPhotoAttachments() =
        runTest {
            val store = DraftMemory()
            val controller = ComposerController(store, this, ::fixedMoment)
            advanceUntilIdle()

            val manualTime =
                EntryMoment
                    .fromLocal(LocalDate.of(2026, 11, 30), LocalTime.of(22, 15), ZoneOffset.UTC)
                    .let(::checkNotNull)
            controller.applyManualMoment(manualTime)
            controller.applyManualPlace(DraftPlace(null, null, PlaceSource.MANUAL.code, label = "Studio"))
            controller.applyManualPlace(null)
            advanceUntilIdle()

            assertEquals(
                manualTime,
                controller.state.value.payload
                    ?.moment,
            )
            assertNull(
                controller.state.value.payload
                    ?.place,
            )
            assertTrue(
                controller.state.value.payload
                    ?.manualTime == true,
            )
            assertTrue(
                controller.state.value.payload
                    ?.manualPlace == true,
            )
            val saved = checkNotNull(store.recover())
            assertEquals(manualTime, saved.payload.moment)
            assertTrue(saved.payload.manualPlace)
            assertFalse(controller.state.value.canSave)

            var draftId: DraftId? = null
            controller.preparePicker {
                draftId = it
                true
            }
            advanceUntilIdle()

            val photoTime =
                checkNotNull(
                    EntryMoment.fromLocal(LocalDate.of(2026, 12, 5), LocalTime.of(9, 0), ZoneOffset.UTC),
                )
            val photoPlace = DraftPlace(488_566_000, 23_522_000, PlaceSource.PHOTO.code)
            controller.finishPicker(
                id = checkNotNull(draftId),
                autoUsePhotoTimestamp = true,
                extractedMetadata = { PhotoMetadata(photoTime, photoPlace) },
            ) {
                store.addAttachments("photo-after-clear")
                listOf(PhotoItem.Attached("photo-after-clear"))
            }
            advanceUntilIdle()

            controller.applyPhotoMoment(photoTime)
            controller.applyPhotoPlace(photoPlace)
            advanceUntilIdle()
            assertEquals(
                manualTime,
                controller.state.value.payload
                    ?.moment,
            )
            assertNull(
                controller.state.value.payload
                    ?.place,
            )
            assertNull(controller.state.value.photoMetadata)
        }

    private fun fixedMoment(day: LocalDate?): EntryMoment = composerMoment(day, Instant.parse("2026-12-19T17:00:00Z"), ZoneId.of("UTC"))

    @Test
    fun personPrefillKeepsDraftMetadataAndAppendsOneSpecificPersonId() =
        runTest {
            val store = DraftMemory()
            val controller = ComposerController(store, this, ::fixedMoment)
            runCurrent()
            val epoch = controller.state.value.editorEpoch
            controller.edit(ComposerText.at("Hi 😀", 5, 5), epoch)
            controller.openMood()
            val mood = controller.state.value.panel as ComposerPanel.Mood
            controller.stageMood(mood, 3)
            controller.acceptMood(mood)

            controller.prefillMention("second-anna", "anna-")
            assertEquals(
                "Hi 😀",
                controller.state.value.payload
                    ?.body,
            )
            controller.prefillMention("second-anna", "ann2")
            controller.edit(ComposerText.at("stale callback", 0, 0), epoch)
            advanceUntilIdle()

            val payload = checkNotNull(store.recover()).payload
            assertEquals("Hi 😀 @ann2 ", payload.body)
            assertEquals(3, payload.mood)
            assertEquals(TextSelection(12, 12), payload.selection)
            assertEquals(listOf(DraftMention(DraftIdentity.Existing("second-anna"), TextSpan(6, 11))), payload.mentions)
        }

    private class DraftMemory(
        override val slot: DraftSlot = DraftSlot.New,
        private val original: DraftPayload? = null,
        private val rejectEditWithConflict: Boolean = true,
    ) : ComposerDraftStore {
        private var draft: JournalDraft? = null
        val posts = linkedMapOf<DraftId, DraftPayload>()
        var rejectNextSave = false
        var beforeWrite: suspend () -> Unit = {}

        fun addAttachments(vararg ids: String) {
            val saved = checkNotNull(draft)
            draft = saved.copy(stamp = saved.stamp.copy(mediaIds = saved.stamp.mediaIds + ids))
        }

        var recoveryReads = 0
            private set

        override suspend fun recover(): JournalDraft? {
            recoveryReads++
            return draft
        }

        override suspend fun begin(moment: EntryMoment): JournalDraft? =
            draft
                ?: (if (slot is DraftSlot.Edit) original else DraftPayload(moment))?.let {
                    JournalDraft(DraftStamp(DraftId(UUID.randomUUID().toString()), 0, emptyList()), it).also { draft = it }
                }

        override suspend fun write(
            id: DraftId,
            revision: Int,
            payload: DraftPayload,
        ): JournalDraft? {
            beforeWrite()
            return draft
                ?.takeIf { it.stamp.id == id && revision > it.stamp.revision }
                ?.let { JournalDraft(it.stamp.copy(revision = revision), payload) }
                ?.also { draft = it }
        }

        override suspend fun discard(id: DraftId): Boolean {
            if (draft?.stamp?.id != id) return false
            draft = null
            return true
        }

        var attachmentOrderCalls = 0
            private set

        override suspend fun orderAttachments(
            stamp: DraftStamp,
            orderedIds: List<String>,
        ): JournalDraft? {
            attachmentOrderCalls++
            val saved = draft?.takeIf { it.stamp == stamp } ?: return null
            require(orderedIds.size == orderedIds.toSet().size && stamp.mediaIds.containsAll(orderedIds))
            return saved.copy(stamp = stamp.copy(mediaIds = orderedIds)).also { draft = it }
        }

        override suspend fun publish(stamp: DraftStamp): PublishResult {
            if (rejectNextSave) {
                rejectNextSave = false
                error("Synthetic write failure")
            }
            val ready = draft?.takeIf { it.stamp == stamp } ?: return PublishResult.DraftClosed
            return if (slot is DraftSlot.Edit && rejectEditWithConflict) {
                PublishResult.EditConflict(slot.entryId, 2)
            } else {
                post(ready)
            }
        }

        override suspend fun publishEditAsNew(stamp: DraftStamp): PublishResult {
            val ready = draft?.takeIf { slot is DraftSlot.Edit && it.stamp == stamp } ?: return PublishResult.DraftClosed
            return post(ready)
        }

        private fun post(ready: JournalDraft): PublishResult.Published {
            posts[ready.stamp.id] = ready.payload
            draft = null
            return PublishResult.Published(ready.stamp.id.value, ready.payload.moment.localDay)
        }
    }
}
