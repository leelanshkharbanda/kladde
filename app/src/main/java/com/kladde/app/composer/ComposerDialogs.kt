package com.kladde.app.composer

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import com.kladde.app.design.MoodChoiceSheet
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.EntryMoment
import com.kladde.app.maps.MapTileSession
import com.kladde.app.placement.CurrentLocationResult
import com.kladde.app.placement.DateTimePickerDialog
import com.kladde.app.placement.PlacePickerDialog

@Composable
internal fun ComposerDialogs(
    panel: ComposerPanel?,
    unavailable: Int?,
    controller: ComposerController,
    hasDraft: Boolean,
    canSave: Boolean,
    onClose: () -> Unit,
    onSaveNow: () -> Unit,
    onDiscard: () -> Unit,
    onAskDiscard: () -> Unit,
    onLibrary: (() -> Unit)?,
    onUnsupported: (Int) -> Unit,
    onMention: () -> Unit,
    onCamera: (() -> Unit)? = null,
    chooseDateInAdd: Boolean = true,
    moment: EntryMoment? = null,
    place: DraftPlace? = null,
    use24Hours: Boolean? = null,
    rememberLocationOnPost: Boolean = false,
    placeNotice: Int? = null,
    onOpenDateTime: (() -> Unit)? = null,
    onOpenPlace: (() -> Unit)? = null,
    onApplyMoment: ((EntryMoment) -> Unit)? = null,
    onApplyPlace: ((DraftPlace?) -> Unit)? = null,
    onRememberLocationChange: ((Boolean) -> Unit)? = null,
    onRequestCurrentLocation: (suspend () -> CurrentLocationResult)? = null,
    mapTiles: MapTileSession? = null,
) {
    if (unavailable != null) {
        AlertDialog(
            onDismissRequest = onClose,
            title = { Text(stringResource(unavailable)) },
            text = { Text(stringResource(R.string.composer_tool_unavailable)) },
            confirmButton = { ComposerDialogButton(R.string.composer_dismiss, onClose) },
        )
        return
    }
    when (panel) {
        null -> {
            Unit
        }

        ComposerPanel.Add -> {
            AlertDialog(
                onDismissRequest = onClose,
                title = { Text(stringResource(R.string.composer_add)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ComposerDialogButton(R.string.composer_camera) {
                            if (onCamera != null) onCamera() else onUnsupported(R.string.composer_camera)
                        }
                        onLibrary?.let { ComposerDialogButton(R.string.composer_library, it) }
                        if (chooseDateInAdd) {
                            ComposerDialogButton(R.string.composer_date) {
                                if (onOpenDateTime != null) onOpenDateTime() else onUnsupported(R.string.composer_date)
                            }
                        }
                        ComposerDialogButton(R.string.composer_place) {
                            if (onOpenPlace != null) onOpenPlace() else onUnsupported(R.string.composer_place)
                        }
                        ComposerDialogButton(R.string.composer_mention, onMention)
                        if (canSave) ComposerDialogButton(R.string.composer_save_now, onSaveNow)
                        if (hasDraft) ComposerDialogButton(R.string.composer_discard, onAskDiscard)
                    }
                },
                confirmButton = { ComposerDialogButton(R.string.action_cancel, onClose) },
            )
        }

        ComposerPanel.DateTime -> {
            if (moment != null && onApplyMoment != null) {
                DateTimePickerDialog(
                    moment = moment,
                    use24Hours = use24Hours,
                    onCancel = onClose,
                    onApply = onApplyMoment,
                )
            }
        }

        ComposerPanel.Place -> {
            if (onApplyPlace != null) {
                PlacePickerDialog(
                    currentPlace = place,
                    rememberLocationOnPost = rememberLocationOnPost,
                    onRememberLocationChange = onRememberLocationChange,
                    onRequestCurrentLocation = onRequestCurrentLocation,
                    mapTiles = mapTiles,
                    initialNotice = placeNotice,
                    onCancel = onClose,
                    onApply = onApplyPlace,
                )
            }
        }

        is ComposerPanel.Mood -> {
            val prompting = panel.prompts != null
            MoodChoiceSheet(
                title = stringResource(R.string.composer_mood),
                stagedMood = panel.selection.level,
                onStage = { controller.stageMood(panel, it) },
                canConfirm = panel.selection.canConfirm,
                onDone = { controller.acceptMood(panel) },
                onCancel = { controller.cancelMood(panel) },
                clearLabel = if (prompting) null else stringResource(R.string.composer_clear_mood),
            ) {
                if (prompting) {
                    ComposerDialogButton(R.string.composer_skip) { controller.skipMood(panel) }
                    ComposerDialogButton(R.string.composer_save_now) { controller.skipMood(panel, bypass = true) }
                }
            }
        }

        is ComposerPanel.Tags -> {
            Unit
        }

        ComposerPanel.Discard, is ComposerPanel.Replace -> {
            val replace = panel is ComposerPanel.Replace
            AlertDialog(
                onDismissRequest = onClose,
                title = { Text(stringResource(if (replace) R.string.composer_resume else R.string.composer_discard)) },
                text = { Text(stringResource(if (replace) R.string.composer_replace_warning else R.string.composer_discard_warning)) },
                dismissButton = {
                    ComposerDialogButton(if (replace) R.string.composer_resume else R.string.action_cancel, onClose)
                },
                confirmButton = {
                    ComposerDialogButton(if (replace) R.string.composer_replace else R.string.composer_discard, onDiscard)
                },
            )
        }
    }
}

@Composable
private fun ComposerDialogButton(
    label: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick) { Text(stringResource(label)) }
}
