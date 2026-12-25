package com.kladde.app.notes

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme

@Composable
internal fun NoteCategoryChoiceDialog(
    @StringRes title: Int,
    categories: List<NoteCategoryEntity>,
    current: String?,
    @StringRes apply: Int,
    allowSame: Boolean = false,
    enabled: Boolean = true,
    onSelect: (String?) -> Unit,
    onClose: () -> Unit,
    feedback: Int? = null,
) {
    var selected by remember(current) { mutableStateOf(current) }
    val selectionExists = selected == null || categories.any { it.id == selected }
    AlertDialog(
        onDismissRequest = { if (enabled) onClose() },
        title = { NoteTitle(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                LazyColumn(Modifier.sizeIn(maxHeight = 340.dp).selectableGroup()) {
                    item {
                        CategoryChoice(
                            stringResource(R.string.private_notes_uncategorized),
                            selected == null,
                            enabled,
                        ) { selected = null }
                    }
                    items(categories, key = { it.id }) { category ->
                        CategoryChoice(category.name, selected == category.id, enabled) { selected = category.id }
                    }
                }
                if (!selectionExists) NoteFeedback(R.string.private_notes_category_missing)
                NoteFeedback(feedback)
            }
        },
        confirmButton = {
            KladdePrimaryButton(
                stringResource(apply),
                { onSelect(selected) },
                enabled = enabled && selectionExists && (allowSame || selected != current),
            )
        },
        dismissButton = { KladdeSecondaryButton(stringResource(R.string.private_notes_cancel), onClose, enabled = enabled) },
    )
}

@Composable
private fun CategoryChoice(
    name: String,
    selected: Boolean,
    enabled: Boolean,
    onChoose: () -> Unit,
) {
    NoteText(
        name,
        Modifier
            .fillMaxWidth()
            .background(if (selected) KladdeTheme.colors.chipBackground else Color.Transparent)
            .sizeIn(minHeight = KladdeSpacing.minTouchTarget)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
            .padding(horizontal = 8.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteCategoriesDialog(
    categories: List<NoteCategoryEntity>,
    busy: Boolean,
    onClose: () -> Unit,
    onEdit: (NoteCategoryEntity?) -> Unit,
    onDelete: (NoteCategoryEntity) -> Unit,
    feedback: Int?,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { NoteTitle(R.string.private_notes_categories) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NoteText(stringResource(R.string.private_notes_categories_scope), muted = true)
                NoteFeedback(feedback)
                LazyColumn(Modifier.sizeIn(maxHeight = 340.dp)) {
                    item { NoteText(stringResource(R.string.private_notes_uncategorized), muted = true) }
                    items(categories, key = { it.id }) { category ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                            KladdeHairline()
                            NoteText(category.name, Modifier.padding(vertical = 6.dp), KladdeTheme.typography.rowTitle)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                KladdeSecondaryButton(
                                    stringResource(R.string.private_notes_category_rename),
                                    { onEdit(category) },
                                    enabled = !busy,
                                )
                                KladdeSecondaryButton(
                                    stringResource(R.string.private_notes_category_remove),
                                    { onDelete(category) },
                                    enabled = !busy,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { KladdePrimaryButton(stringResource(R.string.private_notes_category_add), { onEdit(null) }, enabled = !busy) },
        dismissButton = { KladdeSecondaryButton(stringResource(R.string.private_notes_close), onClose, enabled = !busy) },
    )
}

@Composable
internal fun NoteCategoryForm(
    category: NoteCategoryEntity?,
    busy: Boolean,
    feedback: Int?,
    onClose: () -> Unit,
    onNameChanged: () -> Unit,
    onSave: (String) -> Unit,
) {
    var name by remember(category?.id) { mutableStateOf(category?.name.orEmpty()) }
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { NoteTitle(if (category == null) R.string.private_notes_category_add else R.string.private_notes_category_rename) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    name,
                    {
                        name = it
                        onNameChanged()
                    },
                    Modifier.fillMaxWidth(),
                    label = { NoteText(stringResource(R.string.private_notes_category_name)) },
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                    isError = feedback == R.string.private_notes_category_taken,
                )
                NoteFeedback(feedback)
            }
        },
        confirmButton = {
            KladdePrimaryButton(
                stringResource(R.string.private_notes_save),
                { onSave(name) },
                enabled = !busy && name.isNotBlank() && name.trim() != category?.name,
            )
        },
        dismissButton = { KladdeSecondaryButton(stringResource(R.string.private_notes_cancel), onClose, enabled = !busy) },
    )
}

@Composable
internal fun NoteDeleteDialog(
    preview: NoteDeletePreview,
    changed: Boolean,
    busy: Boolean,
    feedback: Int?,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) = NoteDestructiveDialog(
    title = stringResource(R.string.private_notes_delete_title),
    action = R.string.private_notes_delete,
    changed = changed,
    busy = busy,
    feedback = feedback,
    onCancel = onCancel,
    onConfirm = onDelete,
) {
    NoteText(stringResource(R.string.private_notes_delete_copy))
    if (preview.draft != null) NoteText(stringResource(R.string.private_notes_delete_editor))
}

@Composable
internal fun NoteCategoryDeleteDialog(
    preview: CategoryDeletePreview,
    changed: Boolean,
    busy: Boolean,
    feedback: Int?,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
) = NoteDestructiveDialog(
    title = stringResource(R.string.private_notes_category_remove_title, preview.name),
    action = R.string.private_notes_category_remove,
    changed = changed,
    busy = busy,
    feedback = feedback,
    onCancel = onCancel,
    onConfirm = onDelete,
) {
    val notes = preview.notes.size
    val drafts = preview.drafts.size
    NoteText(pluralStringResource(R.plurals.private_notes_category_note_impact, notes, notes))
    NoteText(pluralStringResource(R.plurals.private_notes_category_draft_impact, drafts, drafts))
}

@Composable
private fun NoteDestructiveDialog(
    title: String,
    @StringRes action: Int,
    changed: Boolean,
    busy: Boolean,
    feedback: Int?,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onCancel() },
        title = { NoteText(title, style = KladdeTheme.typography.section) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (changed) NoteFeedback(R.string.private_notes_impact_changed)
                content()
                NoteFeedback(feedback)
            }
        },
        confirmButton = { KladdePrimaryButton(stringResource(action), onConfirm, enabled = !busy, destructive = true) },
        dismissButton = { KladdeSecondaryButton(stringResource(R.string.private_notes_cancel), onCancel, enabled = !busy) },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteLeaveDialog(
    changed: Boolean,
    busy: Boolean,
    feedback: Int?,
    onContinue: () -> Unit,
    onKeep: () -> Unit,
    onDiscard: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) onContinue() },
        title = { NoteTitle(R.string.private_notes_leave_title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NoteText(stringResource(R.string.private_notes_leave_copy))
                if (changed) NoteFeedback(R.string.private_notes_impact_changed)
                NoteFeedback(feedback)
                KladdeSecondaryButton(stringResource(R.string.private_notes_continue), onContinue, enabled = !busy)
            }
        },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                KladdeSecondaryButton(stringResource(R.string.private_notes_keep), onKeep, enabled = !busy)
                KladdePrimaryButton(
                    stringResource(R.string.private_notes_discard),
                    onDiscard,
                    enabled = !busy,
                    destructive = true,
                )
            }
        },
    )
}

@Composable
private fun NoteTitle(
    @StringRes title: Int,
) = NoteText(stringResource(title), style = KladdeTheme.typography.section)

@Composable
private fun NoteFeedback(
    @StringRes feedback: Int?,
) {
    feedback?.let { NoteText(stringResource(it), Modifier.noteAnnouncement()) }
}
