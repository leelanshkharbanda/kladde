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

internal val OFFLINE_MODEL_MIME_TYPES =
    arrayOf(
        "application/zip",
        "application/x-zip-compressed",
        "application/octet-stream",
    )

internal data class OfflineModelPick<out U>(
    val generation: String,
    val entryId: String,
    val linkedRecordingId: String,
    val pack: VoskPack,
    val uri: U?,
    val routeVisit: Long = 0L,
)

internal typealias PickedOfflineModel = OfflineModelPick<Uri>

internal fun canDeliverOfflineModelPick(
    expectedGeneration: String,
    currentGeneration: String?,
    expectedRouteVisit: Long,
    currentRouteVisit: Long,
    isCurrentRoute: Boolean,
): Boolean =
    currentGeneration == expectedGeneration &&
        currentRouteVisit == expectedRouteVisit &&
        isCurrentRoute

/** Tracks at most one pending model picker handoff, bound to session, generation, route visit, and exact pick identity. */
internal class OfflineModelPickState<U> {
    private class StoredPick<U>(
        val session: Any,
        val pick: OfflineModelPick<U>,
    )

    private var stored by mutableStateOf<StoredPick<U>?>(null)

    val pending: OfflineModelPick<U>?
        get() = stored?.pick

    private fun StoredPick<U>.matches(
        session: Any?,
        generation: String?,
        routeVisit: Long,
        isCurrentRoute: Boolean,
    ): Boolean =
        session != null &&
            this.session === session &&
            canDeliverOfflineModelPick(
                expectedGeneration = pick.generation,
                currentGeneration = generation,
                expectedRouteVisit = pick.routeVisit,
                currentRouteVisit = routeVisit,
                isCurrentRoute = isCurrentRoute,
            )

    fun deliver(
        expectedGeneration: String,
        expectedRouteVisit: Long,
        currentSession: Any,
        currentGeneration: String?,
        currentRouteVisit: Long,
        isCurrentRoute: Boolean,
        entryId: String,
        linkedRecordingId: String,
        pack: VoskPack,
        uri: U?,
    ): OfflineModelPick<U>? {
        if (!canDeliverOfflineModelPick(
                expectedGeneration = expectedGeneration,
                currentGeneration = currentGeneration,
                expectedRouteVisit = expectedRouteVisit,
                currentRouteVisit = currentRouteVisit,
                isCurrentRoute = isCurrentRoute,
            )
        ) {
            return null
        }
        val next =
            OfflineModelPick(
                generation = expectedGeneration,
                entryId = entryId,
                linkedRecordingId = linkedRecordingId,
                pack = pack,
                uri = uri,
                routeVisit = expectedRouteVisit,
            )
        stored = StoredPick(currentSession, next)
        return next
    }

    fun currentFor(
        session: Any,
        generation: String?,
        routeVisit: Long,
        isCurrentRoute: Boolean,
    ): OfflineModelPick<U>? =
        stored
            ?.takeIf {
                it.matches(session, generation, routeVisit, isCurrentRoute)
            }?.pick

    fun prune(
        session: Any?,
        generation: String?,
        routeVisit: Long,
        isCurrentRoute: Boolean,
    ) {
        val active = stored ?: return
        if (!active.matches(session, generation, routeVisit, isCurrentRoute)) {
            stored = null
        }
    }

    fun clearExact(pick: OfflineModelPick<U>) {
        if (stored?.pick === pick) stored = null
    }

    fun clearForSession(session: Any) {
        if (stored?.session === session) stored = null
    }

    fun clear() {
        stored = null
    }
}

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
