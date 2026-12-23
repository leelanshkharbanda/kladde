package com.kladde.app.notes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.NoteCategoryEntity
import com.kladde.app.database.PersonNoteEntity
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class NotesPaneState {
    val scroll = LazyListState()
    var addRequested by mutableStateOf(false)
}

private sealed interface NotesRead {
    data object Loading : NotesRead

    data object Failed : NotesRead

    data class Loaded(
        val profile: PersonNotes?,
    ) : NotesRead
}

private sealed interface NotesPanel {
    data object Categories : NotesPanel

    data class CategoryForm(
        val category: NoteCategoryEntity?,
    ) : NotesPanel

    data class Move(
        val note: PersonNoteEntity,
    ) : NotesPanel

    data class DeleteNote(
        val preview: NoteDeletePreview,
        val changed: Boolean = false,
    ) : NotesPanel

    data class DeleteCategory(
        val preview: CategoryDeletePreview,
        val changed: Boolean = false,
    ) : NotesPanel

    data class LeaveEditor(
        val stamp: NoteDraftStamp,
        val changed: Boolean = false,
    ) : NotesPanel
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrivateNotesScreen(
    repository: NotesRepository,
    personId: String,
    state: NotesPaneState,
    onEntries: () -> Unit,
    modifier: Modifier = Modifier,
    header: LazyListScope.() -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var attempt by remember(repository, personId) { mutableIntStateOf(0) }
    val read by produceState<NotesRead>(NotesRead.Loading, repository, personId, attempt) {
        try {
            repository.observe(personId).collect { value = NotesRead.Loaded(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            value = NotesRead.Failed
        }
    }
    val profile = (read as? NotesRead.Loaded)?.profile
    val categories = profile?.categories.orEmpty()
    val uncategorized = stringResource(R.string.private_notes_uncategorized)
    var editor by remember(repository, personId) { mutableStateOf<PrivateNoteEditor?>(null) }
    var draftAvailable by remember(repository, personId) { mutableStateOf(false) }
    var panel by remember(repository, personId) { mutableStateOf<NotesPanel?>(null) }
    var busy by remember(repository, personId) { mutableStateOf(false) }
    var feedback by remember(repository, personId) { mutableStateOf<Int?>(null) }

    fun work(
        clearFeedback: Boolean = true,
        block: suspend () -> Unit,
    ) {
        if (busy) return
        busy = true
        if (clearFeedback) feedback = null
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback = R.string.private_notes_failed
            } finally {
                busy = false
            }
        }
    }

    fun open(draft: NoteDraft) {
        editor = PrivateNoteEditor(repository, draft, scope)
        draftAvailable = true
    }

    suspend fun begin(noteId: String? = null) {
        when (val result = repository.begin(personId, noteId)) {
            is OpenNoteEditor.Ready -> {
                open(result.draft)
            }

            is OpenNoteEditor.AlreadyOpen -> {
                draftAvailable = true
                feedback = R.string.private_notes_already_editing
            }

            OpenNoteEditor.CategoryMissing -> {
                feedback = R.string.private_notes_category_missing
            }

            OpenNoteEditor.Missing -> {
                feedback = R.string.private_notes_missing
            }
        }
    }

    fun finish(keep: Boolean) {
        panel = null
        editor = null
        draftAvailable = keep
    }

    fun askToLeave(active: PrivateNoteEditor) {
        if (busy) return
        active.pauseInput()
        work {
            try {
                val reviewed = active.review()
                if (reviewed == null) finish(false) else panel = NotesPanel.LeaveEditor(reviewed)
            } finally {
                if (editor === active && panel == null) active.resumeInput()
            }
        }
    }

    LaunchedEffect(repository, personId) {
        work(clearFeedback = false) { draftAvailable = repository.recover(personId) != null }
    }
    LaunchedEffect(state.addRequested, profile, busy) {
        if (state.addRequested && profile != null && !busy) {
            state.addRequested = false
            if (editor == null && panel == null) work { begin() }
        }
    }
    BackHandler { if (!busy && editor == null && panel == null) onEntries() }

    LazyColumn(
        state = state.scroll,
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        header()
        item("notes-actions") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NoteText(
                    stringResource(R.string.private_notes_title),
                    Modifier.semantics { heading() },
                    KladdeTheme.typography.section,
                )
                NoteText(stringResource(R.string.private_notes_scope), muted = true)
                if (profile != null) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        KladdeSecondaryButton(stringResource(R.string.private_notes_categories), {
                            feedback = null
                            panel = NotesPanel.Categories
                        }, enabled = !busy)
                        if (draftAvailable && editor == null) {
                            KladdeSecondaryButton(
                                stringResource(R.string.private_notes_resume),
                                {
                                    work {
                                        val retained = repository.recover(personId)
                                        if (retained != null) open(retained) else draftAvailable = false
                                    }
                                },
                                enabled = !busy,
                            )
                        }
                    }
                }
                if (editor == null && panel == null) {
                    feedback?.let { NoteText(stringResource(it), Modifier.noteAnnouncement()) }
                }
                when (read) {
                    NotesRead.Loading -> {
                        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    }

                    NotesRead.Failed -> {
                        KladdeSecondaryButton(stringResource(R.string.private_notes_retry), { attempt++ })
                    }

                    is NotesRead.Loaded -> {
                        when {
                            profile == null -> NoteText(stringResource(R.string.private_notes_missing))
                            profile.notes.isEmpty() -> NoteText(stringResource(R.string.private_notes_empty), muted = true)
                            else -> Unit
                        }
                    }
                }
            }
        }
        if (profile != null) {
            noteRows(
                profile,
                uncategorized = uncategorized,
                busy = busy,
                onEdit = { note -> work { begin(note.id) } },
                onMove = { panel = NotesPanel.Move(it) },
                onDelete = { note ->
                    work {
                        val preview = repository.deletionPreview(personId, note.id)
                        if (preview != null) {
                            panel = NotesPanel.DeleteNote(preview)
                        } else {
                            feedback = R.string.private_notes_missing
                        }
                    }
                },
            )
        }
    }

    val active = editor
    if (active != null && panel == null) {
        NoteEditorDialog(
            active,
            categories,
            onSave = {
                work {
                    if (active.publish()) {
                        finish(false)
                        feedback = R.string.private_notes_saved
                    }
                }
            },
            onCancel = { askToLeave(active) },
        )
    }
    when (val view = panel) {
        null -> {
            Unit
        }

        NotesPanel.Categories -> {
            NoteCategoriesDialog(
                categories,
                busy,
                onClose = { panel = null },
                onEdit = { panel = NotesPanel.CategoryForm(it) },
                onDelete = { category ->
                    work {
                        val preview = repository.categoryDeletionPreview(category.id)
                        if (preview != null) {
                            panel = NotesPanel.DeleteCategory(preview)
                        } else {
                            feedback = R.string.private_notes_category_missing
                        }
                    }
                },
                feedback = feedback,
            )
        }

        is NotesPanel.CategoryForm -> {
            NoteCategoryForm(
                view.category,
                busy,
                feedback,
                onClose = {
                    panel = NotesPanel.Categories
                    feedback = null
                },
                onNameChanged = { feedback = null },
                onSave = { name ->
                    work {
                        when (repository.saveCategory(name, view.category?.id)) {
                            is CategoryWrite.Saved -> {
                                panel = NotesPanel.Categories
                                feedback = R.string.private_notes_category_saved
                            }

                            is CategoryWrite.NameTaken -> {
                                feedback = R.string.private_notes_category_taken
                            }

                            CategoryWrite.Blank -> {
                                feedback = R.string.private_notes_blank
                            }

                            CategoryWrite.Missing -> {
                                feedback = R.string.private_notes_category_missing
                            }
                        }
                    }
                },
            )
        }

        is NotesPanel.Move -> {
            NoteCategoryChoiceDialog(
                R.string.private_notes_move,
                categories,
                view.note.categoryId,
                R.string.private_notes_move,
                enabled = !busy,
                onSelect = { categoryId ->
                    work {
                        val moved = repository.move(personId, view.note.stamp, categoryId)
                        panel = null
                        feedback =
                            when (moved) {
                                is NoteWrite.Saved -> R.string.private_notes_moved
                                NoteWrite.CategoryMissing -> R.string.private_notes_category_missing
                                NoteWrite.Missing -> R.string.private_notes_missing
                                NoteWrite.Conflict -> R.string.private_notes_move_changed
                                NoteWrite.Blank -> R.string.private_notes_blank
                            }
                    }
                },
                onClose = { panel = null },
                feedback = feedback,
            )
        }

        is NotesPanel.DeleteNote -> {
            NoteDeleteDialog(
                view.preview,
                view.changed,
                busy,
                feedback,
                onCancel = {
                    panel = null
                    feedback = null
                },
                onDelete = {
                    work {
                        when (repository.deleteConfirmed(view.preview)) {
                            NotesDelete.DELETED -> {
                                if (view.preview.draft != null) draftAvailable = false
                                panel = null
                                feedback = R.string.private_notes_deleted
                            }

                            NotesDelete.MISSING -> {
                                panel = null
                                feedback = R.string.private_notes_missing
                            }

                            NotesDelete.CONFIRM_AGAIN -> {
                                val current = repository.deletionPreview(personId, view.preview.note.id)
                                panel = current?.let { NotesPanel.DeleteNote(it, changed = true) }
                                if (current == null) feedback = R.string.private_notes_missing
                            }
                        }
                    }
                },
            )
        }

        is NotesPanel.DeleteCategory -> {
            NoteCategoryDeleteDialog(
                view.preview,
                view.changed,
                busy,
                feedback,
                onCancel = {
                    panel = NotesPanel.Categories
                    feedback = null
                },
                onDelete = {
                    work {
                        when (repository.deleteCategoryConfirmed(view.preview)) {
                            NotesDelete.DELETED -> {
                                panel = NotesPanel.Categories
                                feedback = R.string.private_notes_category_removed
                            }

                            NotesDelete.MISSING -> {
                                panel = NotesPanel.Categories
                                feedback = R.string.private_notes_category_missing
                            }

                            NotesDelete.CONFIRM_AGAIN -> {
                                val current = repository.categoryDeletionPreview(view.preview.categoryId)
                                panel = current?.let { NotesPanel.DeleteCategory(it, changed = true) } ?: NotesPanel.Categories
                                if (current == null) feedback = R.string.private_notes_category_missing
                            }
                        }
                    }
                },
            )
        }

        is NotesPanel.LeaveEditor -> {
            if (active != null) {
                NoteLeaveDialog(
                    view.changed,
                    busy,
                    feedback ?: active.problem,
                    onContinue = {
                        panel = null
                        feedback = null
                        active.resumeInput()
                    },
                    onKeep = {
                        work {
                            if (active.keep()) {
                                finish(true)
                            } else {
                                panel = null
                                active.resumeInput()
                            }
                        }
                    },
                    onDiscard = {
                        work {
                            when (active.discard(view.stamp)) {
                                NotesDelete.DELETED, NotesDelete.MISSING -> {
                                    finish(false)
                                }

                                NotesDelete.CONFIRM_AGAIN -> {
                                    val current = active.review()
                                    if (current != null) panel = NotesPanel.LeaveEditor(current, changed = true) else finish(false)
                                }

                                null -> {
                                    Unit
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

private fun LazyListScope.noteRows(
    profile: PersonNotes,
    uncategorized: String,
    busy: Boolean,
    onEdit: (PersonNoteEntity) -> Unit,
    onMove: (PersonNoteEntity) -> Unit,
    onDelete: (PersonNoteEntity) -> Unit,
) {
    val groups = profile.notes.groupBy(PersonNoteEntity::categoryId)
    val sections = profile.categories.map { it.id to it.name } + (null to uncategorized)
    sections.forEach { (id, title) ->
        val notes = groups[id].orEmpty()
        if (notes.isNotEmpty()) {
            item(key = "notes-category-${id.orEmpty()}") {
                Column(Modifier.padding(horizontal = KladdeSpacing.screenGutter)) {
                    NoteText(
                        title,
                        Modifier.padding(top = 8.dp, bottom = 5.dp).semantics { heading() },
                        KladdeTheme.typography.section,
                    )
                    KladdeHairline()
                }
            }
            items(notes, key = { "private-note-${it.id}" }) { note ->
                Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NoteText(note.body, Modifier.weight(1f).padding(vertical = 9.dp))
                        NoteMenu(busy, { onEdit(note) }, { onMove(note) }, { onDelete(note) })
                    }
                    KladdeHairline()
                }
            }
        }
    }
}

@Composable
private fun NoteMenu(
    disabled: Boolean,
    onEdit: () -> Unit,
    onMove: () -> Unit,
    onDelete: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val description = stringResource(R.string.private_notes_options)
    val ink = KladdeTheme.colors.secondaryText
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.size(KladdeSpacing.minTouchTarget).semantics { contentDescription = description },
            enabled = !disabled,
        ) {
            Canvas(Modifier.size(18.dp)) {
                for (point in -1..1) {
                    drawCircle(ink, 1.15.dp.toPx(), Offset(center.x + point * 4.5.dp.toPx(), center.y))
                }
            }
        }
        if (open) {
            DropdownMenu(true, { open = false }) {
                DropdownMenuItem({ NoteText(stringResource(R.string.private_notes_edit)) }, {
                    open = false
                    onEdit()
                })
                DropdownMenuItem({ NoteText(stringResource(R.string.private_notes_move)) }, {
                    open = false
                    onMove()
                })
                DropdownMenuItem({ NoteText(stringResource(R.string.private_notes_delete)) }, {
                    open = false
                    onDelete()
                })
            }
        }
    }
}

internal fun Modifier.noteAnnouncement() = semantics { liveRegion = LiveRegionMode.Polite }

@Composable
internal fun NoteText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = KladdeTheme.typography.body,
    muted: Boolean = false,
) {
    val colors = KladdeTheme.colors
    Text(text, modifier, style = style, color = if (muted) colors.secondaryText else colors.mainText)
}
