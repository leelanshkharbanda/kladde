package com.kladde.app.restore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeTheme
import com.kladde.app.importer.RestorePreview

@Composable
internal fun RestoreCompletionDialog(
    summary: RestorePreview,
    onClose: () -> Unit,
) {
    val colors = KladdeTheme.colors
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.restore_install_finished), Modifier.semantics { heading() }) },
        text = {
            Column(
                Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val counts =
                    listOf(
                        R.plurals.restore_inspect_entries to summary.entries,
                        R.plurals.restore_inspect_drafts to summary.drafts,
                        R.plurals.restore_inspect_people to summary.people,
                        R.plurals.restore_inspect_notes to summary.notes,
                        R.plurals.restore_inspect_tags to summary.tags,
                        R.plurals.restore_inspect_originals to summary.originals,
                    )
                for ((label, count) in counts) Text(pluralStringResource(label, count, count))
                Text(stringResource(R.string.restore_install_reenable), color = colors.secondaryText)
            }
        },
        confirmButton = { KladdePrimaryButton(stringResource(R.string.action_close), onClose) },
        containerColor = colors.canvas,
    )
}
