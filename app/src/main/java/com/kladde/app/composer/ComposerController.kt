package com.kladde.app.composer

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
import com.kladde.app.mentions.AppliedMention
import com.kladde.app.mentions.MentionChoice
import com.kladde.app.mentions.MentionPrompt
import com.kladde.app.mentions.isMentionHandle
import com.kladde.app.moods.MoodSelection
import com.kladde.app.photos.PhotoItem
import com.kladde.app.photos.PhotoMetadata
import com.kladde.app.photos.PhotoMetadataSuggestion
import com.kladde.app.photos.PhotoRejection
import com.kladde.app.photos.mergeMetadataSuggestion
import com.kladde.app.photos.resolvePhotoMetadata
import com.kladde.app.tagging.TagOption
import com.kladde.app.tagging.TagSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId

internal data class ComposerPrompts(
    val mood: Boolean,
    val tags: Boolean,
)

internal sealed interface ComposerPanel {
    data object Add : ComposerPanel

    data object DateTime : ComposerPanel

    data object Place : ComposerPanel

    data class Mood(
        val selection: MoodSelection,
        val prompts: ComposerPrompts?,
    ) : ComposerPanel

    data class Tags(
        val saving: Boolean = false,
    ) : ComposerPanel

    data object Discard : ComposerPanel

    data class Replace(
        val day: LocalDate,
        val tag: TagOption? = null,
    ) : ComposerPanel
}

internal enum class ComposerWork { OPEN, SAVE, DISCARD, PICKER }

internal enum class ComposerProblem { OPEN, DRAFT, SAVE, DISCARD, MEDIA, PARTIAL_MEDIA, PICKER }

internal class ComposerEditConflict(
    val result: PublishResult.EditConflict,
    val stamp: DraftStamp,
)

internal data class ComposerState(
    val draftId: DraftId? = null,
    val payload: DraftPayload? = null,
    val mediaIds: List<String> = emptyList(),
    val day: LocalDate? = null,
    val editorEpoch: Int = 0,
    val work: ComposerWork? = ComposerWork.OPEN,
    val panel: ComposerPanel? = null,
    val problem: ComposerProblem? = null,
    val photoImportRejections: Map<Int, PhotoRejection> = emptyMap(),
    val photoMetadata: PhotoMetadataSuggestion? = null,
    val placeNotice: Int? = null,
    val posted: PublishResult.Published? = null,
    val editUnavailable: Boolean = false,
    val editConflict: ComposerEditConflict? = null,
    val editDiscarded: DraftStamp? = null,
) {
    val editable get() = work == null && problem != ComposerProblem.OPEN && !editUnavailable && editDiscarded == null
    val canSave get() = editable && payload?.hasPublishableContent(mediaIds.size) == true
    val hasDraft get() =
        payload?.let {
            it.body.isNotEmpty() || it.mood != null || it.tags.isNotEmpty() || it.place != null ||
                it.manualTime || it.manualPlace || mediaIds.isNotEmpty()
        } == true
}

internal class ComposerController(
    private val store: ComposerDraftStore,
    private val scope: CoroutineScope,
    private val moment: (LocalDate?) -> EntryMoment = { composerMoment(it) },
    private val graphemeBoundaries: (String) -> (Int) -> Boolean = ::icuGraphemeBoundaries,
) {
    private val mutable = MutableStateFlow(ComposerState())
    val state = mutable.asStateFlow()
    private var current: ComposerState
        get() = mutable.value
        set(value) {
            mutable.value = value
        }

    private val serial = Mutex()
    private var durable: JournalDraft? = null
    private var freshEditStamp: DraftStamp? = null
    private var autosave: Job? = null
    val editEntryId = (store.slot as? DraftSlot.Edit)?.entryId
    private val editing get() = editEntryId != null
    private val editable get() = scope.isActive && current.editable && (!editing || durable != null)

    init {
        recover()
    }

    fun requestDay(day: LocalDate) {
        if (!editable || editing) return
        if (current.hasDraft && current.payload?.moment?.localDay != day.toString()) {
            current = current.copy(panel = ComposerPanel.Replace(day))
        } else if (!current.hasDraft) {
            val payload = current.payload?.copy(moment = moment(day))
            current = current.copy(day = day, payload = payload)
            queueAutosave()
        }
    }

    fun changeEditMoment(moment: EntryMoment) {
        if (!editable || !editing) return
        val payload = current.payload ?: return
        if (payload.moment == moment && payload.manualTime) return
        current =
            current.copy(
                payload = payload.copy(moment = moment, manualTime = true),
                photoMetadata = current.photoMetadata?.copy(moment = null)?.takeUnless { it.isEmpty },
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun applyManualMoment(moment: EntryMoment) {
        if (!editable) return
        val payload = current.payload ?: DraftPayload(moment)
        if (payload.moment == moment && payload.manualTime) {
            current = current.copy(panel = null)
            return
        }
        current =
            current.copy(
                payload = payload.copy(moment = moment, manualTime = true),
                panel = null,
                photoMetadata = current.photoMetadata?.copy(moment = null)?.takeUnless { it.isEmpty },
                posted = null,
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun applyManualPlace(
        place: DraftPlace?,
        notice: Int? = null,
    ) {
        if (!editable) return
        val payload = current.payload ?: DraftPayload(moment(current.day))
        current =
            current.copy(
                payload = payload.copy(place = place, manualPlace = true),
                panel = if (notice != null) ComposerPanel.Place else null,
                placeNotice = notice,
                photoMetadata = current.photoMetadata?.copy(place = null)?.takeUnless { it.isEmpty },
                posted = null,
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun showPlaceWithNotice(notice: Int) {
        if (!editable) return
        current = current.copy(panel = ComposerPanel.Place, placeNotice = notice)
    }

    fun applyPhotoMoment(moment: EntryMoment) {
        if (!editable || current.photoMetadata?.moment != moment) return
        val payload = current.payload?.takeUnless { it.manualTime } ?: return
        current =
            current.copy(
                payload = payload.copy(moment = moment),
                photoMetadata = current.photoMetadata?.copy(moment = null)?.takeUnless { it.isEmpty },
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun dismissPhotoMoment() {
        current = current.copy(photoMetadata = current.photoMetadata?.copy(moment = null)?.takeUnless { it.isEmpty })
    }

    fun applyPhotoPlace(place: DraftPlace) {
        if (!editable || current.photoMetadata?.place != place) return
        val payload = current.payload?.takeUnless { it.manualPlace } ?: return
        current =
            current.copy(
                payload = payload.copy(place = place),
                photoMetadata = current.photoMetadata?.copy(place = null)?.takeUnless { it.isEmpty },
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun dismissPhotoPlace() {
        current = current.copy(photoMetadata = current.photoMetadata?.copy(place = null)?.takeUnless { it.isEmpty })
    }

    fun dismissPhotoMetadata() {
        current = current.copy(photoMetadata = null)
    }

    fun edit(
        value: ComposerText,
        epoch: Int,
        replaced: TextSpan? = null,
    ) {
        if (epoch != current.editorEpoch || !editable || (current.payload == null && value.body.isEmpty())) return
        val payload = (current.payload ?: DraftPayload(moment(current.day))).withText(value, replaced, graphemeBoundaries)
        if (payload == current.payload) return
        current = current.copy(payload = payload, posted = null, problem = null, editConflict = null)
        queueAutosave()
    }

    fun selectMention(
        prompt: MentionPrompt,
        choice: MentionChoice,
        epoch: Int,
    ): AppliedMention? {
        if (epoch != current.editorEpoch || !editable) return null
        val base = current.payload ?: DraftPayload(moment(current.day))
        val (updated, applied) = base.applyMention(prompt, choice, graphemeBoundaries) ?: return null
        current = current.copy(payload = updated, posted = null, problem = null, editConflict = null)
        queueAutosave()
        return applied
    }

    fun prefillMention(
        personId: String,
        handle: String,
    ) {
        if (!editable || editing || !isMentionHandle(handle)) return
        val base = current.payload ?: DraftPayload(moment(current.day))
        val prefix = if (base.body.isEmpty() || base.body.last().isWhitespace()) "" else " "
        val token = "@$handle"
        val start = base.body.length + prefix.length
        val end = start + token.length
        val body = base.body + prefix + token + " "
        val next =
            base.copy(
                body = body,
                selection = TextSelection(body.length, body.length),
                mentions = base.mentions + DraftMention(DraftIdentity.Existing(personId), TextSpan(start, end)),
            )
        current =
            current.copy(
                payload = next,
                editorEpoch = current.editorEpoch + 1,
                posted = null,
                problem = null,
                editConflict = null,
            )
        queueAutosave()
    }

    fun prefillTag(
        tag: TagOption,
        requestedDay: LocalDate?,
    ) {
        if (!editable || editing) return
        if (current.hasDraft && requestedDay != null && current.payload?.moment?.localDay != requestedDay.toString()) {
            current = current.copy(panel = ComposerPanel.Replace(requestedDay, tag))
            return
        }
        val day = if (current.hasDraft) current.day else requestedDay ?: current.day
        val original = current.payload ?: DraftPayload(moment(day))
        val base = if (!current.hasDraft && requestedDay != null) original.copy(moment = moment(requestedDay)) else original
        val payload = base.copy(tags = TagSelection.pickExisting(base.tags, tag))
        if (payload == current.payload) return
        current = current.copy(day = day, payload = payload, posted = null, problem = null, editConflict = null)
        queueAutosave()
    }

    fun show(panel: ComposerPanel?) {
        if (editable) current = current.copy(panel = panel, placeNotice = if (panel == ComposerPanel.Place) current.placeNotice else null)
    }

    fun applyTags(
        panel: ComposerPanel.Tags,
        baseline: List<DraftTag>,
        selected: List<DraftTag>?,
    ): Boolean {
        if (!editable || current.panel !== panel) return false
        val payload = current.payload ?: DraftPayload(moment(current.day))
        if (selected != null && baseline != payload.tags) return false
        if (selected == null || selected == payload.tags) {
            current = current.copy(panel = null)
        } else {
            current =
                current.copy(
                    payload = payload.copy(tags = selected),
                    panel = null,
                    posted = null,
                    problem = null,
                    editConflict = null,
                )
            queueAutosave()
        }
        if (panel.saving) save(ComposerPrompts(mood = false, tags = false), bypass = true)
        return true
    }

    fun openMood() = openMood(prompts = null)

    private fun openMood(prompts: ComposerPrompts?) {
        if (!editable || current.panel is ComposerPanel.Mood) return
        current = current.copy(panel = ComposerPanel.Mood(MoodSelection(MoodSelection.Session(current.payload?.mood)), prompts))
    }

    fun stageMood(
        from: ComposerPanel.Mood,
        level: Int?,
    ) {
        val panel = activeMood(from) ?: return
        if (level == null && panel.prompts != null) return
        current = current.copy(panel = panel.copy(selection = panel.selection.stage(level)))
    }

    fun cancelMood(from: ComposerPanel.Mood) {
        if (activeMood(from) != null) current = current.copy(panel = null)
    }

    fun acceptMood(from: ComposerPanel.Mood) {
        val panel = activeMood(from)?.takeIf { it.selection.canConfirm } ?: return
        val saved = current.payload
        val choice = panel.selection.level
        if (choice == saved?.mood) {
            current = current.copy(panel = null)
        } else {
            val draft = saved ?: DraftPayload(moment(current.day))
            current =
                current.copy(
                    payload = draft.copy(mood = choice),
                    panel = null,
                    posted = null,
                    editConflict = null,
                )
            queueAutosave()
        }
        panel.prompts?.let { save(it.copy(mood = false)) }
    }

    fun skipMood(
        from: ComposerPanel.Mood,
        bypass: Boolean = false,
    ) {
        val prompts = activeMood(from)?.prompts ?: return
        current = current.copy(panel = null)
        save(prompts.copy(mood = false), bypass)
    }

    private fun activeMood(from: ComposerPanel.Mood): ComposerPanel.Mood? =
        (current.panel as? ComposerPanel.Mood)?.takeIf {
            editable && it.selection.session === from.selection.session
        }

    fun save(
        prompts: ComposerPrompts,
        bypass: Boolean = false,
    ) {
        if (!editable || !current.canSave) return
        val payload = checkNotNull(current.payload)
        when {
            !editing && !bypass && prompts.mood && payload.mood == null -> {
                openMood(prompts)
            }

            !editing && !bypass && prompts.tags && payload.tags.isEmpty() -> {
                show(ComposerPanel.Tags(saving = true))
            }

            else -> {
                execute(ComposerWork.SAVE, ComposerProblem.SAVE) {
                    val stamp = persist()?.stamp ?: error("No draft to publish")
                    when (val result = store.publish(stamp)) {
                        is PublishResult.Published -> {
                            finishPublication(result)
                        }

                        is PublishResult.EditConflict -> {
                            check(editing) { "Only an edit can conflict" }
                            current = current.copy(editConflict = ComposerEditConflict(result, stamp))
                        }

                        PublishResult.DraftClosed -> {
                            check(editing) { "Draft did not publish" }
                            closeUnavailableEdit()
                        }

                        else -> {
                            error("Draft did not publish")
                        }
                    }
                }
            }
        }
    }

    fun dismissEditConflict(conflict: ComposerEditConflict) {
        if (current.editConflict === conflict) current = current.copy(editConflict = null)
    }

    fun saveEditAsNew(conflict: ComposerEditConflict) {
        val saved = durable ?: return
        if (!editable || !editing || current.editConflict !== conflict || saved.stamp != conflict.stamp ||
            current.payload != saved.payload || current.mediaIds != saved.stamp.mediaIds
        ) {
            return
        }
        execute(ComposerWork.SAVE, ComposerProblem.SAVE) {
            when (val result = store.publishEditAsNew(conflict.stamp)) {
                is PublishResult.Published -> finishPublication(result)
                PublishResult.DraftClosed -> closeUnavailableEdit()
                else -> error("Edit did not publish as new")
            }
        }
    }

    private fun finishPublication(result: PublishResult.Published) {
        durable = null
        current = ComposerState(editorEpoch = current.editorEpoch + 1, work = null, posted = result)
    }

    private fun closeUnavailableEdit() {
        durable = null
        current = ComposerState(editorEpoch = current.editorEpoch + 1, work = null, editUnavailable = true)
    }

    fun cancelEdit(editorPristine: Boolean) {
        if (!editing || !editable) return
        val saved = durable
        if (!editorPristine || saved == null || freshEditStamp != saved.stamp ||
            saved.stamp.revision != 0 || current.payload != saved.payload || current.mediaIds != saved.stamp.mediaIds ||
            current.draftId != saved.stamp.id || current.panel != null || current.problem != null ||
            current.editConflict != null || current.photoMetadata != null || current.photoImportRejections.isNotEmpty() ||
            current.placeNotice != null || current.posted != null || autosave?.isActive == true
        ) {
            show(ComposerPanel.Discard)
            return
        }
        execute(ComposerWork.DISCARD, ComposerProblem.DISCARD) {
            val removed =
                try {
                    store.discardPristineEdit(saved.stamp)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
            if (removed) {
                durable = null
                current = ComposerState(editorEpoch = current.editorEpoch + 1, work = null, editDiscarded = saved.stamp)
            } else {
                current = current.copy(panel = ComposerPanel.Discard)
            }
        }
    }

    fun discard() {
        if (editing && current.panel != ComposerPanel.Discard) return
        val replacement = current.panel as? ComposerPanel.Replace
        execute(ComposerWork.DISCARD, ComposerProblem.DISCARD) {
            val stamp = durable?.stamp
            if (stamp != null) {
                val removed = store.discard(stamp.id)
                check(!editing || removed) { "Edit draft was not discarded" }
            }
            durable = null
            current =
                ComposerState(
                    day = replacement?.day,
                    editorEpoch = current.editorEpoch + 1,
                    work = null,
                    editDiscarded = stamp.takeIf { editing },
                )
            if (replacement?.tag != null) prefillTag(replacement.tag, replacement.day)
        }
    }

    fun removeMedia(id: String) {
        if (id in current.mediaIds) updateAttachmentOrder { it - id }
    }

    fun moveMedia(
        id: String,
        delta: Int,
    ) {
        if (delta != -1 && delta != 1) return
        val displayed = current.mediaIds
        val from = displayed.indexOf(id)
        val to = from + delta
        if (from < 0 || to !in displayed.indices) return
        updateAttachmentOrder { savedOrder ->
            check(savedOrder == displayed) { "Draft attachment order changed" }
            savedOrder.toMutableList().apply { add(to, removeAt(from)) }
        }
    }

    private fun updateAttachmentOrder(order: (List<String>) -> List<String>) {
        execute(ComposerWork.DISCARD, ComposerProblem.MEDIA) {
            val saved = persist() ?: error("No draft attachment")
            currentCoroutineContext().ensureActive()
            val updated =
                store.orderAttachments(saved.stamp, order(saved.stamp.mediaIds))
                    ?: error("Draft attachment order changed")
            currentCoroutineContext().ensureActive()
            durable = updated
            current = current.copy(mediaIds = updated.stamp.mediaIds)
        }
    }

    fun prepareVoice(start: (DraftId) -> Unit) {
        execute(ComposerWork.PICKER, ComposerProblem.MEDIA) {
            val draft = persist(force = true)?.stamp?.id ?: error("No draft for voice note")
            currentCoroutineContext().ensureActive()
            start(draft)
        }
    }

    fun addVoice(attach: suspend (DraftId) -> Boolean) {
        execute(ComposerWork.PICKER, ComposerProblem.MEDIA) {
            val saved = persist(force = true) ?: error("No draft for voice note")
            if (!attach(saved.stamp.id)) return@execute
            val updated =
                store.recover()?.takeIf { it.stamp.id == saved.stamp.id }
                    ?: error("Voice note draft closed")
            currentCoroutineContext().ensureActive()
            durable = updated
            current = current.copy(payload = current.payload ?: updated.payload, mediaIds = updated.stamp.mediaIds)
        }
    }

    suspend fun attachGalleryPhoto(
        day: LocalDate,
        isCurrent: () -> Boolean,
        import: suspend (DraftId) -> Boolean,
    ): GalleryAttachment =
        serial.withLock {
            if (!isCurrent() || !editable || store.slot != DraftSlot.New) return@withLock GalleryAttachment.UNAVAILABLE
            if (current.payload?.moment?.localDay != day.toString() && current.hasDraft) {
                return@withLock GalleryAttachment.OTHER_DAY_DRAFT
            }
            val previous = current
            current =
                current.copy(
                    day = day,
                    payload = current.payload?.takeIf { it.moment.localDay == day.toString() } ?: DraftPayload(moment(day)),
                    work = ComposerWork.PICKER,
                )
            try {
                val stamp = persist(force = true)?.stamp ?: return@withLock GalleryAttachment.UNAVAILABLE
                if (!isCurrent() || !import(stamp.id)) return@withLock GalleryAttachment.UNAVAILABLE
                currentCoroutineContext().ensureActive()
                val updated = store.recover()?.takeIf { it.stamp.id == stamp.id } ?: return@withLock GalleryAttachment.UNAVAILABLE
                durable = updated
                current = current.copy(mediaIds = updated.stamp.mediaIds, problem = null, photoImportRejections = emptyMap())
                GalleryAttachment.ATTACHED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                GalleryAttachment.UNAVAILABLE
            } finally {
                if (durable == null) {
                    current = previous
                } else {
                    current = current.copy(work = null)
                }
            }
        }

    fun preparePicker(launch: (DraftId) -> Boolean) {
        execute(ComposerWork.PICKER, ComposerProblem.PICKER) {
            val id = persist(force = true)?.stamp?.id ?: error("No draft for picker")
            if (!launch(id)) error("Picker unavailable")
        }
    }

    fun isNewPhotoPlaceholder(id: DraftId): Boolean =
        store.slot == DraftSlot.New && durable?.stamp == DraftStamp(id, 0, emptyList()) &&
            current.payload == null && current.day == null

    fun cancelPhotoPlaceholder(id: DraftId): Job =
        scope.launch {
            serial.withLock {
                if (!editable || current.draftId != id || current.hasDraft || current.day != null) return@withLock
                current = current.copy(work = ComposerWork.PICKER)
                try {
                    if (store.discardUnusedPhotoDraft(id)) {
                        durable = null
                        current = current.copy(draftId = null, payload = null)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    current = current.copy(problem = ComposerProblem.DISCARD)
                } finally {
                    current = current.copy(work = null)
                }
            }
        }

    fun photoMetadataZone(): ZoneId =
        current.payload
            ?.moment
            ?.zoneId
            ?.let(ZoneId::of) ?: ZoneId.systemDefault()

    fun finishPicker(
        id: DraftId,
        autoUsePhotoTimestamp: Boolean = false,
        extractedMetadata: (() -> PhotoMetadata?)? = null,
        import: suspend () -> List<PhotoItem>,
    ): Job {
        return scope.launch {
            serial.withLock {
                if (durable?.stamp?.id != id || !editable) return@withLock
                val priorPhotos = current.mediaIds.isNotEmpty()
                val priorPayload = current.payload
                current =
                    current.copy(
                        work = ComposerWork.PICKER,
                        editConflict = null,
                        problem = null,
                        photoImportRejections = emptyMap(),
                    )
                try {
                    val results = import()
                    currentCoroutineContext().ensureActive()
                    val rejections =
                        buildMap {
                            results.forEachIndexed { index, item ->
                                if (item is PhotoItem.Rejected) {
                                    if (item.reason == PhotoRejection.DRAFT_CLOSED) return@withLock
                                    put(index + 1, item.reason)
                                }
                            }
                        }
                    val updated = store.recover()?.takeIf { it.stamp.id == id } ?: return@withLock
                    currentCoroutineContext().ensureActive()
                    durable = updated
                    val attachedAny = results.any { it is PhotoItem.Attached }
                    val extracted = if (attachedAny) extractedMetadata?.invoke() else null
                    val basePayload = priorPayload ?: updated.payload
                    val resolution =
                        extracted?.let {
                            val hasContent = basePayload.body.isNotBlank() || basePayload.mood != null || basePayload.tags.isNotEmpty()
                            resolvePhotoMetadata(
                                currentMoment = basePayload.moment,
                                currentPlace = basePayload.place,
                                draftHasExistingContent = hasContent,
                                hasPriorPhotos = priorPhotos,
                                autoUsePhotoTimestamp = autoUsePhotoTimestamp,
                                extracted = it,
                                manualTime = basePayload.manualTime,
                                manualPlace = basePayload.manualPlace,
                            )
                        }
                    val nextPayload = resolution?.autoApplyMoment?.let { basePayload.copy(moment = it) } ?: basePayload
                    current =
                        current.copy(
                            payload = nextPayload,
                            mediaIds = updated.stamp.mediaIds,
                            problem =
                                when {
                                    rejections.size == results.size -> ComposerProblem.MEDIA
                                    rejections.isNotEmpty() -> ComposerProblem.PARTIAL_MEDIA
                                    else -> null
                                },
                            photoImportRejections = rejections,
                            photoMetadata = mergeMetadataSuggestion(current.photoMetadata, resolution?.prompt),
                        )
                    if (resolution?.autoApplyMoment != null) {
                        val persisted = store.write(updated.stamp.id, updated.stamp.revision + 1, nextPayload)
                        if (persisted != null) durable = persisted
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    current = current.copy(problem = ComposerProblem.MEDIA)
                } finally {
                    current = current.copy(work = null)
                }
            }
        }
    }

    fun clearReceipt() {
        current = current.copy(posted = null)
    }

    fun retry() {
        if (!scope.isActive) return
        when (current.problem) {
            ComposerProblem.OPEN -> recover()
            ComposerProblem.DRAFT -> queueAutosave()
            ComposerProblem.SAVE -> save(ComposerPrompts(mood = false, tags = false), bypass = true)
            else -> current = current.copy(problem = null, photoImportRejections = emptyMap())
        }
    }

    private fun recover() {
        freshEditStamp = null
        current = current.copy(work = ComposerWork.OPEN, problem = null, editConflict = null, editUnavailable = false)
        scope.launch {
            serial.withLock {
                try {
                    val recovered = store.recover()
                    val fresh = if (editing && recovered == null) store.beginFreshEdit(moment(null)) else null
                    val saved = recovered ?: fresh ?: if (editing) store.begin(moment(null)) else null
                    freshEditStamp = fresh?.stamp
                    durable = saved
                    current =
                        current.copy(
                            draftId = saved?.stamp?.id,
                            payload = saved?.payload,
                            mediaIds = saved?.stamp?.mediaIds.orEmpty(),
                            work = null,
                            editUnavailable = editing && saved == null,
                        )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    current = current.copy(work = null, problem = ComposerProblem.OPEN)
                }
            }
        }
    }

    private fun queueAutosave() {
        freshEditStamp = null
        if (autosave?.isActive == true) return
        autosave =
            scope.launch {
                serial.withLock {
                    try {
                        while (current.work == null && current.payload != durable?.payload) {
                            if (persist() == null) break
                        }
                        if (current.problem == ComposerProblem.DRAFT) current = current.copy(problem = null)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (current.work == null) current = current.copy(problem = ComposerProblem.DRAFT)
                    }
                }
            }
    }

    private suspend fun persist(force: Boolean = false): JournalDraft? {
        val payload = current.payload ?: if (force) DraftPayload(moment(current.day)) else return null
        if (durable == null && !force && !current.hasDraft) return null
        val start = durable ?: checkNotNull(store.begin(payload.moment)).also { durable = it }
        val updated =
            if (payload == start.payload) {
                start
            } else {
                store.write(start.stamp.id, start.stamp.revision + 1, payload) ?: error("Draft revision changed")
            }
        durable = updated
        current = current.copy(draftId = updated.stamp.id, mediaIds = updated.stamp.mediaIds)
        return updated
    }

    private fun execute(
        work: ComposerWork,
        problem: ComposerProblem,
        block: suspend () -> Unit,
    ) {
        if (!editable) return
        freshEditStamp = null
        val previousPanel = current.panel
        current =
            current.copy(
                work = work,
                panel = null,
                problem = null,
                posted = null,
                editConflict = null,
                photoImportRejections = emptyMap(),
            )
        scope.launch {
            serial.withLock {
                try {
                    block()
                    current = current.copy(work = null)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    current =
                        current.copy(
                            work = null,
                            panel = previousPanel.takeIf { work == ComposerWork.DISCARD },
                            problem = problem,
                        )
                }
            }
        }
    }
}
