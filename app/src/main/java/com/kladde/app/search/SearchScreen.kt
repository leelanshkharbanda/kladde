package com.kladde.app.search

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.moodLabelRes
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal data class SearchActions(
    val openEntry: (String) -> Unit,
    val openPerson: (String) -> Unit,
    val openTag: (String) -> Unit,
    val openRecording: (entryId: String, mediaId: String) -> Unit,
    val close: () -> Unit,
)

internal data class SearchRead(
    val request: SearchRequest,
    val result: SearchResult? = null,
    val failed: Boolean = false,
    val placeMatches: SearchPlaceMatches? = null,
) {
    fun showControls(position: SearchPosition): Boolean = result != null || failed || position == SearchPosition()

    fun singleWordChoices(): List<String> =
        if (!failed && placeMatches?.rows.isNullOrEmpty() && result is SearchResult.Filtered && result.hasEntries &&
            result.matches.isEmpty()
        ) {
            request.singleWordChoices()
        } else {
            emptyList()
        }
}

@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class, ExperimentalLayoutApi::class)
@Composable
internal fun SearchScreen(
    repository: SearchRepository,
    state: SearchUiState,
    actions: SearchActions,
    modifier: Modifier = Modifier,
) {
    val unlocked by state.unlocked.collectAsState()
    if (!unlocked) return
    val colors = KladdeTheme.colors
    val request by state.requests.collectAsState()
    val directory = searchDirectoryState(repository)
    var retry by remember { mutableIntStateOf(0) }
    val readings =
        remember(repository, state, retry) {
            state.requests
                .debounce { req -> if (req.query.isBlank()) 0L else 150L }
                .flatMapLatest { requested ->
                    repository
                        .observe(requested)
                        .flatMapLatest { result ->
                            if (requested.filters.activeCount == 0 && requested.query.isNotBlank() &&
                                result is SearchResult.Filtered && result.hasEntries && result.matches.isEmpty()
                            ) {
                                repository
                                    .observePlaceNames(requested.query)
                                    .map { names -> SearchRead(requested, result, placeMatches = names) }
                                    .onStart { emit(SearchRead(requested)) }
                            } else {
                                flowOf(SearchRead(requested, result))
                            }
                        }.onStart { emit(SearchRead(requested)) }
                        .catch { emit(SearchRead(requested, failed = true)) }
                }.buffer(Channel.RENDEZVOUS)
        }
    val current by readings.collectAsState(initial = SearchRead(request))
    val read = current.takeIf { it.request == request } ?: SearchRead(request)
    val result = read.result
    val namedMatches = read.placeMatches
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    var showFilters by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        state.leavingSearch()
        actions.close()
    }

    LaunchedEffect(requester, state) {
        if (state.takeInitialFocus()) {
            requester.requestFocus()
            keyboard?.show()
        }
    }
    Box(
        modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize().padding(horizontal = 16.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                val back = stringResource(R.string.action_back)
                IconButton(onClick = close, modifier = Modifier.size(48.dp).semantics { contentDescription = back }) {
                    DesignGlyph(DesignIcon.Close, size = 19.dp, color = colors.secondaryText)
                }
                Text(
                    stringResource(R.string.search_title),
                    Modifier.semantics { heading() },
                    style = KladdeTheme.typography.section,
                    color = colors.mainText,
                )
            }
            SearchField(request.query, state::query, requester, { keyboard?.hide() })
            val controls: @Composable () -> Unit = {
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 3.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    KladdeSecondaryButton(
                        searchFilterLabel(request.filters.activeCount),
                        {
                            keyboard?.hide()
                            showFilters = true
                        },
                    )
                    if (request.filters.activeCount > 0) {
                        TextButton({ state.filters(SearchFilters()) }, Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.search_clear_filters))
                        }
                    }
                    if (state.canRestoreOriginalQuery(request)) {
                        TextButton(
                            onClick = { state.restoreOriginalQuery(request) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.search_restore_original_query)) }
                    }
                }
                SearchAppliedFilters(request.filters, (directory as? SearchDirectoryState.Ready)?.directory, state::filters)
                if (result !is SearchResult.InvalidQuery && request.query.isNotBlank() && result != null) {
                    DirectoryShortcuts(
                        request.query,
                        (directory as? SearchDirectoryState.Ready)?.directory,
                        actions.openPerson,
                        actions.openTag,
                    )
                }
            }
            if (result != null && result.matches.isNotEmpty()) {
                SearchResultList(repository, state, request, result.matches, actions, Modifier.weight(1f)) {
                    controls()
                    SearchSectionHeading(
                        pluralStringResource(R.plurals.search_journal_entry_count, result.matches.size, result.matches.size),
                    )
                }
            } else {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    if (read.showControls(state.position(request))) controls()
                    when {
                        read.failed -> {
                            Column {
                                SearchStatus(R.string.search_failed)
                                KladdeSecondaryButton(stringResource(R.string.action_retry), { retry++ })
                            }
                        }

                        result == null -> {
                            SearchStatus(R.string.search_loading)
                        }

                        result is SearchResult.InvalidQuery -> {
                            SearchStatus(searchErrorLabel(result.reason))
                        }

                        !result.hasEntries -> {
                            SearchStatus(R.string.search_no_entries)
                        }

                        namedMatches != null && namedMatches.rows.isNotEmpty() -> {
                            SearchSavedPlaceNames(namedMatches, actions.openEntry)
                        }

                        else -> {
                            val words = remember(read) { read.singleWordChoices() }
                            if (words.isEmpty()) {
                                SearchStatus(R.string.search_no_matches)
                            } else {
                                SearchStatus(R.string.search_no_matches, Modifier.padding(top = 18.dp))
                                SearchSingleWordRecovery(words) { word ->
                                    keyboard?.hide()
                                    state.trySingleWord(request, word)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFilters) {
        SearchFilterSheet(request.filters, directory, onApply = {
            state.filters(it)
            showFilters = false
        }, onClose = { showFilters = false })
    }
}

@Composable
internal fun searchDirectoryState(repository: SearchRepository): SearchDirectoryState {
    val directories =
        remember(repository) {
            repository
                .observeDirectory()
                .map<SearchDirectory, SearchDirectoryState> { SearchDirectoryState.Ready(it) }
                .catch { emit(SearchDirectoryState.Unavailable) }
        }
    val current by directories.collectAsState(initial = SearchDirectoryState.Loading)
    return current
}

@Composable
internal fun searchFilterLabel(activeCount: Int): String =
    if (activeCount == 0) {
        stringResource(R.string.search_filters)
    } else {
        stringResource(R.string.search_active_filters, activeCount)
    }

@Composable
private fun SearchField(
    query: String,
    change: (String) -> Unit,
    requester: FocusRequester,
    onSearch: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val label = stringResource(R.string.search_hint)
    val clear = stringResource(R.string.search_clear_query)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(19.dp),
        color = colors.raisedPanel,
        border = BorderStroke(.5.dp, colors.hairline),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 13.dp, end = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DesignGlyph(DesignIcon.Search, size = 17.dp, color = colors.secondaryText)
            BasicTextField(
                value = query,
                onValueChange = change,
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                textStyle = KladdeTheme.typography.body.copy(color = colors.mainText),
                modifier = Modifier.weight(1f).focusRequester(requester).semantics { contentDescription = label },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
                keyboardActions = KeyboardActions(onSearch = { onSearch() }),
                decorationBox = { input ->
                    Box(Modifier.padding(vertical = 10.dp)) {
                        if (query.isEmpty()) {
                            Text(label, style = KladdeTheme.typography.body, color = colors.secondaryText)
                        }
                        input()
                    }
                },
            )
            if (query.isNotEmpty()) {
                IconButton({ change("") }, Modifier.size(48.dp).semantics { contentDescription = clear }) {
                    DesignGlyph(DesignIcon.Close, size = 16.dp, color = colors.secondaryText)
                }
            }
        }
    }
}

@Composable
private fun SearchStatus(
    label: Int,
    modifier: Modifier = Modifier.padding(vertical = 18.dp),
) {
    Text(
        stringResource(label),
        modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = KladdeTheme.typography.body,
        color = KladdeTheme.colors.secondaryText,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchSingleWordRecovery(
    words: List<String>,
    choose: (String) -> Unit,
) {
    SearchSectionHeading(stringResource(R.string.search_try_one_word))
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        words.forEach { word ->
            TextButton({ choose(word) }, Modifier.heightIn(min = 48.dp)) {
                Text(word)
            }
        }
    }
}

@Composable
private fun SearchSectionHeading(label: String) {
    Text(
        label,
        Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() },
        style = KladdeTheme.typography.rowTitle,
        color = KladdeTheme.colors.mainText,
    )
}

@Composable
private fun SearchSavedPlaceNames(
    matches: SearchPlaceMatches,
    onOpenEntry: (String) -> Unit,
) {
    SearchSectionHeading(stringResource(R.string.search_saved_place_names))
    val colors = KladdeTheme.colors
    val locale = LocalConfiguration.current.locales[0]
    val format = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    val openLabel = stringResource(R.string.feed_open_entry)
    matches.rows.forEach { row ->
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = openLabel) {
                    onOpenEntry(row.entryId)
                }.padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(row.label, style = KladdeTheme.typography.rowTitle, color = colors.mainText)
            Text(row.day.format(format), style = KladdeTheme.typography.chip, color = colors.secondaryText)
        }
        KladdeHairline()
    }
    if (matches.hasMore) {
        Text(
            stringResource(R.string.search_saved_place_more, matches.rows.size),
            Modifier.padding(vertical = 8.dp),
            style = KladdeTheme.typography.secondary,
            color = colors.secondaryText,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DirectoryShortcuts(
    query: String,
    directory: SearchDirectory?,
    onPerson: (String) -> Unit,
    onTag: (String) -> Unit,
) {
    val term = query.trim().trimStart('@', '#')
    if (directory == null || term.isEmpty()) return
    val people =
        remember(term, directory) {
            directory.people
                .asSequence()
                .filter { it.label.contains(term, true) || it.detail?.contains(term, true) == true }
                .take(3)
                .toList()
        }
    val tags =
        remember(term, directory) {
            directory.tags
                .asSequence()
                .filter { it.label.contains(term, true) }
                .take(3)
                .toList()
        }
    if (people.isEmpty() && tags.isEmpty()) return
    SearchSectionHeading(stringResource(R.string.search_directory_matches))
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        people.forEach {
            TextButton({ onPerson(it.id) }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.search_open_person, it.personDisplay()))
            }
        }
        tags.forEach {
            TextButton({ onTag(it.id) }, Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.search_open_tag, it.label))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchAppliedFilters(
    filters: SearchFilters,
    directory: SearchDirectory?,
    update: (SearchFilters) -> Unit,
) {
    if (filters.activeCount == 0) return
    val people = remember(directory) { directory?.people?.associateBy(SearchFacetOption::id).orEmpty() }
    val tags = remember(directory) { directory?.tags?.associateBy(SearchFacetOption::id).orEmpty() }
    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    FlowRow(
        Modifier.fillMaxWidth().heightIn(max = 112.dp).verticalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        filters.dates?.let { dates ->
            val from = dates.from?.format(dateFormatter)
            val through = dates.through?.format(dateFormatter)
            val label =
                when {
                    from != null && dates.from == dates.through -> from
                    from != null && through != null -> stringResource(R.string.search_dates_span, from, through)
                    from != null -> stringResource(R.string.search_from_applied, from)
                    else -> stringResource(R.string.search_through_applied, checkNotNull(through))
                }
            RemoveSearchChip(label) { update(filters.copy(dates = null)) }
        }
        filters.personIds.forEach { id ->
            RemoveSearchChip(people[id]?.personDisplay() ?: stringResource(R.string.search_people)) {
                update(
                    filters.copy(
                        personIds =
                            filters.personIds - id,
                    ),
                )
            }
        }
        filters.tagIds.forEach { id ->
            RemoveSearchChip(tags[id]?.label ?: stringResource(R.string.search_tags)) { update(filters.copy(tagIds = filters.tagIds - id)) }
        }
        filters.moods.sorted().forEach { mood ->
            RemoveSearchChip(stringResource(moodLabelRes(mood))) { update(filters.copy(moods = filters.moods - mood)) }
        }
        if (filters.bookmarkedOnly) {
            RemoveSearchChip(stringResource(R.string.search_bookmarks)) { update(filters.copy(bookmarkedOnly = false)) }
        }
        filters.media.forEach { kind ->
            RemoveSearchChip(stringResource(searchMediaLabel(kind))) { update(filters.copy(media = filters.media - kind)) }
        }
    }
}

@Composable
private fun RemoveSearchChip(
    label: String,
    remove: () -> Unit,
) {
    val action = stringResource(R.string.search_remove_filter, label)
    TextButton(remove, Modifier.heightIn(min = 48.dp).semantics { contentDescription = action }) {
        Text("× $label")
    }
}

private fun searchErrorLabel(reason: SearchInputError): Int =
    when (reason) {
        SearchInputError.NO_SEARCHABLE_TEXT -> R.string.search_type_words
        SearchInputError.TEXT_TOO_LONG -> R.string.search_query_long
        SearchInputError.TOO_MANY_SELECTIONS -> R.string.search_too_many
    }

private fun SearchFacetOption.personDisplay(): String =
    detail?.takeUnless { it.equals(label, ignoreCase = true) }?.let { "$label (@$it)" } ?: label
