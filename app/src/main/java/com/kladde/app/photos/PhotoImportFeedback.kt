package com.kladde.app.photos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeTheme

@Composable
internal fun PhotoImportFeedback(
    rejected: Map<Int, PhotoRejection>,
    someAttached: Boolean,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Column(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(if (someAttached) R.string.photo_import_partial else R.string.photo_import_none))
            rejected.forEach { (ordinal, reason) ->
                val label =
                    when (reason) {
                        PhotoRejection.INVALID_IMAGE -> R.string.photo_import_invalid
                        PhotoRejection.TOO_LARGE -> R.string.photo_import_too_large
                        PhotoRejection.STORAGE_UNAVAILABLE -> R.string.photo_import_storage_unavailable
                        PhotoRejection.SOURCE_UNAVAILABLE, PhotoRejection.DRAFT_CLOSED -> R.string.photo_import_source_unavailable
                    }
                Text(stringResource(label, ordinal))
            }
            Text(
                stringResource(R.string.photo_import_retry_hint, stringResource(R.string.composer_library)),
                style = KladdeTheme.typography.secondary,
                color = KladdeTheme.colors.secondaryText,
            )
        }
        TextButton(onClick = onDismiss) { Text(stringResource(R.string.composer_dismiss)) }
    }
}
