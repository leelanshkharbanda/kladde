package com.kladde.app.speech

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.launch

/** Attached under the existing published-clip playback controls; never owns or changes playback. */
@Composable
internal fun LocalTranscriptPanel(
    speech: LocalTranscriptions,
    recording: SpeechRecording,
    modelRevision: Int,
    mayProvideModel: (VoskPack) -> Boolean,
    onProvideModel: (VoskPack) -> Unit,
    isExternalEngine: (String?) -> Boolean = { false },
    externalStatus: (@Composable (TranscriptEntity?) -> String?)? = null,
    externalControls: (@Composable (row: TranscriptEntity?, active: Boolean, localActive: Boolean, showControls: Boolean) -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    val state by remember(speech, recording) { speech.observe(recording) }.collectAsState(initial = null)
    var selected by remember(speech, recording) { mutableStateOf(VoskPack.English) }
    var startResult by remember(speech, recording, modelRevision) { mutableStateOf<SpeechStart?>(null) }
    var submitting by remember(speech, recording) { mutableStateOf(false) }
    val row = (state as? SpeechStatus.Recorded)?.transcript
    val active = SpeechAttempts.isActive(row)
    val isExternalRow = row != null && isExternalEngine(row.engine)
    val localActive = active && !isExternalRow
    val ready = row?.state == TranscriptState.COMPLETE.code
    val installedMissing = (startResult as? SpeechStart.NeedsModel)?.takeIf { it.locale == selected.locale }
    val canStart = state != null && state != SpeechStatus.NoRecording && !ready && !active && !submitting
    val externalStatusText =
        if (isExternalRow || state == SpeechStatus.NotStarted) {
            externalStatus?.invoke(row)
        } else {
            null
        }
    var expanded by remember(speech, recording) { mutableStateOf(false) }
    val idle = state == SpeechStatus.NotStarted && !submitting && startResult == null
    val showControls = !idle || expanded
    val status =
        when {
            externalStatusText != null && isExternalRow -> {
                externalStatusText
            }

            row?.state == TranscriptState.QUEUED.code -> {
                stringResource(R.string.speech_queued)
            }

            row?.state == TranscriptState.RUNNING.code -> {
                stringResource(R.string.speech_working)
            }

            ready -> {
                stringResource(R.string.speech_ready)
            }

            submitting -> {
                stringResource(R.string.speech_checking)
            }

            state == SpeechStatus.NoRecording -> {
                stringResource(R.string.speech_recording_unavailable)
            }

            installedMissing != null -> {
                stringResource(
                    R.string.speech_model_needed,
                    installedMissing.approximateDownloadMb ?: selected.approximateArchiveMb,
                )
            }

            startResult == SpeechStart.ModelUnavailable -> {
                stringResource(R.string.speech_model_unavailable)
            }

            startResult == SpeechStart.UnsupportedRecording -> {
                stringResource(R.string.speech_recording_unavailable)
            }

            startResult == SpeechStart.UnsupportedLanguage -> {
                stringResource(R.string.speech_language_unavailable)
            }

            startResult == SpeechStart.Busy -> {
                stringResource(R.string.speech_another_working)
            }

            state == SpeechStatus.Interrupted -> {
                stringResource(R.string.speech_interrupted)
            }

            row?.state == TranscriptState.CANCELLED.code -> {
                stringResource(R.string.speech_cancelled)
            }

            row?.state == TranscriptState.FAILED.code -> {
                stringResource(
                    when (row.errorCode) {
                        SpeechFailure.UnsupportedInput.code -> R.string.speech_input_unsupported
                        SpeechFailure.PlaybackUnavailable.code -> R.string.speech_recording_unavailable
                        SpeechFailure.NoSpeech.code -> R.string.speech_no_words
                        SpeechFailure.TimedOut.code -> R.string.speech_timed_out
                        else -> R.string.speech_failed
                    },
                )
            }

            externalStatusText != null -> {
                externalStatusText
            }

            else -> {
                stringResource(R.string.speech_not_started)
            }
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (idle) TranscriptDisclosure(expanded, { expanded = !expanded })
        if (state != null && (showControls || externalStatusText != null)) {
            Text(
                status,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = KladdeTheme.typography.secondary,
                color = KladdeTheme.colors.secondaryText,
            )
        }
        if (ready) {
            row.text?.let {
                Text(it, style = KladdeTheme.typography.body, color = KladdeTheme.colors.mainText)
            }
        }
        if (canStart && showControls) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (pack in VoskPack.entries) {
                    FilterChip(
                        selected = selected == pack,
                        onClick = {
                            selected = pack
                            startResult = null
                        },
                        label = { Text(stringResource(if (pack == VoskPack.English) R.string.speech_english else R.string.speech_german)) },
                    )
                }
            }
            if (installedMissing != null && mayProvideModel(selected)) {
                TextButton(onClick = { onProvideModel(selected) }) { Text(stringResource(R.string.speech_manage_model)) }
            }
            val retrying =
                state == SpeechStatus.Interrupted || row?.state == TranscriptState.FAILED.code ||
                    row?.state == TranscriptState.CANCELLED.code || startResult != null
            TextButton(onClick = {
                submitting = true
                scope.launch {
                    try {
                        startResult = speech.start(recording, selected.locale)
                    } finally {
                        submitting = false
                    }
                }
            }) { Text(stringResource(if (retrying) R.string.speech_retry else R.string.speech_generate)) }
        }
        if (localActive && row != null) {
            val attemptId = row.attemptId
            val locale = row.locale
            val engine = row.engine
            if (attemptId != null && locale != null && engine != null) {
                TextButton(onClick = { scope.launch { speech.cancel(SpeechAttempt(recording, attemptId, locale, engine)) } }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        }
        if (state != null && state != SpeechStatus.NoRecording) {
            externalControls?.invoke(row, active, localActive, showControls)
        }
    }
}

/** Only untouched transcript options are collapsible; errors, processing and saved text remain visible. */
@Composable
internal fun TranscriptDisclosure(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    TextButton(onClick = onToggle) {
        Text(
            stringResource(if (expanded) R.string.speech_hide_options else R.string.speech_options),
            style = KladdeTheme.typography.secondary,
            color = KladdeTheme.colors.secondaryText,
        )
    }
}
