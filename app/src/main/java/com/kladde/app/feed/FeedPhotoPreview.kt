package com.kladde.app.feed

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.database.FeedPhotoPreview
import com.kladde.app.design.KladdeTheme
import com.kladde.app.media.MediaRepository
import com.kladde.app.media.loadTimelinePreview

@Composable
internal fun FeedPhotoThumbnail(
    media: MediaRepository,
    reference: FeedPhotoPreview,
) = key(media, reference) {
    val state by produceState<Pair<Boolean, ImageBitmap?>>(false to null, media, reference) {
        value = false to null
        val image = loadTimelinePreview(media, reference.entryId, reference.sourceId, reference.objectId)
        value = true to image
    }
    val (loaded, preview) = state
    Box(
        Modifier
            .width(96.dp)
            .heightIn(min = 96.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(KladdeTheme.colors.chipBackground)
            .testTag("feed-photo-preview:${reference.entryId}"),
        contentAlignment = Alignment.Center,
    ) {
        if (preview != null) {
            Image(
                preview,
                null,
                Modifier.size(96.dp).testTag("feed-photo-preview-ready:${reference.entryId}"),
                contentScale = ContentScale.Fit,
            )
        } else if (loaded) {
            Text(
                stringResource(R.string.feed_preview_unavailable),
                Modifier.padding(6.dp),
                style = KladdeTheme.typography.secondary,
                color = KladdeTheme.colors.secondaryText,
                textAlign = TextAlign.Center,
            )
        }
    }
}
