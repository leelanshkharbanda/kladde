package com.kladde.app.cloudspeech

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.kladde.app.R
import com.kladde.app.audio.voiceTime
import com.kladde.app.consent.SourceAccess
import com.kladde.app.database.TranscriptEntity
import com.kladde.app.database.TranscriptState
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.LocalTactile
import com.kladde.app.speech.SpeechAttempts
import com.kladde.app.speech.SpeechFailure
import com.kladde.app.speech.TranscriptDisclosure
import kotlinx.coroutines.launch

internal fun isCloudTranscriptEngine(engine: String?): Boolean = engine == OPENAI_TRANSCRIPTION_ENGINE

@Composable
internal fun cloudTranscriptStatusText(
    row: TranscriptEntity?,
    sourceAccess: SourceAccess,
): String? {
    val isCloud = isCloudTranscriptEngine(row?.engine)
    return when {
        isCloud && SpeechAttempts.isActive(row) -> {
            stringResource(R.string.cloudspeech_working)
        }

        isCloud && row?.state == TranscriptState.FAILED.code -> {
            stringResource(errorStringRes(SpeechFailure.fromCode(row.errorCode)))
        }

        isCloud && row?.state == TranscriptState.CANCELLED.code -> {
            stringResource(R.string.cloudspeech_cancelled)
        }

        sourceAccess == SourceAccess.UNAVAILABLE || sourceAccess == SourceAccess.REVOKED -> {
            stringResource(R.string.cloudspeech_offline)
        }

        else -> {
            null
        }
    }
}

@Composable
internal fun VoiceTranscriptPanel(
    mediaId: String,
    clipNumber: Int,
    durationMs: Long,
    controller: CloudSpeechController,
    enabled: Boolean = true,
    entryId: String = "",
    onOpenSourceSettings: (() -> Unit)? = null,
    compact: Boolean = false,
) {
    val transcript by remember(controller, mediaId) {
        controller.observeTranscript(mediaId)
    }.collectAsState(initial = null)
    val sourceStatus by controller.sourceStatus.collectAsState()
    val colors = KladdeTheme.colors

    val stateCode = transcript?.state
    val isWorking = SpeechAttempts.isActive(transcript)
    val isComplete = stateCode == TranscriptState.COMPLETE.code && !transcript?.text.isNullOrBlank()
    val isFailed = stateCode == TranscriptState.FAILED.code
    val isCancelled = stateCode == TranscriptState.CANCELLED.code
    var expanded by remember(mediaId) { mutableStateOf(false) }
    val idle = compact && transcript == null
    val showControls = !idle || expanded

    Column(
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (idle) TranscriptDisclosure(expanded, { expanded = !expanded })
        when {
            isComplete -> {
                Text(
                    stringResource(R.string.cloudspeech_transcript_heading),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                )
                Text(
                    transcript?.text.orEmpty(),
                    style = KladdeTheme.typography.body,
                    color = colors.mainText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            isWorking -> {
                Text(
                    stringResource(R.string.cloudspeech_working),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            isFailed -> {
                val reason = errorStringRes(SpeechFailure.fromCode(transcript?.errorCode))
                Text(
                    stringResource(reason),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            isCancelled -> {
                Text(
                    stringResource(R.string.cloudspeech_cancelled),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            sourceStatus.access == SourceAccess.UNAVAILABLE || sourceStatus.access == SourceAccess.REVOKED -> {
                Text(
                    stringResource(R.string.cloudspeech_offline),
                    style = KladdeTheme.typography.secondary,
                    color = colors.secondaryText,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }

        CloudTranscriptControls(
            mediaId = mediaId,
            clipNumber = clipNumber,
            durationMs = durationMs,
            controller = controller,
            transcript = transcript,
            active = isWorking,
            localActive = false,
            enabled = enabled,
            showControls = showControls,
            entryId = entryId,
            onOpenSourceSettings = onOpenSourceSettings,
        )
    }
}

@Composable
internal fun CloudTranscriptControls(
    mediaId: String,
    clipNumber: Int,
    durationMs: Long,
    controller: CloudSpeechController,
    transcript: TranscriptEntity?,
    active: Boolean,
    localActive: Boolean,
    enabled: Boolean = true,
    entryId: String = "",
    onOpenSourceSettings: (() -> Unit)? = null,
    showControls: Boolean = true,
) {
    val sourceStatus by controller.sourceStatus.collectAsState()
    val hasSessionKey by controller.hasSessionKey.collectAsState()
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    val tactile = LocalTactile.current
    val colors = KladdeTheme.colors

    // Strictly in-memory remember (never rememberSaveable) so session keys never enter saved UI state.
    var confirming by remember(mediaId) { mutableStateOf(false) }
    var keyDraft by remember(mediaId) { mutableStateOf("") }
    var editingKey by remember(mediaId) { mutableStateOf(false) }
    var submitting by remember(mediaId) { mutableStateOf(false) }

    fun dismissDialog() {
        confirming = false
        keyDraft = ""
        editingKey = false
    }

    LaunchedEffect(sourceStatus.access) {
        if (sourceStatus.access != SourceAccess.READY) dismissDialog()
    }
    DisposableEffect(mediaId) {
        onDispose { keyDraft = "" }
    }

    val stateCode = transcript?.state
    val isComplete = stateCode == TranscriptState.COMPLETE.code && !transcript?.text.isNullOrBlank()
    val isFailed = stateCode == TranscriptState.FAILED.code
    val isCloudActive = active && isCloudTranscriptEngine(transcript?.engine)

    if (showControls || confirming || submitting || isCloudActive) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (isCloudActive) {
                TextButton(
                    enabled = enabled,
                    onClick = {
                        if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        controller.cancelAttempt(mediaId)
                    },
                ) {
                    Text(stringResource(android.R.string.cancel))
                }
            } else if (!localActive && enabled) {
                when {
                    sourceStatus.access == SourceAccess.READY -> {
                        val actionLabel =
                            when {
                                isFailed && isCloudTranscriptEngine(transcript?.engine) -> R.string.cloudspeech_retry_online
                                isComplete -> R.string.cloudspeech_transcribe_again
                                else -> R.string.cloudspeech_use_cloud
                            }
                        TextButton(
                            enabled = !submitting,
                            onClick = {
                                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                editingKey = !hasSessionKey
                                confirming = true
                            },
                        ) {
                            Text(stringResource(actionLabel))
                        }
                    }

                    !sourceStatus.enabled && onOpenSourceSettings != null -> {
                        TextButton(
                            onClick = {
                                if (tactile) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                onOpenSourceSettings()
                            },
                        ) {
                            Text(stringResource(R.string.cloudspeech_use_cloud))
                        }
                    }
                }
            }
        }
    }

    if (confirming && sourceStatus.access == SourceAccess.READY) {
        val clipDuration = voiceTime(durationMs)
        val needsKeyInput = !hasSessionKey || editingKey
        val canConfirm = !submitting && (!needsKeyInput || keyDraft.isNotBlank())
        AlertDialog(
            onDismissRequest = ::dismissDialog,
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            title = {
                Text(
                    stringResource(R.string.cloudspeech_confirm_title),
                    style = KladdeTheme.typography.section,
                    color = colors.mainText,
                )
            },
            text = {
                Column(
                    Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(
                            R.string.cloudspeech_confirm_clip,
                            clipNumber,
                            clipDuration,
                            GENERIC_UPLOAD_FILENAME,
                        ),
                        style = KladdeTheme.typography.rowTitle,
                        color = colors.mainText,
                    )
                    Text(
                        stringResource(
                            R.string.cloudspeech_confirm_provider,
                            OPENAI_TRANSCRIPTION_ENDPOINT,
                            OPENAI_TRANSCRIPTION_MODEL,
                        ),
                        style = KladdeTheme.typography.secondary,
                        color = colors.secondaryText,
                    )
                    Text(
                        stringResource(R.string.cloudspeech_confirm_warning),
                        style = KladdeTheme.typography.secondary,
                        color = colors.secondaryText,
                    )
                    if (needsKeyInput) {
                        OutlinedTextField(
                            value = keyDraft,
                            onValueChange = { keyDraft = it },
                            label = { Text(stringResource(R.string.cloudspeech_key_label)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions =
                                KeyboardOptions(
                                    autoCorrectEnabled = false,
                                    keyboardType = KeyboardType.Password,
                                ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            stringResource(R.string.cloudspeech_key_active),
                            style = KladdeTheme.typography.secondary,
                            color = colors.secondaryText,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { editingKey = true }) {
                                Text(stringResource(R.string.cloudspeech_key_change))
                            }
                            TextButton(onClick = {
                                controller.clearSessionKey()
                                editingKey = true
                            }) {
                                Text(stringResource(R.string.cloudspeech_key_clear))
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = canConfirm,
                    onClick = {
                        if (submitting) return@TextButton
                        if (tactile) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                        val supplied = if (needsKeyInput) keyDraft.toCharArray() else null
                        dismissDialog()
                        submitting = true
                        scope.launch {
                            try {
                                controller.confirmAndTranscribe(
                                    mediaId = mediaId,
                                    suppliedKey = supplied,
                                    entryId = entryId,
                                )
                            } finally {
                                supplied?.fill('\u0000')
                                submitting = false
                            }
                        }
                    },
                ) {
                    Text(stringResource(R.string.cloudspeech_confirm_send))
                }
            },
            dismissButton = {
                TextButton(onClick = ::dismissDialog) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

private fun errorStringRes(error: SpeechFailure?): Int =
    when (error) {
        SpeechFailure.RejectedKey -> R.string.cloudspeech_error_rejected_key
        SpeechFailure.RateLimited -> R.string.cloudspeech_error_rate_limited
        SpeechFailure.TimedOut -> R.string.cloudspeech_error_timeout
        SpeechFailure.NetworkUnavailable -> R.string.cloudspeech_error_network
        else -> R.string.cloudspeech_error_provider
    }
