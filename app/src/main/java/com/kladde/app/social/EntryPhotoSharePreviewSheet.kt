package com.kladde.app.social

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.design.KladdeChooserSheet
import com.kladde.app.design.KladdePrimaryButton
import com.kladde.app.design.KladdeTheme

internal sealed interface EntryPhotoSharePreview {
    data object Loading : EntryPhotoSharePreview

    data object Unavailable : EntryPhotoSharePreview

    class Ready(
        val mediaId: String,
        val confirmation: PhotoShareConfirmation.Preview,
    ) : EntryPhotoSharePreview
}

internal class EntryPhotoShareHost(
    val isCurrent: () -> Boolean,
    val prepare: suspend (entryId: String, mediaId: String) -> PhotoShareConfirmation.Preview?,
    val cancel: (PhotoShareConfirmation.Preview?) -> Unit,
    val onConfirmed: suspend (PhotoShareConfirmation.Preview) -> Boolean,
    val close: () -> Unit,
)

@Composable
internal fun EntryPhotoSharePreviewSheet(
    preview: EntryPhotoSharePreview,
    onCancel: () -> Unit,
    onContinue: (EntryPhotoSharePreview.Ready) -> Unit,
) {
    KladdeChooserSheet(title = stringResource(R.string.social_preview_photo_share), onCancel = onCancel) {
        when (preview) {
            EntryPhotoSharePreview.Loading -> {
                CircularProgressIndicator()
            }

            EntryPhotoSharePreview.Unavailable -> {
                Text(stringResource(R.string.social_photo_share_unavailable))
            }

            is EntryPhotoSharePreview.Ready -> {
                val bitmap =
                    remember(preview) {
                        val bytes = preview.confirmation.copyBytes() ?: return@remember null
                        try {
                            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        } finally {
                            bytes.fill(0)
                        }
                    }
                DisposableEffect(bitmap) {
                    onDispose { bitmap?.recycle() }
                }
                if (bitmap == null) {
                    Text(stringResource(R.string.social_photo_share_unavailable))
                    return@KladdeChooserSheet
                }
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.social_photo_share_preview_description),
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp).clip(RoundedCornerShape(14.dp)),
                )
                Text(
                    stringResource(R.string.social_photo_share_disclosure),
                    style = KladdeTheme.typography.secondary,
                    color = KladdeTheme.colors.secondaryText,
                )
                KladdePrimaryButton(
                    label = stringResource(R.string.social_android_share_sheet),
                    onClick = { onContinue(preview) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
