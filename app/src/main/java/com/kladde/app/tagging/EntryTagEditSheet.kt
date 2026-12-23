package com.kladde.app.tagging

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.kladde.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun EntryTagEditSheet(
    entryId: String,
    tagging: TaggingRepository,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var attempt by remember(entryId, tagging) { mutableStateOf(0) }
    var edit by remember(entryId, tagging, attempt) { mutableStateOf<TagEdit?>(null) }
    var error by remember(entryId, tagging, attempt) { mutableStateOf<Int?>(null) }
    var saving by remember(entryId, tagging, attempt) { mutableStateOf(false) }
    LaunchedEffect(entryId, tagging, attempt) {
        try {
            edit = tagging.openEdit(entryId)
            if (edit == null) error = R.string.detail_unavailable
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = R.string.tag_load_error
        }
    }

    TagChooserSheet(
        initial = edit?.selection,
        onCancel = onClose,
        busy = saving,
        error = error,
        onRetry =
            if (error != null && error != R.string.detail_unavailable) {
                { attempt++ }
            } else {
                null
            },
        onDone = confirm@{ selection ->
            val opened = edit ?: return@confirm
            if (saving || error != null) return@confirm
            saving = true
            scope.launch {
                try {
                    when (tagging.confirmEdit(opened, selection)) {
                        TagEditResult.APPLIED -> onClose()
                        TagEditResult.STALE -> error = R.string.tag_changed
                        TagEditResult.MISSING -> error = R.string.detail_unavailable
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    error = R.string.tag_save_error
                } finally {
                    saving = false
                }
            }
        },
    )
}
