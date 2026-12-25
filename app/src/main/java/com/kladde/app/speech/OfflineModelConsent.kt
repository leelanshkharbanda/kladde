package com.kladde.app.speech

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.kladde.app.R
import kotlinx.coroutines.launch

internal val OFFLINE_MODEL_MIME_TYPES = arrayOf(
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
)

internal data class PickedOfflineModel(
    val generation: String,
    val entryId: String,
    val linkedRecordingId: String,
    val pack: VoskPack,
    val uri: Uri?,
)

internal fun canDeliverOfflineModelPick(
    expectedGeneration: String,
    currentGeneration: String?,
    isCurrentRoute: Boolean,
): Boolean = currentGeneration == expectedGeneration && isCurrentRoute

/** Called only after tapping the installed-language action, and only for a fully audited archive. */
@Composable
internal fun OfflineModelConsent(
    audit: AuditedVoskArchive,
    importer: VoskModelImport,
    stillCurrent: () -> Boolean,
    onChooseZip: () -> Boolean,
    onInstalled: () -> Unit,
    onDismiss: () -> Unit,
    pickedUri: Uri? = null,
    onConsumePickedUri: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(stillCurrent)
    val chooseZip by rememberUpdatedState(onChooseZip)
    val installed by rememberUpdatedState(onInstalled)
    val consumePickedUri by rememberUpdatedState(onConsumePickedUri)
    var importing by remember(audit) { mutableStateOf(false) }
    var message by remember(audit) { mutableStateOf<Int?>(null) }
    LaunchedEffect(audit, pickedUri) {
        val uri = pickedUri ?: return@LaunchedEffect
        consumePickedUri()
        if (!current() || importing) return@LaunchedEffect
        importing = true
        message = null
        scope.launch {
            try {
                when (importer.import(audit) { context.contentResolver.openInputStream(uri) }) {
                    is ModelImportResult.Ready -> if (current()) installed()
                    ModelImportResult.UnexpectedFile -> message = R.string.speech_zip_mismatch
                    ModelImportResult.ExistingModelInvalid -> message = R.string.speech_model_unavailable
                    ModelImportResult.StorageUnavailable -> message = R.string.speech_model_storage_unavailable
                }
            } finally {
                importing = false
            }
        }
    }
    val language = stringResource(if (audit.pack == VoskPack.English) R.string.speech_english else R.string.speech_german)
    val sizeMb = ((audit.bytes + 999_999L) / 1_000_000).toInt()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.speech_model_consent_title, language)) },
        text = {
            Column {
                Text(message?.let { stringResource(it) } ?: stringResource(R.string.speech_model_consent_body, sizeMb))
                TextButton(enabled = !importing, onClick = {
                    if (current()) {
                        val uri = Uri.parse("https://alphacephei.com/vosk/models/${audit.pack.release}.zip")
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                        } catch (_: ActivityNotFoundException) {
                            message = R.string.speech_browser_unavailable
                        }
                    }
                }) { Text(stringResource(R.string.speech_model_open_download)) }
            }
        },
        confirmButton = {
            TextButton(enabled = !importing, onClick = {
                if (current()) {
                    message = null
                    if (!chooseZip()) {
                        message = R.string.speech_model_storage_unavailable
                    }
                }
            }) { Text(stringResource(if (importing) R.string.speech_model_installing else R.string.speech_model_select_zip)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
        },
    )
}
