package com.kladde.app.feed

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FeedHistoryActions(
    onNewer: () -> Unit,
    onLatest: () -> Unit,
    enabled: Boolean,
    latestMark: (@Composable () -> Unit)? = null,
) {
    FlowRow(
        Modifier.padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        KladdeSecondaryButton(stringResource(R.string.feed_load_newer), onNewer, enabled = enabled)
        TextButton(onLatest, Modifier.heightIn(min = KladdeSpacing.minTouchTarget), enabled = enabled) {
            latestMark?.invoke()
            Text(
                stringResource(R.string.feed_back_to_latest),
                Modifier.padding(start = if (latestMark != null) 6.dp else 0.dp),
                style = KladdeTheme.typography.rowTitle,
                color = if (enabled) KladdeTheme.colors.accent else KladdeTheme.colors.secondaryText,
            )
        }
    }
}
