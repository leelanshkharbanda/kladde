package com.kladde.app.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kladde.app.R
import com.kladde.app.audio.VaultVoiceNotes
import com.kladde.app.audio.VoiceComposerControls
import com.kladde.app.cloudspeech.CloudSpeechController
import com.kladde.app.composer.ComposerBar
import com.kladde.app.composer.ComposerController
import com.kladde.app.composer.ComposerPanel
import com.kladde.app.composer.ComposerProblem
import com.kladde.app.composer.ComposerWork
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.feed.rememberFeedClock
import com.kladde.app.maps.MapTileSession
import com.kladde.app.media.MediaRepository
import com.kladde.app.mentions.MentionPerson
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.placement.DateTimePickerDialog
import com.kladde.app.placement.isApproximatePlace
import com.kladde.app.placement.placeDisplayText
import com.kladde.app.settings.PortablePreferences
import com.kladde.app.tagging.TaggingRepository
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EntryEditScreen(
    entryId: String,
    controller: ComposerController,
    entries: EntriesRepository,
    preferences: PortablePreferences,
    onClose: () -> Unit,
    onSaved: (String) -> Unit,
    openLibrary: ((DraftId) -> Boolean)? = null,
    openCamera: ((DraftId) -> Boolean)? = null,
    media: MediaRepository? = null,
    voiceNotes: VaultVoiceNotes? = null,
    voice: VoiceComposerControls? = null,
    cloudSpeech: CloudSpeechController? = null,
    onOpenSourceSettings: (() -> Unit)? = null,
    onRequestCurrentLocation: (suspend () -> CurrentLocationResult)? = null,
    mapTiles: MapTileSession? = null,
    onRememberLocationChange: ((Boolean) -> Unit)? = null,
    tagging: TaggingRepository? = null,
    people: List<MentionPerson> = emptyList(),
    loadAvatar: (suspend (String) -> ImageBitmap?)? = null,
): Unit =
    key(entryId, controller) {
        val state by controller.state.collectAsStateWithLifecycle()
        val matching = controller.editEntryId == entryId
        val unavailable = !matching || state.editUnavailable
        val offer = state.editConflict?.takeIf { matching && it.result.entryId == entryId }
        var reviewedEntryId by remember { mutableStateOf<String?>(null) }
        var choosingDate by remember { mutableStateOf(false) }
        var pristineCheck by remember { mutableStateOf<(() -> Boolean)?>(null) }
        val registerPristineCheck = remember { { check: (() -> Boolean)? -> pristineCheck = check } }
        val keyboard = LocalSoftwareKeyboardController.current
        val latestClose by rememberUpdatedState(onClose)
        val latestSaved by rememberUpdatedState(onSaved)
        val canClose = state.work == null || state.work == ComposerWork.OPEN || unavailable
        val close = {
            if (canClose) {
                val editorPristine = !choosingDate && reviewedEntryId == null && pristineCheck?.invoke() == true
                keyboard?.hide()
                if (unavailable || state.work == ComposerWork.OPEN || state.problem == ComposerProblem.OPEN) {
                    onClose()
                } else {
                    controller.cancelEdit(editorPristine)
                }
            }
        }
        BackHandler(onBack = close)
        LaunchedEffect(state.posted, state.editDiscarded, matching) {
            if (!matching) return@LaunchedEffect
            val saved = state.posted
            if (saved != null) {
                controller.clearReceipt()
                latestSaved(saved.entryId)
            } else if (state.editDiscarded != null) {
                latestClose()
            }
        }

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(KladdeTheme.colors.canvas)
                .notebookDotGrid()
                .safeDrawingPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val availableHeight = maxHeight
            Column(
                Modifier
                    .widthIn(max = KladdeSpacing.maxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KladdeSecondaryButton(
                    stringResource(if (unavailable) R.string.action_back else R.string.action_cancel),
                    close,
                    enabled = canClose,
                )
                DetailHeading(stringResource(R.string.detail_edit))
                if (unavailable) {
                    Text(stringResource(R.string.detail_unavailable))
                } else if (state.posted == null && state.editDiscarded == null) {
                    offer?.let {
                        EntryEditConflictActions(
                            it.result,
                            it.stamp,
                            canReview = state.editable,
                            canSaveAsNew = state.canSave,
                            onReview = { reviewedEntryId = it },
                            onSaveAsNew = { shown ->
                                if (shown == it.stamp) controller.saveEditAsNew(it)
                            },
                        )
                    }
                    state.payload?.let { payload ->
                        val clock = rememberFeedClock(preferences.use24HourClockOverride)
                        val moment = payload.moment
                        val display = stringResource(R.string.composer_moment, clock.date(moment.localDay), clock.time(moment.minute))
                        val placeSummary =
                            payload.place?.let { place ->
                                placeDisplayText(place)?.let { text ->
                                    if (isApproximatePlace(place)) {
                                        stringResource(R.string.placement_location_with_approximate, text)
                                    } else {
                                        text
                                    }
                                }
                            }
                        val metadataStyle = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText)
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    keyboard?.hide()
                                    choosingDate = true
                                },
                                enabled = state.editable,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(stringResource(R.string.detail_change_date, display), style = metadataStyle)
                            }
                            TextButton(
                                onClick = {
                                    keyboard?.hide()
                                    controller.show(ComposerPanel.Place)
                                },
                                enabled = state.editable,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    if (placeSummary != null) {
                                        stringResource(R.string.placement_change_location, placeSummary)
                                    } else {
                                        stringResource(R.string.placement_add_location)
                                    },
                                    style = metadataStyle,
                                )
                            }
                        }
                    }
                    ComposerBar(
                        controller,
                        preferences,
                        collapse = false,
                        availableHeight = availableHeight,
                        openLibrary = openLibrary,
                        openCamera = openCamera,
                        media = media,
                        editing = true,
                        voiceNotes = voiceNotes,
                        voice = voice,
                        cloudSpeech = cloudSpeech,
                        onOpenSourceSettings = onOpenSourceSettings,
                        onRequestCurrentLocation = onRequestCurrentLocation,
                        mapTiles = mapTiles,
                        onRememberLocationChange = onRememberLocationChange,
                        tagging = tagging,
                        people = people,
                        loadAvatar = loadAvatar,
                        registerPristineCheck = registerPristineCheck,
                    )
                }
            }
        }

        if (choosingDate && !unavailable) {
            state.payload?.moment?.let { current ->
                DateTimePickerDialog(
                    moment = current,
                    use24Hours = preferences.use24HourClockOverride,
                    onCancel = { choosingDate = false },
                    onApply = { edited ->
                        controller.applyManualMoment(edited)
                        choosingDate = false
                    },
                )
            }
        }
        if (reviewedEntryId == entryId && !unavailable && state.posted == null && state.editDiscarded == null) {
            state.payload?.let { draft ->
                SavedEditComparison(entries, entryId, draft.body) { reviewedEntryId = null }
            }
        }
    }

private sealed interface SavedVersion {
    data object Loading : SavedVersion

    data object Failed : SavedVersion

    data class Result(
        val body: String?,
    ) : SavedVersion
}

@Composable
private fun SavedEditComparison(
    entries: EntriesRepository,
    entryId: String,
    draft: String,
    onClose: () -> Unit,
) {
    val saved by produceState<SavedVersion>(SavedVersion.Loading, entries, entryId) {
        try {
            entries.observeEntry(entryId).collect { value = SavedVersion.Result(it?.body) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            value = SavedVersion.Failed
        }
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.detail_review_changes)) },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.detail_saved_version), style = KladdeTheme.typography.rowTitle)
                when (val current = saved) {
                    SavedVersion.Loading -> CircularProgressIndicator()
                    SavedVersion.Failed -> Text(stringResource(R.string.detail_load_error))
                    is SavedVersion.Result -> Text(current.body ?: stringResource(R.string.detail_unavailable))
                }
                Text(stringResource(R.string.detail_edit_version), style = KladdeTheme.typography.rowTitle)
                Text(draft)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.action_done)) } },
    )
}
