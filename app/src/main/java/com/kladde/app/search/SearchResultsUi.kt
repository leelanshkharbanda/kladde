package com.kladde.app.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun SearchResultList(
    repository: SearchRepository,
    state: SearchUiState,
    request: SearchRequest,
    rows: List<SearchMatch>,
    actions: SearchActions,
    modifier: Modifier = Modifier,
    header: @Composable () -> Unit,
) {
    val list =
        remember(state, request) {
            val position = state.position(request)
            LazyListState(position.index, position.offset)
        }
    var excerpts by remember(request) { mutableStateOf(emptyMap<String, List<SearchExcerpt>>()) }

    LaunchedEffect(list) {
        snapshotFlow { SearchPosition(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }.collect {
            state.position(request, it)
        }
    }
    LaunchedEffect(repository, list, rows) {
        snapshotFlow {
            list.layoutInfo.visibleItemsInfo
                .mapNotNull { item ->
                    // The stable controls item occupies index zero; only real entry keys may request excerpts.
                    rows.getOrNull(item.index - 1)?.takeIf { it.entryId == item.key }
                }.take(32)
        }.collectLatest { visible ->
            val ids = visible.mapTo(mutableSetOf(), SearchMatch::entryId)
            excerpts = excerpts.filterKeys { it in ids }
            repository.observeViewport(request.query, visible).catch { emit(emptyMap()) }.collect { excerpts = it }
        }
    }

    val locale = LocalConfiguration.current.locales[0]
    val dateFormatter = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale) }
    LazyColumn(state = list, modifier = modifier.fillMaxWidth()) {
        item("search-controls") { Column { header() } }
        items(rows, key = SearchMatch::entryId, contentType = { "search-result" }) { row ->
            SearchResultRow(row, excerpts[row.entryId].orEmpty(), dateFormatter, actions)
        }
    }
}

@Composable
private fun SearchResultRow(
    row: SearchMatch,
    excerpts: List<SearchExcerpt>,
    dateFormatter: DateTimeFormatter,
    actions: SearchActions,
) {
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography
    val date = remember(dateFormatter, row.day) { row.day.format(dateFormatter) }
    val body = excerpts.firstOrNull { it.source == SearchExcerptSource.Body }
    val sources = excerpts.filterNot { it.source == SearchExcerptSource.Body }
    val openLabel = stringResource(R.string.feed_open_entry)
    val openEntry = { actions.openEntry(row.entryId) }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = openLabel, onClick = openEntry)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(date, style = type.chip, color = colors.secondaryText)
            if (body != null) {
                SearchExcerptText(body, minLines = 2)
            } else if (sources.isNotEmpty()) {
                SearchExcerptText(sources.first())
            } else {
                Text(
                    stringResource(R.string.search_entry_hint),
                    style = type.body,
                    color = colors.secondaryText,
                    minLines = 2,
                )
            }
        }
        sources.forEachIndexed { index, excerpt ->
            val target =
                when (val source = excerpt.source) {
                    SearchExcerptSource.Body -> return@forEachIndexed
                    is SearchExcerptSource.Person -> ({ actions.openPerson(source.personId) })
                    is SearchExcerptSource.Tag -> ({ actions.openTag(source.tagId) })
                    is SearchExcerptSource.Recording -> ({ actions.openRecording(row.entryId, source.mediaId) })
                }
            val label =
                stringResource(
                    when (excerpt.source) {
                        SearchExcerptSource.Body -> R.string.feed_open_entry
                        is SearchExcerptSource.Person -> R.string.search_person_match
                        is SearchExcerptSource.Tag -> R.string.search_tag_match
                        is SearchExcerptSource.Recording -> R.string.search_transcript_match
                    },
                )
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, top = 3.dp)) {
                // A source-only first hit already shares the primary date/entry target above.
                // Further excerpts and their explicit source actions remain independent touch targets.
                if (body != null || index != 0) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button, onClickLabel = openLabel, onClick = openEntry)
                            .padding(vertical = 4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) { SearchExcerptText(excerpt) }
                }
                TextButton(target, Modifier.heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 0.dp)) {
                    Text(label, style = type.chip, color = colors.accentInk)
                }
            }
        }
        HorizontalDivider(Modifier.padding(top = 7.dp), thickness = .5.dp, color = colors.hairline)
    }
}

@Composable
private fun SearchExcerptText(
    excerpt: SearchExcerpt,
    minLines: Int = 1,
) {
    val accent = KladdeTheme.colors.accent
    val content =
        remember(excerpt, accent) {
            buildAnnotatedString {
                if (excerpt.leadingOmitted) append("…")
                val prefix = if (excerpt.leadingOmitted) 1 else 0
                append(excerpt.text)
                for (span in excerpt.highlights) {
                    addStyle(SpanStyle(color = accent, fontWeight = FontWeight.SemiBold), prefix + span.start, prefix + span.endExclusive)
                }
                if (excerpt.trailingOmitted) append("…")
            }
        }
    Text(
        content,
        style = KladdeTheme.typography.body,
        color = KladdeTheme.colors.mainText,
        minLines = minLines,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
}
