package com.kladde.app.social

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.FloatingPanel
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.notebookDotGrid
import com.kladde.app.detail.DetailHeading
import com.kladde.app.entries.EntriesRepository
import kotlinx.coroutines.CancellationException

private sealed interface ReplyRoot {
    data object Loading : ReplyRoot

    data object Missing : ReplyRoot

    data object Failed : ReplyRoot

    data class Ready(
        val body: String,
    ) : ReplyRoot
}

@Composable
internal fun EntryReplyScreen(
    rootId: String,
    entries: EntriesRepository,
    onClose: () -> Unit,
    composer: @Composable (availableHeight: Dp) -> Unit,
): Unit =
    key(entries, rootId) {
        var attempt by remember { mutableIntStateOf(0) }
        val root by key(attempt) {
            produceState<ReplyRoot>(ReplyRoot.Loading) {
                try {
                    entries.observeEntry(rootId).collect { saved ->
                        value = saved?.takeIf { it.parentId == null }?.let { ReplyRoot.Ready(it.body) } ?: ReplyRoot.Missing
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    value = ReplyRoot.Failed
                }
            }
        }
        BackHandler(onBack = onClose)
        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .background(KladdeTheme.colors.canvas)
                .notebookDotGrid()
                .safeDrawingPadding()
                .imePadding(),
            contentAlignment = Alignment.TopCenter,
        ) {
            val availableHeight = maxHeight
            Column(
                Modifier
                    .widthIn(max = KladdeSpacing.maxContentWidth)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                KladdeSecondaryButton(stringResource(R.string.action_back), onClose)
                DetailHeading(stringResource(R.string.social_reply))
                when (val state = root) {
                    ReplyRoot.Loading -> {
                        CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                    }

                    ReplyRoot.Missing -> {
                        Text(stringResource(R.string.social_reply_unavailable))
                    }

                    ReplyRoot.Failed -> {
                        Text(stringResource(R.string.detail_load_error))
                        TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.action_retry)) }
                    }

                    is ReplyRoot.Ready -> {
                        DetailHeading(stringResource(R.string.social_original_entry))
                        FloatingPanel(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            elevation = 0.dp,
                            elevated = false,
                            reflectedMood = null,
                        ) {
                            Text(
                                state.body.ifBlank { stringResource(R.string.social_entry_without_text) },
                                Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                style = KladdeTheme.typography.body,
                                color = KladdeTheme.colors.mainText,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        composer(availableHeight)
                    }
                }
            }
        }
    }
