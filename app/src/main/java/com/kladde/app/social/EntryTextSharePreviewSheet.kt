package com.kladde.app.social

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeTheme

internal class EntryTextShareHost(
    val isCurrent: () -> Boolean,
    val onConfirmed: suspend (revision: Int, text: String) -> Boolean,
)

@Composable
internal fun EntryTextSharePreviewSheet(
    preview: EntrySharePreview,
    onCancel: () -> Unit,
    onContinue: (EntrySharePreview.TextOnly) -> Unit,
) {
    KladdeChooserSheet(title = stringResource(R.string.social_preview_share), onCancel = onCancel) {
        val shown = preview as? EntrySharePreview.TextOnly
        if (shown == null) {
            Text(stringResource(R.string.social_share_unavailable))
            return@KladdeChooserSheet
        }
        Text(shown.text, style = KladdeTheme.typography.body)
        Text(
            stringResource(R.string.social_share_disclosure),
            style = KladdeTheme.typography.secondary,
            color = KladdeTheme.colors.secondaryText,
        )
        KladdePrimaryButton(
            label = stringResource(R.string.social_android_share_sheet),
            onClick = { onContinue(shown) },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
