package com.kladde.app.maps

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.NamedPlaceRow
import com.kladde.app.design.KladdeHairline
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

internal sealed interface NamedPlacesLoad {
    data object Loading : NamedPlacesLoad

    data object Failed : NamedPlacesLoad

    data class Ready(
        val page: NamedPlacePage,
    ) : NamedPlacesLoad
}

internal fun LazyListScope.namedPlaceItems(
    load: NamedPlacesLoad,
    previousPages: Int,
    onOpenEntry: ((String) -> Unit)?,
    onRetry: () -> Unit,
    onNext: (NamedPlaceCursor) -> Unit,
    onPrevious: () -> Unit,
    onFirst: () -> Unit,
) {
    if (load != NamedPlacesLoad.Loading) {
        item("named-places-heading") {
            Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter, vertical = 8.dp)) {
                Text(
                    stringResource(R.string.maps_saved_names),
                    Modifier.semantics { heading() },
                    style = KladdeTheme.typography.section,
                    color = KladdeTheme.colors.mainText,
                )
                Text(
                    stringResource(R.string.maps_no_pin),
                    style = KladdeTheme.typography.secondary,
                    color = KladdeTheme.colors.secondaryText,
                )
            }
        }
    }
    when (load) {
        NamedPlacesLoad.Loading -> {
            item("named-places-loading") { NamedPlacesMessage(R.string.maps_loading) }
        }

        NamedPlacesLoad.Failed -> {
            item("named-places-error") {
                Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter)) {
                    Text(
                        stringResource(R.string.maps_read_failed),
                        Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = KladdeTheme.colors.secondaryText,
                        style = KladdeTheme.typography.secondary,
                    )
                    TextButton(onRetry, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_retry)) }
                }
            }
        }

        is NamedPlacesLoad.Ready -> {
            items(load.page.rows, key = { "named-place:${it.entryId}" }) { row -> NamedPlaceItem(row, onOpenEntry) }
            if (load.page.rows.isEmpty()) item("named-places-empty-page") { NamedPlacesMessage(R.string.maps_names_empty_page) }
            if (previousPages > 0 || load.page.next != null) {
                item("named-places-page") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter, vertical = 4.dp)) {
                        Text(
                            stringResource(R.string.maps_names_page, previousPages + 1),
                            style = KladdeTheme.typography.chip,
                            color = KladdeTheme.colors.secondaryText,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (previousPages > 0) {
                                TextButton(onPrevious, Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.maps_names_previous))
                                }
                                if (previousPages > 1) {
                                    TextButton(onFirst, Modifier.heightIn(min = 48.dp)) {
                                        Text(stringResource(R.string.maps_names_first))
                                    }
                                }
                            }
                            load.page.next?.let { next ->
                                TextButton({ onNext(next) }, Modifier.heightIn(min = 48.dp)) {
                                    Text(stringResource(R.string.maps_names_next))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NamedPlacesMessage(label: Int) {
    Text(
        stringResource(label),
        Modifier
            .padding(horizontal = KladdeSpacing.screenGutter, vertical = 6.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = KladdeTheme.typography.secondary,
        color = KladdeTheme.colors.secondaryText,
    )
}

@Composable
private fun NamedPlaceItem(
    row: NamedPlaceRow,
    onOpenEntry: ((String) -> Unit)?,
) {
    val locale = LocalConfiguration.current.locales[0]
    val date =
        remember(row.localDay, locale) {
            LocalDate.parse(row.localDay).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        }
    val open =
        if (onOpenEntry == null) {
            Modifier
        } else {
            Modifier.clickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.feed_open_entry),
            ) { onOpenEntry(row.entryId) }
        }
    Column(Modifier.fillMaxWidth().padding(horizontal = KladdeSpacing.screenGutter)) {
        Column(
            Modifier
                .fillMaxWidth()
                .then(open)
                .heightIn(min = 48.dp)
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(row.label, style = KladdeTheme.typography.rowTitle, color = KladdeTheme.colors.mainText)
            Text(date, style = KladdeTheme.typography.chip, color = KladdeTheme.colors.secondaryText)
        }
        KladdeHairline()
    }
}
