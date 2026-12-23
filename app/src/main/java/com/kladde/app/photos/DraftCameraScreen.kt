package com.kladde.app.photos

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R

@Composable
internal fun CameraConsentDialog(
    onOpenCamera: () -> Unit,
    onUseLibrary: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.photo_camera_consent_title)) },
        text = { Text(stringResource(R.string.photo_camera_consent_body)) },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = onUseLibrary) { Text(stringResource(R.string.composer_library)) }
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) }
            }
        },
        confirmButton = {
            TextButton(onClick = onOpenCamera) { Text(stringResource(R.string.photo_camera_allow)) }
        },
    )
}
