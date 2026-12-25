package com.kladde.app.people

import android.graphics.Bitmap
import android.graphics.Matrix
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.PersonEntity
import com.kladde.app.design.AvatarBadge
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeSecondaryButton
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class PendingAvatarCrop(
    val personId: String,
    val bitmap: Bitmap,
)

private val avatarPalette =
    listOf(
        Color(0xFFE3DBFF) to Color(0xFF45315F),
        Color(0xFFFFDBBD) to Color(0xFF633328),
        Color(0xFFBDE9DD) to Color(0xFF19453A),
        Color(0xFFCCE6F7) to Color(0xFF153B51),
        Color(0xFFFFD8E4) to Color(0xFF5D2337),
    )

internal fun personAvatarColors(seed: String): Pair<Color, Color> = avatarPalette[Math.floorMod(seed.hashCode(), avatarPalette.size)]

internal fun PersonEntity.preferredLabel(): String = displayName?.takeIf { it.isNotBlank() } ?: "@$handle"

@Composable
internal fun PersonEditorDialog(
    repository: PeopleRepository,
    existing: PersonEntity?,
    currentAvatar: ImageBitmap?,
    pendingPhoto: PendingAvatarCrop?,
    onClearPendingPhoto: () -> Unit,
    onPickPhoto: ((String) -> Unit)?,
    onOpenExisting: (String) -> Unit,
    onSaved: (String) -> Unit,
    onDeleted: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var handle by remember(existing?.id) { mutableStateOf(existing?.handle.orEmpty()) }
    var displayName by remember(existing?.id) { mutableStateOf(existing?.displayName.orEmpty()) }
    var transform by remember(pendingPhoto) { mutableStateOf(AvatarCropTransform()) }
    var busy by remember { mutableStateOf(false) }
    var errorRes by remember { mutableStateOf<Int?>(null) }
    var takenPersonId by remember { mutableStateOf<String?>(null) }
    var deletionPreview by remember { mutableStateOf<PersonDeletionPreview?>(null) }
    var deletionChanged by remember { mutableStateOf(false) }
    var deleteError by remember { mutableStateOf<Int?>(null) }

    val activePending = pendingPhoto?.takeIf { existing != null && it.personId == existing.id }

    fun saveIdentity() {
        if (busy) return
        busy = true
        errorRes = null
        takenPersonId = null
        scope.launch {
            try {
                val result =
                    if (existing == null) {
                        repository.create(handle, displayName)
                    } else {
                        repository.update(existing.id, handle, displayName)
                    }
                when (result) {
                    is PersonWriteResult.Saved -> {
                        onSaved(result.personId)
                    }

                    is PersonWriteResult.HandleTaken -> {
                        errorRes = R.string.people_error_handle_taken
                        takenPersonId = result.existingPersonId
                    }

                    PersonWriteResult.InvalidHandle -> {
                        errorRes = R.string.people_error_invalid_handle
                    }

                    PersonWriteResult.Missing -> {
                        errorRes = R.string.people_error_missing
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorRes = R.string.people_error_save
            } finally {
                busy = false
            }
        }
    }

    fun savePhoto() {
        val person = existing ?: return
        val pending = activePending ?: return
        if (busy) return
        busy = true
        errorRes = null
        scope.launch {
            try {
                val encoded =
                    withContext(Dispatchers.IO) {
                        renderCroppedAvatarPng(pending.bitmap, transform)
                    }
                val saved =
                    repository.replacePortrait(
                        person.id,
                        encoded.bytes,
                        encoded.widthPx,
                        encoded.heightPx,
                    )
                onClearPendingPhoto()
                if (saved == null) errorRes = R.string.people_error_missing
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorRes = R.string.people_error_photo
            } finally {
                busy = false
            }
        }
    }

    fun removePhoto() {
        val person = existing ?: return
        if (busy) return
        busy = true
        errorRes = null
        scope.launch {
            try {
                repository.removePortrait(person.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                errorRes = R.string.people_error_photo
            } finally {
                busy = false
            }
        }
    }

    fun requestDelete() {
        val person = existing ?: return
        if (busy) return
        busy = true
        deleteError = null
        scope.launch {
            try {
                deletionChanged = false
                deletionPreview = repository.deletionPreview(person.id)
                if (deletionPreview == null) errorRes = R.string.people_error_missing
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                deleteError = R.string.people_delete_error
            } finally {
                busy = false
            }
        }
    }

    fun confirmDelete(preview: PersonDeletionPreview) {
        if (busy) return
        busy = true
        deleteError = null
        scope.launch {
            try {
                when (val result = repository.deleteConfirmed(preview)) {
                    PersonDeleteResult.Deleted -> {
                        deletionPreview = null
                        onClearPendingPhoto()
                        onDeleted?.invoke()
                    }

                    PersonDeleteResult.Missing -> {
                        deletionPreview = null
                        errorRes = R.string.people_error_missing
                    }

                    is PersonDeleteResult.ReviewAgain -> {
                        deletionPreview = result.preview
                        deletionChanged = true
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                deleteError = R.string.people_delete_error
            } finally {
                busy = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (!busy) {
                onClearPendingPhoto()
                onDismiss()
            }
        },
        title = {
            Text(stringResource(if (existing == null) R.string.people_add else R.string.people_edit_title))
        },
        text = {
            Column(
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (existing != null) {
                    if (activePending != null) {
                        AvatarCropPreview(activePending.bitmap, transform)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            KladdeSecondaryButton(
                                label = stringResource(R.string.people_rotate_photo),
                                onClick = { transform = transform.rotatedClockwise() },
                                enabled = !busy,
                            )
                            KladdePrimaryButton(
                                label = stringResource(R.string.people_save_photo),
                                onClick = ::savePhoto,
                                enabled = !busy,
                            )
                        }
                        CropSlider(
                            label = stringResource(R.string.people_crop_zoom),
                            value = transform.zoom,
                            range = 1f..4f,
                            enabled = !busy,
                            onChange = { transform = transform.copy(zoom = it) },
                        )
                        CropSlider(
                            label = stringResource(R.string.people_crop_pan_x),
                            value = transform.panX,
                            range = -1f..1f,
                            enabled = !busy,
                            onChange = { transform = transform.copy(panX = it) },
                        )
                        CropSlider(
                            label = stringResource(R.string.people_crop_pan_y),
                            value = transform.panY,
                            range = -1f..1f,
                            enabled = !busy,
                            onChange = { transform = transform.copy(panY = it) },
                        )
                    } else {
                        val (bg, fg) = personAvatarColors(existing.id)
                        AvatarBadge(
                            label = existing.preferredLabel(),
                            size = 88.dp,
                            backgroundColor = bg,
                            textColor = fg,
                            portrait = currentAvatar?.let { remember(it) { BitmapPainter(it) } },
                        )
                    }
                    if (onPickPhoto != null) {
                        KladdeSecondaryButton(
                            label =
                                stringResource(
                                    if (existing.avatarId == null && activePending == null) {
                                        R.string.people_choose_photo
                                    } else {
                                        R.string.people_change_photo
                                    },
                                ),
                            onClick = { onPickPhoto(existing.id) },
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                        )
                    }
                    if (existing.avatarId != null && activePending == null) {
                        TextButton(onClick = ::removePhoto, enabled = !busy) {
                            Text(stringResource(R.string.people_remove_photo))
                        }
                    }
                }
                OutlinedTextField(
                    value = handle,
                    onValueChange = { if (it.length <= 64) handle = it },
                    label = { Text(stringResource(R.string.people_handle_label)) },
                    supportingText = { Text(stringResource(R.string.people_handle_hint)) },
                    singleLine = true,
                    enabled = !busy,
                    isError =
                        errorRes == R.string.people_error_invalid_handle ||
                            errorRes == R.string.people_error_handle_taken,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = displayName,
                    onValueChange = { if (it.codePointCount(0, it.length) <= 64) displayName = it },
                    label = { Text(stringResource(R.string.people_display_name_label)) },
                    singleLine = true,
                    enabled = !busy,
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.Words,
                            autoCorrectEnabled = false,
                        ),
                    modifier = Modifier.fillMaxWidth(),
                )
                errorRes?.let { res ->
                    Text(
                        stringResource(res),
                        color = KladdeTheme.colors.destructive,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                takenPersonId?.let { existingId ->
                    TextButton(
                        onClick = {
                            onClearPendingPhoto()
                            onOpenExisting(existingId)
                        },
                        enabled = !busy,
                    ) {
                        Text(stringResource(R.string.people_open_existing))
                    }
                }
                deleteError?.let { res ->
                    Text(
                        stringResource(res),
                        color = KladdeTheme.colors.destructive,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
                if (existing != null && onDeleted != null) {
                    TextButton(onClick = ::requestDelete, enabled = !busy) {
                        Text(
                            stringResource(R.string.people_delete),
                            color = KladdeTheme.colors.destructive,
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    onClearPendingPhoto()
                    onDismiss()
                },
                enabled = !busy,
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        },
        confirmButton = {
            TextButton(onClick = ::saveIdentity, enabled = !busy) {
                Text(stringResource(R.string.action_save))
            }
        },
    )

    deletionPreview?.let { preview ->
        val person = preview.person
        val entryLabel = pluralStringResource(R.plurals.people_entry_count, preview.entryCount, preview.entryCount)
        val noteLabel = pluralStringResource(R.plurals.people_note_count, preview.noteCount, preview.noteCount)
        AlertDialog(
            onDismissRequest = { if (!busy) deletionPreview = null },
            title = { Text(stringResource(R.string.people_delete_title, person.preferredLabel())) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.people_delete_body, person.handle))
                    Text(stringResource(R.string.people_delete_links_summary, entryLabel, noteLabel))
                    if (preview.privateDraft != null) Text(stringResource(R.string.private_notes_person_delete_draft))
                    if (deletionChanged) Text(stringResource(R.string.private_notes_impact_changed))
                }
            },
            dismissButton = {
                TextButton(onClick = { deletionPreview = null }, enabled = !busy) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
            confirmButton = {
                TextButton(onClick = { confirmDelete(preview) }, enabled = !busy) {
                    Text(stringResource(R.string.action_delete), color = KladdeTheme.colors.destructive)
                }
            },
        )
    }
}

@Composable
private fun AvatarCropPreview(
    source: Bitmap,
    transform: AvatarCropTransform,
) {
    val normalized = transform.normalized()
    val rotated =
        remember(source, normalized.rotationQuarterTurns) {
            if (normalized.rotationQuarterTurns == 0) {
                source
            } else {
                val matrix = Matrix().apply { postRotate(normalized.rotationQuarterTurns * 90f) }
                Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            }
        }
    val image = remember(rotated) { rotated.asImageBitmap() }
    val rect =
        remember(rotated.width, rotated.height, normalized) {
            computeAvatarCropRect(rotated.width, rotated.height, normalized)
        }
    Box(
        Modifier
            .size(144.dp)
            .clip(CircleShape)
            .background(KladdeTheme.colors.chipBackground)
            .border(1.5.dp, KladdeTheme.colors.accent, CircleShape),
    ) {
        Canvas(Modifier.matchParentSize()) {
            drawImage(
                image = image,
                srcOffset = IntOffset(rect.left, rect.top),
                srcSize = IntSize(rect.size, rect.size),
                dstOffset = IntOffset.Zero,
                dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
            )
        }
    }
}

@Composable
private fun CropSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    enabled: Boolean,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            label,
            style = KladdeTheme.typography.secondary,
            color = KladdeTheme.colors.secondaryText,
        )
        Slider(
            value = value,
            onValueChange = onChange,
            valueRange = range,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
