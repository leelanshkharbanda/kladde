package com.kladde.app.export

import android.content.ContentResolver
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.SheetHeader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate

internal data class PickedReadableExport(
    val generation: String,
    val approvedScope: ExportApproval,
    val uri: Uri?,
)

@Composable
internal fun ReadableExportScreen(
    documents: ReadableExportDocuments,
    picked: PickedReadableExport?,
    onChoose: (ExportApproval) -> Boolean,
    onClearDestination: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val restored = picked?.approvedScope?.preview?.selection
    val today = remember { LocalDate.now().toString() }
    var start by remember { mutableStateOf(restored?.dates?.first?.toString() ?: today) }
    var end by remember { mutableStateOf(restored?.dates?.last?.toString() ?: today) }
    var includeMoods by remember { mutableStateOf(restored?.moods ?: true) }
    var includeAttachments by remember { mutableStateOf(restored?.attachments ?: false) }
    var includePrivateNotes by remember { mutableStateOf(restored?.relatedPrivateNotes ?: false) }
    val dates =
        remember(start, end) {
            runCatching { ExportDates(LocalDate.parse(start), LocalDate.parse(end)) }.getOrNull()
        }
    val selection = dates?.let { ExportSelection(it, includeMoods, includeAttachments, includePrivateNotes) }
    var preview by remember(documents) { mutableStateOf<VaultExportApproval?>(null) }
    var preparing by remember(documents) { mutableStateOf(false) }
    var choosing by remember(documents, picked) { mutableStateOf(false) }
    var writing by remember(documents) { mutableStateOf(false) }
    var feedback by remember(documents) { mutableStateOf<Int?>(null) }
    var destinationName by remember(picked?.uri) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val destination = picked?.uri?.takeIf { it.scheme == ContentResolver.SCHEME_CONTENT }
    val editable = destination == null && !choosing && !writing

    LaunchedEffect(documents, selection, picked) {
        preview = null
        if (selection == null) return@LaunchedEffect
        preparing = true
        try {
            if (picked == null) delay(180)
            val current = documents.preview(selection)
            if (destination != null && picked.approvedScope != current.scope) {
                feedback = R.string.export_review_changed
            } else {
                preview = current
                if (picked != null && destination == null) feedback = R.string.export_cancelled
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            feedback = R.string.export_preview_failed
        } finally {
            preparing = false
        }
    }
    LaunchedEffect(documents, destination) {
        destinationName = destination?.let { documents.displayName(it) }
    }

    val close = {
        onClearDestination()
        onClose()
    }
    BackHandler(onBack = close)
    val colors = KladdeTheme.colors
    CompositionLocalProvider(LocalContentColor provides colors.mainText) {
        Column(Modifier.fillMaxSize().background(colors.canvas).safeDrawingPadding()) {
            SheetHeader(stringResource(R.string.export_title), close)
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = KladdeSpacing.screenGutter, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(R.string.export_plaintext), color = colors.destructive, style = KladdeTheme.typography.secondary)
                ExportDateField(start, R.string.export_start, editable) {
                    start = it
                    feedback = null
                }
                ExportDateField(end, R.string.export_end, editable) {
                    end = it
                    feedback = null
                }
                if (dates == null) {
                    Text(
                        stringResource(R.string.export_date_error),
                        color = colors.destructive,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                ExportToggle(R.string.export_moods, includeMoods, editable) {
                    includeMoods = it
                    feedback = null
                }
                ExportToggle(R.string.export_attachments, includeAttachments, editable) {
                    includeAttachments = it
                    feedback = null
                }
                ExportToggle(R.string.export_related_notes, includePrivateNotes, editable) {
                    includePrivateNotes = it
                    feedback = null
                }
                if (preparing || writing) CircularProgressIndicator()
                val ready = preview?.takeIf { it.preview.selection == selection }
                ready?.preview?.let {
                    Text(
                        stringResource(R.string.export_counts, it.entryCount, it.privateNoteCount),
                        color = colors.mainText,
                    )
                    Text(
                        stringResource(
                            R.string.export_media_count,
                            it.attachmentCount,
                            Formatter.formatShortFileSize(context, it.attachmentBytes),
                        ),
                        color = colors.mainText,
                    )
                }
                if (destination != null) {
                    Text(
                        stringResource(R.string.export_destination, destinationName ?: stringResource(R.string.export_selected_document)),
                        color = colors.mainText,
                    )
                    KladdeSecondaryButton(stringResource(R.string.export_clear_destination), {
                        feedback = null
                        onClearDestination()
                    }, enabled = !writing)
                }
                feedback?.let {
                    Text(
                        stringResource(it),
                        color = colors.mainText,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                KladdePrimaryButton(
                    label = stringResource(if (destination == null) R.string.export_choose_file else R.string.export_confirm),
                    enabled = ready != null && ready.preview.entryCount > 0 && !preparing && !choosing && !writing,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = choose@{
                        val approved = ready ?: return@choose
                        if (destination == null) {
                            if (choosing) return@choose
                            choosing = true
                            if (!onChoose(approved.scope)) {
                                choosing = false
                                feedback = R.string.export_picker_unavailable
                            }
                        } else if (!writing) {
                            writing = true
                            feedback = null
                            scope.launch {
                                try {
                                    feedback =
                                        when (val result = documents.writeConfirmed(approved, destination)) {
                                            is ExportDocumentResult.Written -> {
                                                R.string.export_written
                                            }

                                            ExportDocumentResult.Cancelled -> {
                                                R.string.export_cancelled
                                            }

                                            ExportDocumentResult.Empty, ExportDocumentResult.NeedsNewPreview -> {
                                                R.string.export_review_changed
                                            }

                                            is ExportDocumentResult.Failed -> {
                                                if (result.documentMayBeIncomplete) {
                                                    R.string.export_incomplete
                                                } else {
                                                    R.string.export_write_failed
                                                }
                                            }
                                        }
                                    onClearDestination()
                                } finally {
                                    writing = false
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ExportDateField(
    value: String,
    @StringRes label: Int,
    enabled: Boolean,
    change: (String) -> Unit,
) {
    OutlinedTextField(
        value,
        { if (it.length <= 10) change(it) },
        Modifier.fillMaxWidth(),
        enabled = enabled,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
        label = { Text(stringResource(label)) },
    )
}

@Composable
private fun ExportToggle(
    @StringRes label: Int,
    checked: Boolean,
    enabled: Boolean,
    change: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(label), Modifier.weight(1f), color = KladdeTheme.colors.mainText)
        Switch(checked, onCheckedChange = null, enabled = enabled)
    }
}
