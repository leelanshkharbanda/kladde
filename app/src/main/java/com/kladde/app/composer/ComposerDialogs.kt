package com.kladde.app.composer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdeTheme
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
    onResumeDraft: () -> Unit,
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
    onOpenMood: (() -> Unit)? = null,
    onOpenTags: (() -> Unit)? = null,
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
            KladdeChooserSheet(
                title = stringResource(R.string.composer_add),
                onCancel = onClose,
            ) {
                ComposerActionGroup(R.string.composer_group_attachments) {
                    ComposerMenuAction(R.string.composer_take_photo) {
                        if (onCamera != null) onCamera() else onUnsupported(R.string.composer_camera)
                    }
                    onLibrary?.let { ComposerMenuAction(R.string.composer_choose_photos, it) }
                }
                ComposerActionGroup(R.string.composer_group_details) {
                    if (chooseDateInAdd) {
                        ComposerMenuAction(R.string.composer_date) {
                            if (onOpenDateTime != null) onOpenDateTime() else onUnsupported(R.string.composer_date)
                        }
                    }
                    ComposerMenuAction(R.string.composer_place) {
                        if (onOpenPlace != null) onOpenPlace() else onUnsupported(R.string.composer_place)
                    }
                    onOpenMood?.let { ComposerMenuAction(R.string.composer_mood, it) }
                    onOpenTags?.let { ComposerMenuAction(R.string.composer_tags, it) }
                    ComposerMenuAction(R.string.composer_mention, onMention)
                }
                if (canSave || hasDraft) {
                    ComposerActionGroup(R.string.composer_group_draft) {
                        if (canSave) ComposerMenuAction(R.string.composer_save_without_prompts, onSaveNow)
                        if (hasDraft) ComposerMenuAction(R.string.composer_discard, onAskDiscard)
                    }
                }
            }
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
                    if (replace) {
                        ComposerDialogButton(R.string.composer_resume, onResumeDraft)
                    } else {
                        ComposerDialogButton(R.string.action_cancel, onClose)
                    }
                },
                confirmButton = {
                    ComposerDialogButton(if (replace) R.string.composer_replace else R.string.composer_discard, onDiscard)
                },
            )
        }
    }
}

@Composable
private fun ComposerActionGroup(
    title: Int,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        BasicText(
            stringResource(title),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).semantics { heading() },
            style = KladdeTheme.typography.secondary.copy(color = KladdeTheme.colors.secondaryText),
        )
        content()
    }
}

@Composable
private fun ComposerMenuAction(
    label: Int,
    onClick: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            stringResource(label),
            style = KladdeTheme.typography.body.copy(color = KladdeTheme.colors.mainText),
        )
    }
}

@Composable
private fun ComposerDialogButton(
    label: Int,
    onClick: () -> Unit,
) {
    TextButton(onClick) { Text(stringResource(label)) }
}
