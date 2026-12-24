package com.kladde.app.tagging

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.entries.DraftIdentity

@Composable
internal fun TagChooserSheet(
    initial: TagSelection?,
    onDone: (TagSelection) -> Unit,
    onCancel: () -> Unit,
    onSkip: (() -> Unit)? = null,
    busy: Boolean = false,
    error: Int? = null,
    onRetry: (() -> Unit)? = null,
) {
    var selection by remember(initial) { mutableStateOf(initial) }
    var query by remember(initial) { mutableStateOf("") }
    var editor by remember(initial) { mutableStateOf<TagEmojiEditor?>(null) }
    val active = selection
    KladdeChooserSheet(stringResource(R.string.composer_tags), onCancel = { if (!busy) onCancel() }) {
        val editing = editor
        if (busy) {
            CircularProgressIndicator()
        } else if (error != null) {
            Text(stringResource(error), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (onRetry != null) TextButton(onClick = onRetry) { Text(stringResource(R.string.action_retry)) }
            onSkip?.let { SkipTags(it) }
        } else if (active == null) {
            CircularProgressIndicator()
            onSkip?.let { SkipTags(it) }
        } else if (editing == null) {
            val choices = remember(active, query) { active.choices(query) }
            val proposed = tagName(query)
            val alreadyExists = proposed != null && active.containsName(proposed)
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.tag_search)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            )
            if (choices.isEmpty()) {
                Text(
                    stringResource(if (query.isBlank()) R.string.recall_tags_empty else R.string.tag_no_matches),
                    style = KladdeTheme.typography.secondary,
                    color = KladdeTheme.colors.secondaryText,
                )
            }
            LazyColumn(Modifier.heightIn(max = 252.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(choices, key = { choice ->
                    when (val identity = choice.identity) {
                        is DraftIdentity.Existing -> "saved:${identity.id}"
                        is DraftIdentity.Pending -> "draft:${tagKey(identity.name)}"
                    }
                }) { choice ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Row(
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .toggleable(value = choice.selected, role = Role.Checkbox) {
                                    selection = selection?.toggle(choice)
                                },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(choice.selected, onCheckedChange = null, modifier = Modifier.padding(end = 10.dp))
                            Text(tagCaption(choice.name, choice.emoji), style = KladdeTheme.typography.body)
                        }
                        if (choice.selected && choice.identity is DraftIdentity.Pending) {
                            TextButton(
                                onClick = { editor = TagEmojiEditor(choice.name, choice.emoji.orEmpty(), choice) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) { Text(stringResource(R.string.tag_edit_emoji)) }
                        }
                    }
                }
            }
            if (proposed != null && !alreadyExists) {
                TextButton(
                    onClick = { editor = TagEmojiEditor(proposed, "") },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) { Text(stringResource(R.string.tag_create_named, proposed)) }
            }
            FlowRow(
                Modifier.fillMaxWidth().padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                onSkip?.let { SkipTags(it) }
                KladdePrimaryButton(stringResource(R.string.action_done), onClick = { selection?.let(onDone) })
            }
        } else {
            BackHandler { editor = null }
            Text(editing.name, style = KladdeTheme.typography.section)
            OutlinedTextField(
                value = editing.emoji,
                onValueChange = { editor = editing.copy(emoji = it, error = null) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.tag_emoji_optional)) },
                isError = editing.error != null,
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false),
                supportingText = editing.error?.let { errorId -> { Text(stringResource(errorId)) } },
            )
            FlowRow(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = { editor = null }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.action_cancel))
                }
                KladdePrimaryButton(
                    stringResource(if (editing.choice == null) R.string.tag_create else R.string.action_done),
                    onClick = {
                        val result =
                            editing.choice?.let { active.editPendingEmoji(it, editing.emoji) }
                                ?: active.create(editing.name, editing.emoji)
                        when (result) {
                            is TagCreation.Added -> {
                                selection = result.selection
                                query = ""
                                editor = null
                            }

                            TagCreation.InvalidEmoji -> {
                                editor = editing.copy(error = R.string.tag_emoji_invalid)
                            }

                            TagCreation.InvalidName -> {
                                editor = editing.copy(error = R.string.tag_name_invalid)
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun SkipTags(onSkip: () -> Unit) {
    TextButton(onClick = onSkip, modifier = Modifier.heightIn(min = 48.dp)) {
        Text(stringResource(R.string.action_skip))
    }
}

private data class TagEmojiEditor(
    val name: String,
    val emoji: String,
    val choice: TagChoice? = null,
    val error: Int? = null,
)

private fun tagCaption(
    name: String,
    emoji: String?,
) = if (emoji == null) name else "$emoji $name"

@Composable
internal fun TagPills(
    tags: List<TagOption>,
    onOpen: ((String) -> Unit)? = null,
) {
    if (tags.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tag in tags) TagPill(tag.name, tag.emoji, onOpen?.let { open -> { open(tag.id) } })
    }
}

@Composable
internal fun TagPill(
    name: String,
    emoji: String?,
    onClick: (() -> Unit)? = null,
) {
    MetadataPill(label = tagCaption(name, emoji), onClick = onClick)
}
