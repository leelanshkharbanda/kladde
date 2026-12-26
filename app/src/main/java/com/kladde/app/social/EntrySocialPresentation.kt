package com.kladde.app.social

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.EntryEntity
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.feed.rememberFeedClock

@Composable
internal fun EntryBookmarkMenuItem(
    entry: EntryEntity,
    enabled: Boolean,
    onSet: (String, Boolean) -> Unit,
) {
    val bookmarked = entry.bookmarkedMs != null
    DropdownMenuItem(
        text = { Text(bookmarkLabel(bookmarked)) },
        leadingIcon = { BookmarkGlyph(bookmarked) },
        enabled = enabled,
        onClick = { onSet(entry.id, !bookmarked) },
    )
}

@Composable
internal fun EntryBookmarkAction(
    entry: EntryEntity,
    enabled: Boolean,
    onSet: (String, Boolean) -> Unit,
) {
    val bookmarked = entry.bookmarkedMs != null
    TextButton(
        onClick = { onSet(entry.id, !bookmarked) },
        enabled = enabled,
        modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            BookmarkGlyph(bookmarked)
            Text(
                bookmarkLabel(bookmarked),
                style = KladdeTheme.typography.secondary,
                color = KladdeTheme.colors.secondaryText,
            )
        }
    }
}

@Composable
private fun BookmarkGlyph(bookmarked: Boolean) {
    DesignGlyph(
        if (bookmarked) DesignIcon.BookmarkFilled else DesignIcon.Bookmark,
        size = 16.dp,
        color = if (bookmarked) KladdeTheme.colors.mainText else KladdeTheme.colors.secondaryText,
    )
}

@Composable
private fun bookmarkLabel(bookmarked: Boolean) =
    stringResource(
        if (bookmarked) R.string.social_remove_bookmark else R.string.social_bookmark,
    )

@Composable
internal fun EntryThread(
    thread: ReplyThread,
    use24Hours: Boolean?,
    enabled: Boolean,
    onOpenEntry: (String) -> Unit,
) {
    val clock = rememberFeedClock(use24Hours)
    val colors = KladdeTheme.colors
    val type = KladdeTheme.typography

    @Composable
    fun Line(entry: EntryEntity) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(min = KladdeSpacing.minTouchTarget)
                .clickable(enabled = enabled, role = Role.Button) { onOpenEntry(entry.id) }
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                stringResource(R.string.detail_time_and_zone, clock.date(entry.localDay), clock.time(entry.minute)),
                style = type.monoMeta,
                color = colors.secondaryText,
            )
            Text(
                entry.body.ifBlank { stringResource(R.string.social_entry_without_text) },
                style = type.body,
                color = colors.mainText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    val quote = thread.quote
    if (quote != null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.social_original_entry),
                Modifier.semantics { heading() },
                style = type.rowTitle,
                color = colors.secondaryText,
            )
            Line(quote)
        }
    } else if (thread.replies.isNotEmpty()) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                stringResource(R.string.social_replies),
                Modifier.semantics { heading() },
                style = type.rowTitle,
                color = colors.secondaryText,
            )
            thread.replies.forEach { reply -> key(reply.id) { Line(reply) } }
        }
    }
}
