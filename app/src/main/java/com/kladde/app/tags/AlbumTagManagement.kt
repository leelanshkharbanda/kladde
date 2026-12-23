package com.kladde.app.tags

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.kladde.app.R
import com.kladde.app.design.FloatingIconButton
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.tagging.TagOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed interface TagEditPanel {
    data object Add : TagEditPanel

    data class Rename(
        val tag: TagOption,
    ) : TagEditPanel

    data class Symbol(
        val tag: TagOption,
    ) : TagEditPanel

    data class Remove(
        val tag: TagOption,
    ) : TagEditPanel
}

@Composable
internal fun TagManagementMenu(
    tag: TagOption,
    focus: FocusRequester,
    openPanel: (TagEditPanel) -> Unit,
) {
    var menu by remember(tag.id) { mutableStateOf(false) }
    Box {
        FloatingIconButton(
            { menu = true },
            stringResource(R.string.album_tags_manage),
            Modifier.focusRequester(focus),
        ) {
            val ink = KladdeTheme.colors.mainText
            Canvas(Modifier.size(20.dp)) {
                for (position in -1..1) {
                    drawCircle(ink, 1.5.dp.toPx(), Offset(center.x + position * 5.dp.toPx(), center.y))
                }
            }
        }
        if (menu) {
            DropdownMenu(expanded = true, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { TagText(stringResource(R.string.album_tags_rename)) }, onClick = {
                    menu = false
                    openPanel(TagEditPanel.Rename(tag))
                })
                DropdownMenuItem(text = { TagText(stringResource(R.string.album_tags_change_emoji)) }, onClick = {
                    menu = false
                    openPanel(TagEditPanel.Symbol(tag))
                })
                DropdownMenuItem(text = { TagText(stringResource(R.string.album_tags_delete)) }, onClick = {
                    menu = false
                    openPanel(TagEditPanel.Remove(tag))
                })
            }
        }
    }
}

@Composable
internal fun TagEditor(
    repository: TagsRepository,
    mode: TagEditPanel,
    onClose: () -> Unit,
    onOpenTag: (TagOption) -> Unit,
) {
    val title =
        when (mode) {
            TagEditPanel.Add -> R.string.album_tags_add
            is TagEditPanel.Rename -> R.string.album_tags_rename
            is TagEditPanel.Symbol -> R.string.album_tags_change_emoji
            is TagEditPanel.Remove -> return
        }
    var name by remember(repository, mode) { mutableStateOf((mode as? TagEditPanel.Rename)?.tag?.name.orEmpty()) }
    var symbol by remember(repository, mode) { mutableStateOf((mode as? TagEditPanel.Symbol)?.tag?.emoji.orEmpty()) }
    var result by remember(repository, mode) { mutableStateOf<TagWriteResult?>(null) }
    var failed by remember(repository, mode) { mutableStateOf(false) }
    var busy by remember(repository, mode) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun save() {
        if (busy) return
        busy = true
        failed = false
        result = null
        scope.launch {
            try {
                val updated =
                    when (mode) {
                        TagEditPanel.Add -> repository.add(name, symbol)
                        is TagEditPanel.Rename -> repository.rename(mode.tag.id, name)
                        is TagEditPanel.Symbol -> repository.changeEmoji(mode.tag.id, symbol)
                        is TagEditPanel.Remove -> return@launch
                    }
                if (updated is TagWriteResult.Saved) {
                    if (mode == TagEditPanel.Add) onOpenTag(updated.tag) else onClose()
                } else {
                    result = updated
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }

    TagDialog(stringResource(title), onDismiss = { if (!busy) onClose() }) {
        if (mode !is TagEditPanel.Symbol) {
            OutlinedTextField(
                name,
                {
                    name = it
                    result = null
                    failed = false
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { TagText(stringResource(R.string.album_tags_name)) },
                isError = result == TagWriteResult.InvalidName || result is TagWriteResult.Collision,
            )
        }
        if (mode !is TagEditPanel.Rename) {
            OutlinedTextField(
                symbol,
                {
                    symbol = it
                    result = null
                    failed = false
                },
                modifier = Modifier.fillMaxWidth(),
                enabled = !busy,
                singleLine = true,
                label = { TagText(stringResource(R.string.album_tags_emoji)) },
                supportingText = { TagText(stringResource(R.string.album_tags_emoji_help), muted = true) },
                isError = result == TagWriteResult.InvalidEmoji,
            )
        }
        when (val feedback = result) {
            is TagWriteResult.Existing -> {
                TagText(stringResource(R.string.album_tags_exists, feedback.tag.name), Modifier.tagAnnouncement())
            }

            is TagWriteResult.Collision -> {
                TagText(
                    stringResource(R.string.album_tags_collision, feedback.tag.name),
                    Modifier.tagAnnouncement(),
                )
            }

            TagWriteResult.InvalidName -> {
                TagText(stringResource(R.string.album_tags_invalid_name), Modifier.tagAnnouncement())
            }

            TagWriteResult.InvalidEmoji -> {
                TagText(stringResource(R.string.album_tags_invalid_emoji), Modifier.tagAnnouncement())
            }

            TagWriteResult.Missing -> {
                TagText(stringResource(R.string.album_tags_missing), Modifier.tagAnnouncement())
            }

            else -> {
                if (failed) TagText(stringResource(R.string.album_tags_not_saved), Modifier.tagAnnouncement())
            }
        }
        val existing = result as? TagWriteResult.Existing
        TagDialogButtons {
            KladdeSecondaryButton(stringResource(R.string.album_tags_cancel), onClose, enabled = !busy)
            if (existing != null) {
                KladdePrimaryButton(stringResource(R.string.album_tags_open_existing), {
                    onOpenTag(existing.tag)
                })
            } else {
                KladdePrimaryButton(
                    stringResource(if (mode == TagEditPanel.Add) R.string.album_tags_add else R.string.album_tags_save),
                    ::save,
                    enabled = !busy && result != TagWriteResult.Missing,
                )
            }
        }
    }
}

@Composable
internal fun TagRemoveDialog(
    repository: TagsRepository,
    tag: TagOption,
    onClose: () -> Unit,
    onRemoved: () -> Unit,
) {
    var impact by remember(repository, tag.id) { mutableStateOf<TagDeletionImpact?>(null) }
    var attempt by remember(repository, tag.id) { mutableStateOf(0) }
    var loading by remember(repository, tag.id) { mutableStateOf(true) }
    var committing by remember(repository, tag.id) { mutableStateOf(false) }
    var changed by remember(repository, tag.id) { mutableStateOf(false) }
    var failed by remember(repository, tag.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun refresh() {
        impact = null
        loading = true
        failed = false
        attempt++
    }
    LaunchedEffect(repository, tag.id, attempt) {
        try {
            impact = repository.prepareDelete(tag.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }

    fun remove(reviewed: TagDeletionImpact) {
        if (committing) return
        committing = true
        scope.launch {
            try {
                when (repository.confirmDelete(reviewed)) {
                    TagDeletionResult.DELETED, TagDeletionResult.MISSING -> {
                        onRemoved()
                    }

                    TagDeletionResult.CONFIRM_AGAIN -> {
                        changed = true
                        refresh()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                impact = null
                failed = true
            } finally {
                committing = false
            }
        }
    }
    val reviewed = impact
    TagDialog(
        stringResource(R.string.album_tags_delete_title, reviewed?.tag?.name ?: tag.name),
        onDismiss = { if (!committing) onClose() },
    ) {
        when {
            loading -> {
                CircularProgressIndicator()
            }

            failed -> {
                TagText(stringResource(R.string.album_tags_delete_failed), Modifier.tagAnnouncement())
            }

            reviewed == null -> {
                TagText(stringResource(R.string.album_tags_missing), Modifier.tagAnnouncement())
            }

            else -> {
                if (changed) TagText(stringResource(R.string.album_tags_delete_changed), Modifier.tagAnnouncement())
                TagText(pluralStringResource(R.plurals.album_tags_delete_posts, reviewed.postCount, reviewed.postCount))
                TagText(pluralStringResource(R.plurals.album_tags_delete_drafts, reviewed.draftCount, reviewed.draftCount))
                TagText(stringResource(R.string.album_tags_preserve_text), muted = true)
            }
        }
        TagDialogButtons {
            KladdeSecondaryButton(stringResource(R.string.album_tags_keep), onClose, enabled = !committing)
            if (failed) {
                KladdeSecondaryButton(stringResource(R.string.album_tags_retry), ::refresh)
            } else {
                KladdePrimaryButton(
                    stringResource(R.string.album_tags_remove_links),
                    { if (!loading && reviewed != null) remove(reviewed) },
                    enabled = reviewed != null && !loading && !committing,
                    destructive = true,
                )
            }
        }
    }
}

@Composable
internal fun TagDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(KladdeSpacing.sheetCorner),
            color = KladdeTheme.colors.raisedPanel,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TagText(title, Modifier.semantics { heading() }, KladdeTheme.typography.section)
                content()
            }
        }
    }
}

@Composable
private fun TagDialogButtons(content: @Composable androidx.compose.foundation.layout.FlowRowScope.() -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
        content = content,
    )
}
