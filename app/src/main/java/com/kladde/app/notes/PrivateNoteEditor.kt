package com.kladde.app.notes

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.TextSelection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class PrivateNoteEditor(
    private val repository: NotesRepository,
    draft: NoteDraft,
    private val scope: CoroutineScope,
) {
    private val serial = Mutex()
    private var staging: Job? = null
    private var durable = draft
    private var inputPaused = false

    val id get() = durable.id
    val isNew get() = durable.targetId == null

    var field by mutableStateOf(TextFieldValue(draft.body, TextRange(draft.anchor, draft.focus)))
        private set
    var categoryId by mutableStateOf(draft.categoryId)
        private set
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<Int?>(null)
        private set

    fun edit(value: TextFieldValue) {
        if (busy || inputPaused) return
        field = value
        stage()
    }

    fun pauseInput() {
        inputPaused = true
    }

    fun resumeInput() {
        inputPaused = false
    }

    fun category(id: String?) {
        if (busy || id == categoryId) return
        categoryId = id
        stage()
    }

    private fun stage() {
        if (staging?.isActive == true) return
        staging =
            scope.launch {
                serial.withLock { attempt { flush() } }
            }
    }

    suspend fun publish(): Boolean =
        applyEdit { stamp ->
            when (repository.save(stamp)) {
                is NoteWrite.Saved -> true
                NoteWrite.Blank -> false.also { problem = R.string.private_notes_blank }
                NoteWrite.Conflict -> false.also { problem = R.string.private_notes_changed_note }
                NoteWrite.Missing -> false.also { problem = R.string.private_notes_missing_draft }
                NoteWrite.CategoryMissing -> false.also { problem = R.string.private_notes_category_missing }
            }
        }

    suspend fun keep(): Boolean = applyEdit { true }

    suspend fun discard(reviewed: NoteDraftStamp): NotesDelete? {
        if (busy) return null
        busy = true
        return try {
            serial.withLock { repository.cancel(reviewed) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            problem = R.string.private_notes_failed
            null
        } finally {
            busy = false
        }
    }

    suspend fun review(): NoteDraftStamp? =
        serial.withLock {
            repository.recover(durable.personId)?.takeIf { it.id == durable.id }?.stamp
        }

    private suspend fun applyEdit(complete: suspend (NoteDraftStamp) -> Boolean): Boolean {
        if (busy) return false
        busy = true
        field = field.copy(composition = null)
        return try {
            serial.withLock { attempt { flush() && complete(durable.stamp) } }
        } finally {
            busy = false
        }
    }

    private suspend fun attempt(action: suspend () -> Boolean): Boolean =
        try {
            action()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            problem = R.string.private_notes_failed
            false
        }

    private suspend fun flush(): Boolean {
        var reread = false
        while (true) {
            val text = field.toNoteText(categoryId)
            if (text == durable.text) return true
            when (val result = repository.autosave(durable.id, Math.addExact(durable.revision, 1L), text)) {
                is NoteAutosave.Saved -> {
                    durable = result.draft
                    problem = null
                    reread = false
                }

                NoteAutosave.Stale -> {
                    if (reread || !refreshCategoryChange()) {
                        problem = R.string.private_notes_changed_draft
                        return false
                    }
                    reread = true
                }

                NoteAutosave.CategoryMissing -> {
                    problem = R.string.private_notes_category_missing
                    return false
                }

                NoteAutosave.Missing -> {
                    problem = R.string.private_notes_missing_draft
                    return false
                }
            }
        }
    }

    private suspend fun refreshCategoryChange(): Boolean {
        val previous = durable
        val latest = repository.recover(previous.personId)?.takeIf { it.id == previous.id } ?: return false
        val sameText = previous.text.copy(categoryId = latest.categoryId) == latest.text
        if (!sameText) return false
        if (categoryId == previous.categoryId) categoryId = latest.categoryId
        durable = latest
        return true
    }
}

internal fun TextFieldValue.toNoteText(categoryId: String?): NoteEditorText =
    NoteEditorText(text, TextSelection(safeOffset(selection.start), safeOffset(selection.end)), categoryId)

private fun TextFieldValue.safeOffset(offset: Int): Int =
    if (offset in 1 until text.length && text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()) {
        offset - 1
    } else {
        offset
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoteEditorDialog(
    editor: PrivateNoteEditor,
    categories: List<NoteCategoryEntity>,
    onSave: () -> Unit,
    onCancel: () -> Unit,
) {
    var choosingCategory by remember(editor.id) { mutableStateOf(false) }
    if (choosingCategory) {
        NoteCategoryChoiceDialog(
            title = R.string.private_notes_category,
            categories = categories,
            current = editor.categoryId,
            apply = R.string.private_notes_select,
            allowSame = true,
            onSelect = {
                editor.category(it)
                choosingCategory = false
                editor.resumeInput()
            },
            onClose = {
                choosingCategory = false
                editor.resumeInput()
            },
        )
        return
    }
    val selected = categories.firstOrNull { it.id == editor.categoryId }
    val categoryName =
        when {
            selected != null -> selected.name
            editor.categoryId == null -> stringResource(R.string.private_notes_uncategorized)
            else -> stringResource(R.string.private_notes_category_missing)
        }
    AlertDialog(
        onDismissRequest = { if (!editor.busy) onCancel() },
        title = {
            NoteText(
                stringResource(if (editor.isNew) R.string.private_notes_new else R.string.private_notes_edit),
                style = KladdeTheme.typography.section,
            )
        },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                KladdeSecondaryButton(
                    stringResource(R.string.private_notes_category_value, categoryName),
                    {
                        editor.pauseInput()
                        choosingCategory = true
                    },
                    enabled = !editor.busy,
                )
                OutlinedTextField(
                    editor.field,
                    editor::edit,
                    Modifier.fillMaxWidth(),
                    label = { NoteText(stringResource(R.string.private_notes_text)) },
                    minLines = 4,
                    maxLines = 12,
                    enabled = !editor.busy,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Sentences,
                            autoCorrectEnabled = false,
                        ),
                )
                editor.problem?.let { NoteText(stringResource(it), Modifier.noteAnnouncement()) }
            }
        },
        confirmButton = {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                KladdeSecondaryButton(stringResource(R.string.private_notes_cancel), onCancel, enabled = !editor.busy)
                KladdePrimaryButton(
                    stringResource(R.string.private_notes_save),
                    onSave,
                    enabled = !editor.busy && editor.field.text.isNotBlank(),
                )
            }
        },
    )
}
