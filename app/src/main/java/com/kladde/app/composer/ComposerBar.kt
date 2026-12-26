package com.kladde.app.composer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceCapturePanel
import com.kladde.app.audio.VoiceCaptureState
import com.kladde.app.audio.VoiceComposerControls
import com.kladde.app.audio.VoicePlayback
import com.kladde.app.cloudspeech.CloudSpeechController
import com.kladde.app.cloudspeech.VoiceTranscriptPanel
import com.kladde.app.database.JournalRules
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdePlush
import com.kladde.app.design.KladdePlushArt
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.design.MoodFaceReactive
import com.kladde.app.design.moodLabelRes
import com.kladde.app.design.pressScale
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.TextSpan
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.maps.MapTileSession
import com.kladde.app.media.MediaRepository
import com.kladde.app.mentions.ContiguousEditRange
import com.kladde.app.mentions.MentionChoice
import com.kladde.app.mentions.MentionNameIndex
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.mentions.MentionPrompt
import com.kladde.app.mentions.MentionPrompts
import com.kladde.app.mentions.MentionSuggestionCard
import com.kladde.app.mentions.activeNamePrompt
import com.kladde.app.mentions.findActiveMentionPrompt
import com.kladde.app.mentions.mentionDecorations
import com.kladde.app.photos.PhotoImportFeedback
import com.kladde.app.photos.PhotoMetadataDialog
import com.kladde.app.photos.PhotoThumbnail
import com.kladde.app.photos.PhotoViewerDialog
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.placement.isApproximatePlace
import com.kladde.app.placement.placeDisplayText
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.tagging.TagChooserSheet
import com.kladde.app.tagging.TagOption
import com.kladde.app.tagging.TagPill
import com.kladde.app.tagging.TagSelection
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import kotlin.math.roundToInt

internal sealed interface ComposerLaunch {
    data object Quick : ComposerLaunch

    data class OnDay(
        val day: LocalDate,
    ) : ComposerLaunch

    data class Mention(
        val personId: String,
        val handle: String,
        val nonce: Long,
    ) : ComposerLaunch

    data class Tag(
        val tag: TagOption,
        val day: LocalDate?,
        val nonce: Long,
    ) : ComposerLaunch
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AttachmentActions(
    index: Int,
    lastIndex: Int,
    enabled: Boolean,
    move: (Int) -> Unit,
    remove: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = stringResource(R.string.composer_attachment_options, index + 1)
        val color = KladdeTheme.colors.secondaryText.let { if (enabled) it else it.copy(alpha = it.alpha * .45f) }
        IconButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier.size(KladdeSpacing.minTouchTarget).semantics { contentDescription = label },
        ) {
            Canvas(Modifier.size(20.dp)) {
                for (position in -1..1) {
                    drawCircle(color, radius = 1.5.dp.toPx(), center = Offset(center.x + position * 5.dp.toPx(), center.y))
                }
            }
        }
        if (expanded && enabled) {
            DropdownMenu(expanded = true, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.composer_move_attachment_earlier)) },
                    enabled = index > 0,
                    onClick = {
                        expanded = false
                        move(-1)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.composer_move_attachment_later)) },
                    enabled = index < lastIndex,
                    onClick = {
                        expanded = false
                        move(1)
                    },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.composer_remove_attachment, index + 1)) },
                    onClick = {
                        expanded = false
                        remove()
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ComposerBar(
    controller: ComposerController,
    preferences: PortablePreferences,
    collapse: Boolean,
    availableHeight: Dp,
    launch: ComposerLaunch? = null,
    openEntry: ((String) -> Unit)? = null,
    openLibrary: ((DraftId) -> Boolean)? = null,
    openCamera: ((DraftId) -> Boolean)? = null,
    media: MediaRepository? = null,
    editing: Boolean = false,
    onRequestCurrentLocation: (suspend () -> CurrentLocationResult)? = null,
    mapTiles: MapTileSession? = null,
    onRememberLocationChange: ((Boolean) -> Unit)? = null,
    tagging: TaggingRepository? = null,
    people: List<MentionPerson> = emptyList(),
    loadAvatar: (suspend (String) -> ImageBitmap?)? = null,
    onLaunchHandled: ((ComposerLaunch) -> Unit)? = null,
    voiceNotes: VaultVoiceNotes? = null,
    voice: VoiceComposerControls? = null,
    cloudSpeech: CloudSpeechController? = null,
    onOpenSourceSettings: (() -> Unit)? = null,
    registerPristineCheck: (((() -> Boolean)?) -> Unit)? = null,
    homeCapture: Boolean = false,
) {
    val state by controller.state.collectAsState()
    val voiceDraft = state.draftId
    val captureState =
        voice
            ?.capture
            ?.state
            ?.collectAsState()
            ?.value
            ?.forDraft(voiceDraft) ?: VoiceCaptureState.Idle
    val voiceDurations by produceState(emptyMap<String, Long>(), media, voiceNotes, state.mediaIds) {
        value = if (voiceNotes != null) media?.voiceDurations(state.mediaIds).orEmpty() else emptyMap()
    }
    val photoIds = state.mediaIds.filterNot(voiceDurations::containsKey)
    DisposableEffect(voice?.capture, voiceDraft) {
        onDispose {
            if (voice != null && voiceDraft != null) {
                if (voice.discardOnExit || controller.state.value.draftId != voiceDraft) {
                    voice.capture.cancel(voiceDraft)
                } else {
                    voice.capture.interrupt(voiceDraft)
                }
            }
        }
    }
    if (state.work == ComposerWork.OPEN || state.problem == ComposerProblem.OPEN) {
        JournalShelf(Modifier.journalShelfInset(), animate = false, quiet = !editing) {
            ComposerStatus(state, controller, openEntry)
        }
        return
    }
    val editorEpoch = state.editorEpoch
    val editor =
        remember(controller, editorEpoch) {
            val payload = state.payload
            TextFieldState(payload?.body.orEmpty(), payload?.selection?.let { TextRange(it.anchor, it.focus) } ?: TextRange.Zero)
        }
    val editTracker = remember(controller, editorEpoch) { ContiguousEditRange(state.payload?.body.orEmpty()) }
    var textLayoutProvider by remember(controller, editorEpoch) { mutableStateOf<(() -> TextLayoutResult?)?>(null) }
    var dismissedPrompt by remember(controller, editorEpoch) { mutableStateOf<Pair<String, TextSpan>?>(null) }
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var focused by remember { mutableStateOf(false) }
    var expandForFocus by remember(controller) { mutableStateOf(false) }
    var returnToEditor by remember(controller, editorEpoch) { mutableStateOf(false) }
    var handledLaunch by remember { mutableStateOf<ComposerLaunch?>(null) }
    var unavailable by remember { mutableStateOf<Int?>(null) }
    var viewerIndex by remember { mutableStateOf<Int?>(null) }
    val prompts = ComposerPrompts(preferences.promptMoodOnSave, preferences.promptTagsOnSave)
    val hint =
        stringResource(
            when {
                editing -> R.string.detail_edit_text
                homeCapture -> R.string.feed_write
                else -> R.string.composer_hint
            },
        )
    val mode = state.panel
    val draftTags = state.payload?.tags.orEmpty()
    var tagLoadAttempt by remember(tagging) { mutableStateOf(0) }
    val tagOptions by key(tagLoadAttempt) {
        produceState<Result<List<TagOption>>?>(null, tagging) {
            if (tagging == null) {
                value = Result.success(emptyList())
                return@produceState
            }
            try {
                tagging.observeOptions().collect { value = Result.success(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                value = Result.failure(failure)
            }
        }
    }
    val options = tagOptions?.getOrNull()
    val pickedTags =
        remember(draftTags, options) {
            if (draftTags.isEmpty()) {
                emptyList()
            } else {
                TagSelection.stage(draftTags, options.orEmpty()).choices().filter { it.selected }
            }
        }
    val collapseEligible =
        collapse && !returnToEditor && mode == null && state.problem == null &&
            state.posted == null && state.work == null && captureState == VoiceCaptureState.Idle
    val collapsed = collapseEligible && !focused && !expandForFocus
    val morphActive = collapseEligible && !collapsed
    val sheetOwnsIme = mode != null || unavailable != null || captureState != VoiceCaptureState.Idle
    val keepFocus = returnToEditor || expandForFocus || sheetOwnsIme
    if (registerPristineCheck != null) {
        val check by rememberUpdatedState<() -> Boolean>({
            val latest = controller.state.value
            val payload = latest.payload
            editing && latest.editorEpoch == editorEpoch && payload != null &&
                editor.composition == null && editor.snapshot() == ComposerText(payload.body, payload.selection) &&
                !focused && !returnToEditor && !expandForFocus && unavailable == null && viewerIndex == null &&
                (
                    voice
                        ?.capture
                        ?.state
                        ?.value
                        ?.forDraft(latest.draftId) ?: VoiceCaptureState.Idle
                ) == VoiceCaptureState.Idle
        })
        DisposableEffect(controller, editor, registerPristineCheck) {
            registerPristineCheck { check() }
            onDispose { registerPristineCheck(null) }
        }
    }
    val reduced = KladdeTheme.reducedMotion
    val ime = rememberComposerImeState(focused, sheetOwnsIme, keepFocus, reduced) { focus.clearFocus() }
    val latestFocused by rememberUpdatedState(focused)
    val latestSheetOwnsIme by rememberUpdatedState(sheetOwnsIme)
    val latestKeepFocus by rememberUpdatedState(keepFocus)
    val chromeProgress =
        remember(ime) {
            { ime.resolveProgress(latestFocused, latestSheetOwnsIme, latestKeepFocus) }
        }
    val chromeRevealed by remember(ime) { derivedStateOf { chromeProgress() > .001f } }
    val chromeInteractive by remember(ime) { derivedStateOf { chromeProgress() >= .5f } }
    val promptLabel = if (state.hasDraft) stringResource(R.string.composer_resume) else hint
    val promptArt: (@Composable () -> Unit)? =
        if (homeCapture && state.hasDraft) {
            { KladdePlushArt(KladdePlush.Nub, Modifier.size(28.dp)) }
        } else {
            null
        }
    val voiceNotice = voice?.notice?.takeIf { captureState == VoiceCaptureState.Idle }
    val clock = rememberFeedClock(preferences.use24HourClockOverride)

    val currentBody = editor.text.toString()
    val payloadBody = state.payload?.body.orEmpty()
    val bodySynced = editor.composition == null && currentBody == payloadBody
    val linkedMentions =
        if (bodySynced) {
            state.payload
                ?.mentions
                ?.map { it.span }
                .orEmpty()
        } else {
            emptyList()
        }
    val linkedTags =
        if (bodySynced) {
            state.payload
                ?.tags
                ?.flatMap { it.spans }
                .orEmpty()
        } else {
            emptyList()
        }
    val currentSelection =
        remember(currentBody, editor.selection) {
            ComposerText.at(currentBody, editor.selection.start, editor.selection.end).selection
        }
    val links = remember(linkedMentions, linkedTags) { linkedMentions + linkedTags }
    val suggestMentions = bodySynced && !collapsed && mode == null && unavailable == null && state.editable
    val activeMention =
        remember(suggestMentions, currentBody, currentSelection, links, people) {
            if (suggestMentions) {
                findActiveMentionPrompt(currentBody, currentSelection, links, people, JournalRules::normalizeKey)
            } else {
                null
            }
        }
    // Build on the worker only after the first eligible edit. Keep the index local to this composer.
    val nameIndex = remember(controller, people) { lazy { MentionNameIndex(people, JournalRules::normalizeKey) } }
    var nameMentions by remember(suggestMentions, currentBody, links, people) {
        mutableStateOf(emptyList<MentionPrompt>())
    }
    LaunchedEffect(suggestMentions, currentBody, links, people) {
        if (!suggestMentions || currentBody.isBlank() || people.isEmpty()) return@LaunchedEffect
        delay(60)
        nameMentions =
            withContext(Dispatchers.Default) {
                nameIndex.value.find(currentBody, links) { ensureActive() }
            }
    }
    val candidatePrompt = activeMention ?: activeNamePrompt(MentionPrompts(names = nameMentions), currentSelection)
    val isNamePrompt = activeMention == null && candidatePrompt != null
    LaunchedEffect(currentBody, currentSelection, candidatePrompt) {
        val dismissed = dismissedPrompt ?: return@LaunchedEffect
        val outside =
            currentSelection.anchor != currentSelection.focus ||
                currentSelection.focus !in dismissed.second.start..dismissed.second.end
        if (dismissed.first != currentBody || outside) dismissedPrompt = null
    }
    val visiblePrompt =
        candidatePrompt?.takeIf {
            !collapsed && mode == null && unavailable == null && state.editable && editorInteractive(morphActive, chromeInteractive) &&
                dismissedPrompt != (currentBody to it.span)
        }

    val inputTracker =
        remember(editTracker) {
            InputTransformation {
                val before = originalText.toString()
                val after = asCharSequence().toString()
                if (changes.changeCount == 1) {
                    val orig = changes.getOriginalRange(0)
                    val next = changes.getRange(0)
                    editTracker.record(before, after, orig.min, orig.max, next.max - next.min, singleChange = true)
                } else if (changes.changeCount > 1) {
                    editTracker.record(before, after, 0, 0, 0, singleChange = false)
                }
            }
        }

    fun commitEditor(replaced: TextSpan? = null) {
        if (editor.composition != null) editor.edit { }
        val snapshot = editor.snapshot()
        val exact =
            replaced ?: editTracker.replacedSpanFor(
                controller.state.value.payload
                    ?.body
                    .orEmpty(),
                snapshot.body,
            )
        controller.edit(snapshot, editorEpoch, exact)
        editTracker.reset(snapshot.body)
    }

    fun applyMention(
        prompt: MentionPrompt,
        choice: MentionChoice,
    ) {
        if (editor.composition != null || editor.snapshot() != ComposerText(currentBody, currentSelection)) return
        val applied = controller.selectMention(prompt, choice, editorEpoch) ?: return
        editor.edit {
            replace(prompt.span.start, prompt.span.end, "@${choice.handle}")
            selection = TextRange(applied.selection.anchor, applied.selection.focus)
        }
        editTracker.reset(applied.body)
        dismissedPrompt = null
        expandForFocus = true
    }

    fun insertToken(token: String) {
        val start = editor.selection.min
        val end = editor.selection.max
        editor.edit {
            replace(start, end, token)
            selection = TextRange(start + token.length)
        }
        commitEditor(replaced = TextSpan(start, end))
    }

    fun leaveEditorForAction() {
        returnToEditor = returnToEditor || focused || expandForFocus
        commitEditor()
        keyboard?.hide()
    }

    fun show(panel: ComposerPanel) {
        leaveEditorForAction()
        controller.show(panel)
    }

    fun openMood() {
        leaveEditorForAction()
        controller.openMood()
    }

    fun save(bypass: Boolean) {
        leaveEditorForAction()
        controller.save(prompts, bypass)
    }

    LaunchedEffect(editor) {
        snapshotFlow { if (editor.composition == null) editor.snapshot() else null }
            .collect { snapshot ->
                if (snapshot != null) {
                    val exact =
                        editTracker.replacedSpanFor(
                            controller.state.value.payload
                                ?.body
                                .orEmpty(),
                            snapshot.body,
                        )
                    controller.edit(snapshot, editorEpoch, exact)
                    editTracker.reset(snapshot.body)
                }
            }
    }
    LaunchedEffect(launch, state.editable) {
        if (launch == handledLaunch || !state.editable) return@LaunchedEffect
        handledLaunch = launch
        when (launch) {
            ComposerLaunch.Quick -> {
                if (controller.state.value.panel == null) expandForFocus = true
            }

            is ComposerLaunch.OnDay -> {
                commitEditor()
                controller.requestDay(launch.day)
                if (controller.state.value.panel == null) expandForFocus = true
                onLaunchHandled?.invoke(launch)
            }

            is ComposerLaunch.Mention -> {
                commitEditor()
                controller.prefillMention(launch.personId, launch.handle)
                if (controller.state.value.panel == null) expandForFocus = true
                onLaunchHandled?.invoke(launch)
            }

            is ComposerLaunch.Tag -> {
                commitEditor()
                controller.prefillTag(launch.tag, launch.day)
                if (controller.state.value.panel == null) expandForFocus = true
                onLaunchHandled?.invoke(launch)
            }

            null -> {
                Unit
            }
        }
    }
    LaunchedEffect(returnToEditor, mode, unavailable, state.editable) {
        if (returnToEditor && mode == null && unavailable == null && state.editable) {
            if (state.posted == null) expandForFocus = true
            returnToEditor = false
        }
    }
    LaunchedEffect(expandForFocus, collapsed, mode, unavailable, state.editable) {
        if (expandForFocus && !collapsed && mode == null && unavailable == null && state.editable) {
            requester.requestFocus()
            keyboard?.show()
            expandForFocus = false
        }
    }
    val clearFocusOnBack by remember(ime) {
        derivedStateOf { latestFocused && !ime.isSoftImeActive() && !ime.isClosing && !latestSheetOwnsIme }
    }
    BackHandler(enabled = clearFocusOnBack) {
        commitEditor()
        focus.clearFocus()
    }
    val haptics = LocalHapticFeedback.current
    val accessibility = LocalAccessibilityManager.current
    LaunchedEffect(state.posted) {
        val posted = state.posted ?: return@LaunchedEffect
        focus.clearFocus()
        if (preferences.hapticsEnabled) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        if (posted.localDay == LocalDate.now().toString()) {
            val timeout =
                if (openEntry != null) {
                    accessibility?.calculateRecommendedTimeoutMillis(
                        originalTimeoutMillis = 5_000,
                        containsText = true,
                        containsControls = true,
                    ) ?: 5_000L
                } else {
                    2_800L
                }
            delay(timeout)
            controller.clearReceipt()
        }
    }

    JournalShelf(
        Modifier.journalShelfInset(),
        animate = !ime.isImeMoving && !morphActive,
        focusedGlowProvider = { if (collapsed || reduced) 0f else chromeProgress() },
        mood = state.payload?.mood,
        quiet = !editing,
    ) {
        if (collapsed) {
            Column {
                JournalWritePrompt(
                    label = promptLabel,
                    onClick = { expandForFocus = true },
                    leading = promptArt,
                    trailing =
                        if (homeCapture && voice != null) {
                            {
                                ComposerTool(DesignIcon.Voice, R.string.capture_record_voice, state.editable) {
                                    leaveEditorForAction()
                                    voice.start()
                                }
                            }
                        } else {
                            null
                        },
                )
                if (homeCapture && voiceNotice != null) {
                    Text(
                        stringResource(voiceNotice),
                        modifier =
                            Modifier
                                .padding(start = 14.dp, end = 14.dp, bottom = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        style = KladdeTheme.typography.secondary,
                        color = KladdeTheme.colors.secondaryText,
                    )
                }
            }
        } else {
            val editorInteractive = !morphActive || chromeInteractive
            ComposerMorphLayout(
                morphActive = morphActive,
                progress = chromeProgress,
                isClosing = { ime.isClosing },
                editor = {
                    Column(
                        Modifier
                            .heightIn(max = availableHeight)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                            .then(
                                if (!morphActive) {
                                    Modifier
                                } else {
                                    Modifier.graphicsLayer {
                                        alpha = ((chromeProgress() - .18f) / .62f).coerceIn(0f, 1f)
                                    }
                                },
                            ).then(if (editorInteractive) Modifier else Modifier.clearAndSetSemantics {}),
                    ) {
                        val moment = state.payload?.moment ?: composerMoment(state.day)
                        val backdated = moment.localDay != clock.today.toString()
                        val explicitMoment = backdated || state.payload?.manualTime == true
                        if (explicitMoment || (editing && chromeRevealed)) {
                            Box(
                                Modifier
                                    .then(
                                        if (explicitMoment || morphActive) {
                                            Modifier
                                        } else {
                                            Modifier
                                                .clipToBounds()
                                                .layout { measurable, constraints ->
                                                    val child = measurable.measure(constraints.copy(minHeight = 0))
                                                    val height = (child.height * chromeProgress()).roundToInt()
                                                    layout(child.width, height) { child.placeRelative(0, height - child.height) }
                                                }
                                        },
                                    ).then(if (explicitMoment || chromeInteractive) Modifier else Modifier.clearAndSetSemantics {}),
                            ) {
                                val momentLabel =
                                    stringResource(
                                        R.string.composer_moment,
                                        clock.date(moment.localDay),
                                        clock.time(moment.minute),
                                    )
                                val momentDescription = stringResource(R.string.placement_open_date_time, momentLabel)
                                val displayMoment =
                                    if (!backdated && !editing && state.payload?.manualTime != true) {
                                        stringResource(
                                            R.string.composer_moment,
                                            stringResource(R.string.label_today),
                                            clock.time(moment.minute),
                                        )
                                    } else {
                                        momentLabel
                                    }
                                ComposerMomentPill(
                                    displayMoment,
                                    modifier = Modifier.semantics { contentDescription = momentDescription },
                                    quiet = !editing,
                                    onClick = if (state.editable) ({ show(ComposerPanel.DateTime) }) else null,
                                )
                            }
                        }
                        val dotColor = KladdeTheme.colors.accentInk
                        val linkedTint = KladdeTheme.colors.accent.copy(alpha = if (KladdeTheme.colors.isDark) 0.24f else 0.12f)
                        val boundedRestingDraft =
                            homeCapture && !editing && !collapse && state.hasDraft &&
                                currentBody.isNotBlank() && !explicitMoment && state.mediaIds.isEmpty() &&
                                state.problem == null && (state.work == null || state.work == ComposerWork.SAVE) &&
                                state.photoMetadata == null &&
                                state.photoImportRejections.isEmpty() && voiceNotice == null &&
                                captureState == VoiceCaptureState.Idle && visiblePrompt == null
                        val fieldHeight =
                            if (boundedRestingDraft) {
                                Modifier.homeDraftViewport(availableHeight, chromeProgress) {
                                    if (!latestSheetOwnsIme && (latestFocused || ime.imeOwned)) ime.effectiveImePx() else 0
                                }
                            } else {
                                Modifier.heightIn(min = 48.dp, max = (availableHeight / 2).coerceAtLeast(48.dp))
                            }
                        BasicTextField(
                            state = editor,
                            enabled = state.editable,
                            inputTransformation = inputTracker,
                            onTextLayout = { getResult -> textLayoutProvider = getResult },
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .then(fieldHeight)
                                    .focusRequester(requester)
                                    .onFocusChanged {
                                        if (!editing && it.isFocused && !focused && state.posted != null) {
                                            controller.clearReceipt()
                                        }
                                        focused = it.isFocused
                                    }.semantics { contentDescription = hint },
                            textStyle = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText),
                            cursorBrush = SolidColor(KladdeTheme.colors.accent),
                            keyboardOptions =
                                KeyboardOptions(
                                    capitalization = KeyboardCapitalization.Sentences,
                                    autoCorrectEnabled = true,
                                ),
                            lineLimits = TextFieldLineLimits.MultiLine(),
                            decorator = { field ->
                                Box(Modifier.padding(horizontal = 8.dp, vertical = 10.dp)) {
                                    if (editor.text.isEmpty()) {
                                        Text(
                                            hint,
                                            style = KladdeTheme.typography.body,
                                            color = KladdeTheme.colors.secondaryText,
                                        )
                                    }
                                    Box(
                                        Modifier.mentionDecorations(
                                            layoutProvider = { textLayoutProvider?.invoke() },
                                            body = currentBody,
                                            dottedSpans = nameMentions.map { it.span },
                                            dotColor = dotColor,
                                            linkedSpans = linkedMentions,
                                            linkedTint = linkedTint,
                                        ),
                                    ) {
                                        field()
                                    }
                                }
                            },
                        )
                        visiblePrompt?.let { prompt ->
                            val matchedText =
                                currentBody.substring(
                                    prompt.span.start.coerceIn(0, currentBody.length),
                                    prompt.span.end.coerceIn(0, currentBody.length),
                                )
                            MentionSuggestionCard(
                                prompt = prompt,
                                matchedText = matchedText,
                                isNamePrompt = isNamePrompt,
                                enabled = state.editable && editorInteractive,
                                loadAvatar = loadAvatar,
                                onSelect = { choice -> applyMention(prompt, choice) },
                                onDismiss = { dismissedPrompt = currentBody to prompt.span },
                            )
                        }
                        if (
                            photoIds.isNotEmpty() || state.payload?.mood != null ||
                            state.payload?.place != null || pickedTags.isNotEmpty()
                        ) {
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                state.payload?.mood?.let { mood ->
                                    MetadataPill(
                                        stringResource(moodLabelRes(mood)),
                                        onClick = ::openMood,
                                        leading = { MoodFaceReactive(mood, size = 16.dp, announce = false) },
                                    )
                                }
                                state.payload?.place?.let { place ->
                                    placeDisplayText(place)?.let { raw ->
                                        val label =
                                            if (isApproximatePlace(place)) {
                                                stringResource(R.string.placement_location_with_approximate, raw)
                                            } else {
                                                raw
                                            }
                                        val description = stringResource(R.string.placement_open_place, label)
                                        MetadataPill(
                                            label,
                                            modifier = Modifier.semantics { contentDescription = description },
                                            onClick =
                                                if (state.editable && editorInteractive) {
                                                    { show(ComposerPanel.Place) }
                                                } else {
                                                    null
                                                },
                                        )
                                    }
                                }
                                for (tag in pickedTags) TagPill(tag.name, tag.emoji) { show(ComposerPanel.Tags()) }
                                photoIds.forEachIndexed { photoIndex, id ->
                                    val index = state.mediaIds.indexOf(id)
                                    key(id) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            val draftId = state.draftId
                                            if (media != null && draftId != null) {
                                                PhotoThumbnail(
                                                    media = media,
                                                    mediaId = id,
                                                    description = stringResource(R.string.photo_open_preview, photoIndex + 1),
                                                    size = 48.dp,
                                                    draftId = draftId.value,
                                                    onClick = {
                                                        if (state.editable && editorInteractive) {
                                                            leaveEditorForAction()
                                                            viewerIndex = photoIndex
                                                        }
                                                    },
                                                )
                                            }
                                            AttachmentActions(
                                                index = index,
                                                lastIndex = state.mediaIds.lastIndex,
                                                enabled = state.editable && editorInteractive,
                                                move = { delta ->
                                                    commitEditor()
                                                    controller.moveMedia(id, delta)
                                                },
                                                remove = {
                                                    commitEditor()
                                                    controller.removeMedia(id)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (voiceNotes != null) {
                            var clipIndex = 0
                            state.mediaIds.forEach { id ->
                                voiceDurations[id]?.let { duration ->
                                    val clipNumber = ++clipIndex
                                    key(id) {
                                        VoicePlayback(
                                            id,
                                            duration,
                                            open = { voiceNotes.open(id) },
                                            presentation = voiceNotes,
                                            remove =
                                                if (state.editable && editorInteractive) {
                                                    {
                                                        commitEditor()
                                                        controller.removeMedia(id)
                                                    }
                                                } else {
                                                    null
                                                },
                                        )
                                        if (cloudSpeech != null) {
                                            VoiceTranscriptPanel(
                                                mediaId = id,
                                                clipNumber = clipNumber,
                                                durationMs = duration,
                                                controller = cloudSpeech,
                                                enabled = state.editable && editorInteractive,
                                                onOpenSourceSettings = onOpenSourceSettings,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        voiceNotice?.let { Text(stringResource(it)) }
                        val colors = KladdeTheme.colors
                        val solid = KladdeTheme.preferSolidPanels
                        val capsuleBg =
                            if (solid) {
                                colors.chipBackground
                            } else {
                                colors.chipBackground.copy(alpha = if (colors.isDark) .62f else .72f)
                            }
                        val capsuleBorder =
                            if (solid) {
                                Modifier
                            } else {
                                Modifier.border(.85.dp, colors.controlOutline.copy(alpha = .62f), CircleShape)
                            }
                        val capsule =
                            if (!editing) {
                                Modifier
                            } else {
                                Modifier
                                    .clip(CircleShape)
                                    .background(capsuleBg)
                                    .then(capsuleBorder)
                            }
                        val inlineReceipt =
                            !editing && state.posted != null && state.problem == null && state.work == null &&
                                captureState == VoiceCaptureState.Idle
                        val inlineSaving =
                            homeCapture && !editing && state.work == ComposerWork.SAVE &&
                                captureState == VoiceCaptureState.Idle
                        val voiceAction: @Composable () -> Unit = {
                            ComposerTool(DesignIcon.Voice, R.string.composer_voice, state.editable && editorInteractive) {
                                leaveEditorForAction()
                                if (voice == null) unavailable = R.string.composer_voice else voice.start()
                            }
                        }
                        if (voice != null && voiceDraft != null && captureState != VoiceCaptureState.Idle) {
                            VoiceCapturePanel(
                                captureState,
                                voice.capture,
                                voiceDraft,
                                voice.start,
                                attach = {
                                    commitEditor()
                                    controller.addVoice(voice.capture::attach)
                                },
                                enabled = state.editable,
                            )
                        } else {
                            ComposerToolbarLayout(
                                horizontalGap = if (editing) 6.dp else 0.dp,
                                verticalGap = 4.dp,
                                progress = if (morphActive) ({ 1f }) else chromeProgress,
                                left = {
                                    Row(capsule.then(if (editing) Modifier.padding(horizontal = 2.dp) else Modifier)) {
                                        ComposerTool(
                                            DesignIcon.Add,
                                            R.string.composer_add,
                                            state.editable && editorInteractive,
                                        ) { show(ComposerPanel.Add) }
                                        if (editing) {
                                            ComposerTool(
                                                DesignIcon.Mood,
                                                R.string.composer_mood,
                                                state.editable && editorInteractive,
                                                onClick = ::openMood,
                                            )
                                            ComposerTool(
                                                DesignIcon.Tag,
                                                R.string.composer_tags,
                                                state.editable && editorInteractive,
                                            ) { show(ComposerPanel.Tags()) }
                                        } else {
                                            voiceAction()
                                        }
                                    }
                                },
                                shortcuts =
                                    if (preferences.composerShortcutsEnabled && chromeRevealed && !inlineReceipt) {
                                        {
                                            Row(
                                                capsule
                                                    .graphicsLayer { alpha = chromeProgress() }
                                                    .then(if (chromeInteractive) Modifier else Modifier.clearAndSetSemantics {}),
                                            ) {
                                                val shortcuts =
                                                    listOf("@" to R.string.composer_mention, "#" to R.string.composer_hashtag)
                                                for ((token, label) in shortcuts) {
                                                    val description = stringResource(label)
                                                    TextButton(
                                                        enabled = state.editable && chromeInteractive,
                                                        modifier = Modifier.size(48.dp).semantics { contentDescription = description },
                                                        colors =
                                                            ButtonDefaults.textButtonColors(
                                                                contentColor = KladdeTheme.colors.secondaryText,
                                                            ),
                                                        onClick = { insertToken(token) },
                                                    ) { Text(token, style = KladdeTheme.typography.monoMeta) }
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                right = {
                                    if (inlineReceipt) {
                                        val posted = requireNotNull(state.posted)
                                        key(posted.entryId) {
                                            ComposerInlineReceipt(
                                                onView =
                                                    openEntry?.let { open ->
                                                        {
                                                            controller.clearReceipt()
                                                            open(posted.entryId)
                                                        }
                                                    },
                                            )
                                        }
                                    } else {
                                        Row {
                                            if (editing) voiceAction()
                                            val saveEnabled =
                                                state.editable && editorInteractive && (editor.text.isNotBlank() || state.canSave)
                                            if (editing) {
                                                TextButton(onClick = { save(bypass = false) }, enabled = saveEnabled) {
                                                    Text(stringResource(R.string.detail_save_changes))
                                                }
                                            } else {
                                                ComposerSaveButton(
                                                    enabled = saveEnabled,
                                                    saving = inlineSaving,
                                                    onLongClick = { save(bypass = true) },
                                                    onClick = { save(bypass = false) },
                                                )
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        if (editing && state.editable && !state.canSave && editor.text.isBlank()) {
                            Text(
                                stringResource(R.string.composer_empty_edit),
                                modifier =
                                    Modifier
                                        .padding(horizontal = 8.dp, vertical = 6.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite },
                                style = KladdeTheme.typography.secondary,
                                color = KladdeTheme.colors.secondaryText,
                            )
                        }
                        ComposerStatus(state, controller, openEntry, inlineReceipt = inlineReceipt, inlineSaving = inlineSaving)
                    }
                },
                prompt =
                    if (morphActive) {
                        { JournalWritePrompt(promptLabel, onClick = { expandForFocus = true }, leading = promptArt) }
                    } else {
                        null
                    },
            )
        }
    }

    if (mode is ComposerPanel.Tags && unavailable == null) {
        key(mode) {
            val baseline = remember { draftTags }
            val initial = if (options == null) null else remember { TagSelection.stage(baseline, options) }
            var applyFailed by remember { mutableStateOf(false) }
            val error =
                when {
                    applyFailed -> R.string.tag_changed
                    tagOptions?.isFailure == true -> R.string.tag_load_error
                    else -> null
                }
            TagChooserSheet(
                initial = initial,
                onDone = { applyFailed = !controller.applyTags(mode, baseline, it.tags) },
                onCancel = { controller.show(null) },
                onSkip =
                    if (mode.saving) {
                        { controller.applyTags(mode, baseline, null) }
                    } else {
                        null
                    },
                error = error,
                onRetry =
                    if (error == R.string.tag_load_error) {
                        { tagLoadAttempt++ }
                    } else {
                        null
                    },
            )
        }
    }

    if (mode != null || unavailable != null) {
        ComposerDialogs(
            panel = mode,
            unavailable = unavailable,
            controller = controller,
            hasDraft = state.hasDraft,
            canSave = state.canSave && !editing,
            chooseDateInAdd = !editing,
            moment = state.payload?.moment ?: composerMoment(state.day),
            place = state.payload?.place,
            use24Hours = preferences.use24HourClockOverride,
            rememberLocationOnPost = preferences.rememberLocationOnPost,
            placeNotice = state.placeNotice,
            onOpenDateTime = { show(ComposerPanel.DateTime) },
            onOpenPlace = { show(ComposerPanel.Place) },
            onOpenMood = if (editing) null else ::openMood,
            onOpenTags =
                if (editing) {
                    null
                } else {
                    { show(ComposerPanel.Tags()) }
                },
            onApplyMoment = controller::applyManualMoment,
            onApplyPlace = controller::applyManualPlace,
            onRememberLocationChange = onRememberLocationChange,
            onRequestCurrentLocation = onRequestCurrentLocation,
            mapTiles = mapTiles,
            onClose = {
                unavailable = null
                controller.show(null)
            },
            onResumeDraft = {
                controller.show(null)
                expandForFocus = true
            },
            onSaveNow = { save(bypass = true) },
            onDiscard = controller::discard,
            onAskDiscard = { controller.show(ComposerPanel.Discard) },
            onLibrary = openLibrary?.let { launchPhoto -> { controller.preparePicker(launchPhoto) } },
            onCamera = openCamera?.let { launchCamera -> { controller.preparePicker(launchCamera) } },
            onUnsupported = { label ->
                controller.show(null)
                unavailable = label
            },
            onMention = {
                controller.show(null)
                insertToken("@")
                expandForFocus = true
            },
        )
    }

    val activeViewerIndex = viewerIndex
    if (media != null && activeViewerIndex != null && activeViewerIndex in photoIds.indices) {
        PhotoViewerDialog(
            media = media,
            mediaIds = photoIds,
            initialIndex = activeViewerIndex,
            onClose = { viewerIndex = null },
        )
    }

    val metadataSuggestion = state.photoMetadata
    if (metadataSuggestion != null && state.work == null) {
        PhotoMetadataDialog(
            suggestion = metadataSuggestion,
            use24Hours = preferences.use24HourClockOverride,
            onUseMoment = controller::applyPhotoMoment,
            onDismissMoment = controller::dismissPhotoMoment,
            onUsePlace = controller::applyPhotoPlace,
            onDismissPlace = controller::dismissPhotoPlace,
            onDismissAll = controller::dismissPhotoMetadata,
        )
    }
}

private fun editorInteractive(
    morphActive: Boolean,
    chromeInteractive: Boolean,
): Boolean = !morphActive || chromeInteractive

private fun TextFieldState.snapshot() = ComposerText.at(text.toString(), selection.start, selection.end)

@Composable
private fun ComposerTool(
    icon: DesignIcon,
    label: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val foreground = if (enabled) colors.secondaryText else colors.tertiaryText
    val name = stringResource(label)
    val source = remember { MutableInteractionSource() }
    Box(
        Modifier
            .size(KladdeSpacing.minTouchTarget)
            .clip(CircleShape)
            .combinedClickable(
                interactionSource = source,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.pressScale(source), contentAlignment = Alignment.Center) {
            DesignGlyph(icon, color = foreground)
        }
    }
}

@Composable
private fun ComposerSaveButton(
    enabled: Boolean,
    saving: Boolean,
    onLongClick: () -> Unit,
    onClick: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val source = remember { MutableInteractionSource() }
    val name = stringResource(if (saving) R.string.composer_saving else R.string.composer_save)
    Box(
        Modifier
            .sizeIn(minWidth = KladdeSpacing.minTouchTarget, minHeight = KladdeSpacing.minTouchTarget)
            .clip(CircleShape)
            .combinedClickable(
                interactionSource = source,
                enabled = enabled,
                role = Role.Button,
                onLongClickLabel = stringResource(R.string.composer_save_now),
                onLongClick = onLongClick,
                onClick = onClick,
            ).semantics {
                contentDescription = name
                if (saving) liveRegion = LiveRegionMode.Polite
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .pressScale(source)
                .background(if (enabled) colors.accent else colors.chipBackground, CircleShape)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                stringResource(R.string.action_save),
                modifier = if (saving) Modifier.graphicsLayer { alpha = 0f }.clearAndSetSemantics {} else Modifier,
                style = KladdeTheme.typography.rowTitle,
                color = if (enabled) colors.canvas else colors.secondaryText,
            )
            if (saving) {
                // The localized label still owns measurement; the progress state cannot move the rail.
                Box(Modifier.matchParentSize().clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = colors.accentInk, strokeWidth = 2.dp)
                }
            }
        }
    }
}

@Composable
private fun ComposerStatus(
    state: ComposerState,
    controller: ComposerController,
    openEntry: ((String) -> Unit)?,
    inlineReceipt: Boolean = false,
    inlineSaving: Boolean = false,
) {
    if (state.work == null && state.photoImportRejections.isNotEmpty() &&
        (state.problem == ComposerProblem.PARTIAL_MEDIA || state.problem == ComposerProblem.MEDIA)
    ) {
        PhotoImportFeedback(
            rejected = state.photoImportRejections,
            someAttached = state.problem == ComposerProblem.PARTIAL_MEDIA,
            onDismiss = controller::retry,
        )
        return
    }
    val status =
        when (state.work) {
            ComposerWork.OPEN -> {
                R.string.composer_loading
            }

            ComposerWork.SAVE -> {
                if (inlineSaving) null else R.string.composer_saving
            }

            ComposerWork.PICKER -> {
                R.string.composer_opening_library
            }

            ComposerWork.DISCARD -> {
                R.string.composer_working
            }

            null -> {
                when (state.problem) {
                    ComposerProblem.OPEN -> R.string.composer_open_error
                    ComposerProblem.DRAFT -> R.string.composer_draft_error
                    ComposerProblem.SAVE -> R.string.composer_save_error
                    ComposerProblem.DISCARD -> R.string.composer_discard_error
                    ComposerProblem.MEDIA -> R.string.composer_attachment_error
                    ComposerProblem.PARTIAL_MEDIA -> R.string.photo_import_partial
                    ComposerProblem.PICKER -> R.string.composer_picker_error
                    null -> if (state.posted == null || inlineReceipt) null else R.string.composer_saved
                }
            }
        } ?: return
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.work != null) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (state.problem != null) {
            val retryable = state.problem in RETRYABLE_COMPOSER_PROBLEMS
            TextButton(onClick = controller::retry) {
                Text(stringResource(if (retryable) R.string.feed_retry else R.string.composer_dismiss))
            }
        }
        if (openEntry != null) {
            state.posted?.let {
                TextButton(onClick = {
                    controller.clearReceipt()
                    openEntry(it.entryId)
                }) {
                    Text(stringResource(R.string.composer_view_entry))
                }
            }
        }
    }
}

private val RETRYABLE_COMPOSER_PROBLEMS =
    setOf(
        ComposerProblem.OPEN,
        ComposerProblem.DRAFT,
        ComposerProblem.SAVE,
    )
