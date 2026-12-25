package com.kladde.app.audio

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.entries.DraftId

internal data class VoiceComposerControls(
    val capture: VoiceCapture,
    val start: () -> Unit,
    val notice: Int?,
    val discardOnExit: Boolean = false,
)

@Composable
internal fun VoiceCapturePanel(
    state: VoiceCaptureState,
    capture: VoiceCapture,
    draft: DraftId,
    start: () -> Unit,
    attach: () -> Unit,
    enabled: Boolean,
) {
    Column(Modifier.fillMaxWidth()) {
        when (state) {
            VoiceCaptureState.Idle -> {
                Unit
            }

            VoiceCaptureState.Starting -> {
                Text(stringResource(R.string.voice_starting))
            }

            is VoiceCaptureState.Recording -> {
                Text(stringResource(R.string.voice_recording_time, voiceTime(state.elapsedMs)))
            }

            VoiceCaptureState.Saving -> {
                Text(stringResource(R.string.voice_saving))
            }

            VoiceCaptureState.Failed -> {
                Text(stringResource(R.string.voice_capture_failed))
            }

            is VoiceCaptureState.Review -> {
                if (state.interrupted) Text(stringResource(R.string.voice_interrupted))
                if (state.saveFailed) Text(stringResource(R.string.voice_save_failed))
                VoicePlayback(draft, state.durationMs, { capture.preview(draft) }, presentation = capture.notes)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            when (state) {
                is VoiceCaptureState.Recording -> {
                    TextButton(onClick = { capture.stop(draft) }) {
                        Text(stringResource(R.string.voice_stop))
                    }
                }

                is VoiceCaptureState.Review -> {
                    TextButton(onClick = attach, enabled = enabled) {
                        Text(stringResource(if (state.saveFailed) R.string.voice_retry_save else R.string.voice_keep))
                    }
                }

                VoiceCaptureState.Failed -> {
                    TextButton(onClick = start, enabled = enabled) {
                        Text(stringResource(R.string.voice_retry_record))
                    }
                }

                else -> {
                    Unit
                }
            }
            if (state != VoiceCaptureState.Saving && state != VoiceCaptureState.Idle) {
                TextButton(onClick = { capture.cancel(draft) }) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    }
}
