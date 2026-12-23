package com.kladde.app.detail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import com.kladde.app.entries.DraftStamp
import com.kladde.app.entries.PublishResult

@Composable
internal fun EntryEditConflictActions(
    conflict: PublishResult.EditConflict,
    stamp: DraftStamp,
    canReview: Boolean,
    canSaveAsNew: Boolean,
    onReview: (entryId: String) -> Unit,
    onSaveAsNew: (DraftStamp) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            stringResource(R.string.detail_edit_conflict),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            TextButton(onClick = { onReview(conflict.entryId) }, enabled = canReview) {
                Text(stringResource(R.string.detail_review_changes))
            }
            TextButton(onClick = { onSaveAsNew(stamp) }, enabled = canSaveAsNew) {
                Text(stringResource(R.string.detail_save_as_new))
            }
        }
    }
}
