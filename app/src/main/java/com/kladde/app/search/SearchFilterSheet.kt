package com.kladde.app.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.moodLabelRes

internal sealed interface SearchDirectoryState {
    data object Loading : SearchDirectoryState

    data object Unavailable : SearchDirectoryState

    data class Ready(
        val directory: SearchDirectory,
    ) : SearchDirectoryState
}

private enum class DirectoryGroup { PEOPLE, TAGS }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SearchFilterSheet(
    current: SearchFilters,
    directory: SearchDirectoryState,
    onApply: (SearchFilters) -> Unit,
    onClose: () -> Unit,
) {
    val colors = KladdeTheme.colors
    var draft by remember(current) { mutableStateOf(current) }
    var from by remember(current) {
        mutableStateOf(
            current.dates
                ?.from
                ?.toString()
                .orEmpty(),
        )
    }
    var through by remember(current) {
        mutableStateOf(
            current.dates
                ?.through
                ?.toString()
                .orEmpty(),
        )
    }
    var expanded by remember { mutableStateOf<DirectoryGroup?>(null) }
    var find by remember { mutableStateOf("") }
    val dates = remember(from, through) { parseSearchDates(from, through) }
    val tooMany = draft.personIds.size + draft.tagIds.size > 900
    val options = (directory as? SearchDirectoryState.Ready)?.directory
    val visible =
        remember(options, expanded, find) {
            val list =
                when (expanded) {
                    DirectoryGroup.PEOPLE -> options?.people
                    DirectoryGroup.TAGS -> options?.tags
                    null -> null
                }.orEmpty()
            val term = find.trim()
            if (term.isEmpty()) list else list.filter { it.label.contains(term, true) || it.detail?.contains(term, true) == true }
        }

    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.raisedPanel,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Text(
                stringResource(R.string.search_filters),
                Modifier.semantics { heading() },
                style = KladdeTheme.typography.section,
                color = colors.mainText,
            )
            Text(
                stringResource(R.string.search_filter_explanation),
                style = KladdeTheme.typography.secondary,
                color = colors.secondaryText,
                modifier = Modifier.padding(top = 3.dp, bottom = 8.dp),
            )
            LazyColumn(
                Modifier.fillMaxWidth().heightIn(max = 350.dp).testTag("search-filter-items"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item("dates") {
                    FilterHeading(R.string.search_dates)
                    OutlinedTextField(
                        from,
                        { if (it.length <= 10) from = it },
                        Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.search_from_date)) },
                        singleLine = true,
                        isError = dates.isFailure,
                    )
                    OutlinedTextField(
                        through,
                        { if (it.length <= 10) through = it },
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        label = { Text(stringResource(R.string.search_through_date)) },
                        singleLine = true,
                        isError = dates.isFailure,
                    )
                    if (dates.isFailure) {
                        Text(
                            stringResource(R.string.search_date_error),
                            color = colors.destructive,
                            style = KladdeTheme.typography.secondary,
                        )
                    }
                }
                for (group in DirectoryGroup.entries) {
                    val people = group == DirectoryGroup.PEOPLE
                    item(group.name) {
                        val groupName = stringResource(if (people) R.string.search_people else R.string.search_tags)
                        val selectedCount = if (people) draft.personIds.size else draft.tagIds.size
                        TextButton({
                            expanded = if (expanded == group) null else group
                            find = ""
                        }, Modifier.heightIn(min = 48.dp)) {
                            Text(
                                if (selectedCount == 0) {
                                    groupName
                                } else {
                                    stringResource(R.string.search_group_count, groupName, selectedCount)
                                },
                            )
                        }
                    }
                    if (expanded == group) {
                        item(group.name + "-input") {
                            if (directory is SearchDirectoryState.Ready) {
                                OutlinedTextField(
                                    find,
                                    { if (it.length <= 100) find = it },
                                    Modifier.fillMaxWidth(),
                                    label = { Text(stringResource(R.string.search_find_choice)) },
                                    singleLine = true,
                                )
                                if (visible.isEmpty()) {
                                    Text(
                                        stringResource(R.string.search_no_choices),
                                        style = KladdeTheme.typography.secondary,
                                    )
                                }
                            } else {
                                Text(
                                    stringResource(
                                        if (directory == SearchDirectoryState.Loading) {
                                            R.string.search_loading
                                        } else {
                                            R.string.search_directory_unavailable
                                        },
                                    ),
                                )
                            }
                        }
                        items(visible, key = { group.name + "-" + it.id }) { option ->
                            val selected = option.id in (if (people) draft.personIds else draft.tagIds)
                            SearchCheckboxRow(option.label, selected, option.detail?.takeUnless { it == option.label }) {
                                draft =
                                    if (people) {
                                        draft.copy(personIds = draft.personIds.toggled(option.id))
                                    } else {
                                        draft.copy(tagIds = draft.tagIds.toggled(option.id))
                                    }
                            }
                        }
                    }
                }
                item("moods-heading") { FilterHeading(R.string.search_moods) }
                items((1..5).toList(), key = { "mood-$it" }) { mood ->
                    SearchCheckboxRow(stringResource(moodLabelRes(mood)), mood in draft.moods) {
                        draft = draft.copy(moods = draft.moods.toggled(mood))
                    }
                }
                item("media-heading") { FilterHeading(R.string.search_media) }
                items(SearchMedia.entries, key = { "media-${it.name}" }) { kind ->
                    SearchCheckboxRow(stringResource(searchMediaLabel(kind)), kind in draft.media) {
                        draft = draft.toggleMedia(kind)
                    }
                }
                item("bookmark") {
                    SearchCheckboxRow(stringResource(R.string.search_bookmarks), draft.bookmarkedOnly) {
                        draft = draft.copy(bookmarkedOnly = !draft.bookmarkedOnly)
                    }
                }
            }
            if (tooMany) Text(stringResource(R.string.search_too_many), color = colors.destructive)
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClose, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_cancel)) }
                TextButton({ onApply(SearchFilters()) }, Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.search_clear_filters))
                }
                KladdePrimaryButton(
                    stringResource(R.string.action_apply),
                    { if (dates.isSuccess && !tooMany) onApply(draft.copy(dates = dates.getOrThrow())) },
                    enabled = dates.isSuccess && !tooMany,
                )
            }
        }
    }
}

@Composable
private fun FilterHeading(label: Int) {
    Text(
        stringResource(label),
        Modifier.padding(top = 7.dp, bottom = 3.dp).semantics { heading() },
        style = KladdeTheme.typography.rowTitle,
        color = KladdeTheme.colors.mainText,
    )
}

@Composable
private fun SearchCheckboxRow(
    label: String,
    checked: Boolean,
    detail: String? = null,
    toggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { toggle() })
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(checked, onCheckedChange = null)
        Column {
            Text(label, style = KladdeTheme.typography.body, color = KladdeTheme.colors.mainText)
            if (detail != null) Text(detail, style = KladdeTheme.typography.secondary, color = KladdeTheme.colors.secondaryText)
        }
    }
}

internal fun searchMediaLabel(kind: SearchMedia): Int =
    when (kind) {
        SearchMedia.ANY_ATTACHMENT -> R.string.search_any_attachment
        SearchMedia.IMAGE -> R.string.search_images
        SearchMedia.AUDIO -> R.string.search_audio
    }

private fun <T> Set<T>.toggled(value: T): Set<T> = if (value in this) this - value else this + value
