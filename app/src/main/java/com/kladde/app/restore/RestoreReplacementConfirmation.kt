package com.kladde.app.restore

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeScreenSurface
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme

@Composable
internal fun RestoreReplacementConfirmation(
    firstJournal: Boolean,
    running: Boolean,
    result: ReplacementResult?,
    onConfirm: () -> Unit,
    backUpFirst: (() -> Unit)?,
    onBack: () -> Unit,
) {
    val colors = KladdeTheme.colors
    val title = if (firstJournal) R.string.restore_install_confirm_new else R.string.restore_install_confirm_replace
    KladdeScreenSurface {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = KladdeSpacing.screenGutter, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(title),
                Modifier.semantics { heading() },
                color = colors.mainText,
                style = KladdeTheme.typography.hero,
            )
            Text(stringResource(R.string.restore_install_confirm_body), color = colors.secondaryText)
            if (!firstJournal) Text(stringResource(R.string.restore_install_warning), color = colors.mainText)
            if (running) LinearProgressIndicator(Modifier.fillMaxWidth())
            val status =
                when (result) {
                    ReplacementResult.NOT_APPLIED -> R.string.restore_install_unchanged
                    ReplacementResult.SELECTED_AWAITING_COLD_OPEN -> R.string.restore_install_unlock_to_verify
                    ReplacementResult.NEEDS_RECOVERY -> R.string.restore_install_check_selection
                    null -> if (running) R.string.restore_install_preparing else null
                }
            if (status != null) Text(stringResource(status), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            if (!running && result == null) {
                KladdePrimaryButton(label = stringResource(title), onClick = onConfirm)
            }
            if (!running && !firstJournal && backUpFirst != null) {
                KladdeSecondaryButton(stringResource(R.string.restore_install_backup_first), backUpFirst)
            }
            if (!running) {
                KladdeSecondaryButton(
                    stringResource(if (result == null) R.string.action_cancel else R.string.action_close),
                    onBack,
                )
            }
        }
    }
}
