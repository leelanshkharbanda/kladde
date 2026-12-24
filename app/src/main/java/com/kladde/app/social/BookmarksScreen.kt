package com.kladde.app.social

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeEmptyState
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.SheetHeader
import com.kladde.app.feed.rememberFeedClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow

@Composable
internal fun BookmarksScreen(
    bookmarks: Flow<List<EntryEntity>>,
    onClose: () -> Unit,
    onOpenEntry: (String) -> Unit,
    use24Hours: Boolean? = null,
): Unit =
    key(bookmarks) {
        var attempt by remember { mutableIntStateOf(0) }
        val result by key(attempt) {
            produceState<Result<List<EntryEntity>>?>(null) {
                try {
                    bookmarks.collect { value = Result.success(it) }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    value = Result.failure(failure)
                }
            }
        }
        val rows = result?.getOrNull()
        val clock = rememberFeedClock(use24Hours)
        val colors = KladdeTheme.colors
        val type = KladdeTheme.typography
        Column(
            Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = KladdeSpacing.maxContentWidth).fillMaxSize()) {
                SheetHeader(
                    stringResource(R.string.social_bookmarks),
                    onClose,
                    closeLabel = stringResource(R.string.action_back),
                )
                LazyColumn(contentPadding = PaddingValues(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp)) {
                    when {
                        result == null -> {
                            item {
                                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        }

                        rows == null -> {
                            item {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(stringResource(R.string.social_bookmarks_failed), color = colors.mainText)
                                    KladdeSecondaryButton(stringResource(R.string.action_retry), { attempt++ })
                                }
                            }
                        }

                        rows.isEmpty() -> {
                            item {
                                KladdeEmptyState(
                                    title = stringResource(R.string.social_bookmarks_empty),
                                    body = stringResource(R.string.social_bookmarks_empty_hint),
                                )
                            }
                        }

                        else -> {
                            items(rows, key = EntryEntity::id) { row ->
                                Column {
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = KladdeSpacing.minTouchTarget)
                                            .clickable(
                                                role = Role.Button,
                                                onClickLabel = stringResource(R.string.feed_open_entry),
                                            ) { onOpenEntry(row.id) }
                                            .padding(vertical = 12.dp, horizontal = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                row.body.ifBlank { stringResource(R.string.social_entry_without_text) },
                                                style = type.body,
                                                color = colors.mainText,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                stringResource(
                                                    R.string.detail_time_and_zone,
                                                    clock.date(row.localDay),
                                                    clock.time(row.minute),
                                                ),
                                                style = type.monoMeta,
                                                color = colors.secondaryText,
                                            )
                                        }
                                        DesignGlyph(DesignIcon.Chevron, size = 14.dp, color = colors.secondaryText)
                                    }
                                    KladdeHairline()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
