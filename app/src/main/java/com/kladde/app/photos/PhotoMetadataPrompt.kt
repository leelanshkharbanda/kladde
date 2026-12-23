package com.kladde.app.photos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme
import com.kladde.app.entries.DraftPlace
import com.kladde.app.entries.EntryMoment
import com.kladde.app.feed.rememberFeedClock

internal data class PhotoMetadataSuggestion(
    val moment: EntryMoment? = null,
    val place: DraftPlace? = null,
    val momentUsesFallbackZone: Boolean = false,
) {
    val isEmpty: Boolean get() = moment == null && place == null
}

internal data class PhotoMetadataResolution(
    val autoApplyMoment: EntryMoment? = null,
    val prompt: PhotoMetadataSuggestion? = null,
)

internal fun resolvePhotoMetadata(
    currentMoment: EntryMoment,
    currentPlace: DraftPlace?,
    draftHasExistingContent: Boolean,
    hasPriorPhotos: Boolean,
    autoUsePhotoTimestamp: Boolean,
    extracted: PhotoMetadata,
    manualTime: Boolean = false,
    manualPlace: Boolean = false,
): PhotoMetadataResolution {
    val candidateMoment = extracted.moment?.takeIf { !manualTime && !hasPriorPhotos && it != currentMoment }
    val autoMoment =
        candidateMoment?.takeIf {
            autoUsePhotoTimestamp && !draftHasExistingContent && !extracted.momentUsesFallbackZone
        }
    val promptMoment = candidateMoment?.takeIf { autoMoment == null }
    val promptPlace = extracted.place?.takeIf { !manualPlace && currentPlace == null }
    val prompt =
        PhotoMetadataSuggestion(
            promptMoment,
            promptPlace,
            promptMoment != null && extracted.momentUsesFallbackZone,
        ).takeUnless { it.isEmpty }
    return PhotoMetadataResolution(autoApplyMoment = autoMoment, prompt = prompt)
}

internal fun mergeMetadataSuggestion(
    existing: PhotoMetadataSuggestion?,
    incoming: PhotoMetadataSuggestion?,
): PhotoMetadataSuggestion? {
    if (existing == null) return incoming
    if (incoming == null) return existing
    return PhotoMetadataSuggestion(
        moment = existing.moment ?: incoming.moment,
        place = existing.place ?: incoming.place,
        momentUsesFallbackZone = if (existing.moment != null) existing.momentUsesFallbackZone else incoming.momentUsesFallbackZone,
    ).takeUnless { it.isEmpty }
}

@Composable
internal fun PhotoMetadataDialog(
    suggestion: PhotoMetadataSuggestion,
    use24Hours: Boolean?,
    onUseMoment: (EntryMoment) -> Unit,
    onDismissMoment: () -> Unit,
    onUsePlace: (DraftPlace) -> Unit,
    onDismissPlace: () -> Unit,
    onDismissAll: () -> Unit,
) {
    val clock = rememberFeedClock(use24Hours)
    AlertDialog(
        onDismissRequest = onDismissAll,
        title = { Text(stringResource(R.string.photo_metadata_title)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                suggestion.moment?.let { moment ->
                    val label = stringResource(R.string.composer_moment, clock.date(moment.localDay), clock.time(moment.minute))
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (suggestion.momentUsesFallbackZone) {
                                stringResource(R.string.placement_photo_time_without_zone, label, moment.zoneId)
                            } else {
                                stringResource(R.string.photo_metadata_time_message, label)
                            },
                            style = KladdeTheme.typography.body,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onUseMoment(moment) }) {
                                Text(stringResource(R.string.photo_metadata_use_time))
                            }
                            TextButton(onClick = onDismissMoment) {
                                Text(stringResource(R.string.photo_metadata_keep_time))
                            }
                        }
                    }
                }
                suggestion.place?.let { place ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            stringResource(R.string.photo_metadata_place_message),
                            style = KladdeTheme.typography.body,
                        )
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onUsePlace(place) }) {
                                Text(stringResource(R.string.photo_metadata_use_place))
                            }
                            TextButton(onClick = onDismissPlace) {
                                Text(stringResource(R.string.photo_metadata_skip_place))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissAll) {
                Text(stringResource(R.string.action_close))
            }
        },
    )
}
