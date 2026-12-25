package com.kladde.app.gallery

import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.kladde.app.R
import com.kladde.app.consent.JournalSource
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceRequest
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DayTimelineLanes
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import com.kladde.app.design.MetadataPill
import com.kladde.app.photos.LoadedPhoto
import com.kladde.app.photos.PhotoViewerSurface
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal enum class GalleryAttachment { ATTACHED, OTHER_DAY_DRAFT, UNAVAILABLE }

internal class DayPhotoLane(
    private val sources: DayTimelineLanes,
    val revision: Long,
) {
    val request get() = sources.request
    var photos by mutableStateOf<List<LibraryPhoto>>(emptyList())
        private set
    private var photosByRowId by mutableStateOf<Map<DaySourceId, LibraryPhoto>>(emptyMap())
    var count by mutableStateOf<Int?>(null)
        private set

    fun photoFor(id: DaySourceId): LibraryPhoto? = photosByRowId[id]

    var cursor by mutableStateOf<GalleryCursor?>(null)
        private set
    var selected by mutableStateOf<LibraryPhotoId?>(null)
    var isFirstPage by mutableStateOf(true)
        private set

    @Volatile private var lastTicket: DaySourceRequest? = null
    private var loadToken: Any? = null

    fun invalidate() {
        loadToken = null
        selected = null
        photos = emptyList()
        photosByRowId = emptyMap()
        cursor = null
        count = null
        lastTicket?.let(sources::invalidate)
        lastTicket = null
    }

    suspend fun load(
        gallery: MediaStoreDayGallery,
        after: GalleryCursor?,
        isCurrent: () -> Boolean,
    ) {
        if (!isCurrent() || gallery.status().revision != revision) return
        if (after != null && (cursor != after || loadToken != null)) return
        val task = Any()
        loadToken = task
        selected = null
        if (after == null) count = null
        photos = emptyList()
        photosByRowId = emptyMap()
        cursor = null
        val ticket = sources.load(DaySource.LIBRARY_PHOTOS)
        lastTicket = ticket
        try {
            val published =
                gallery.readPageAndPublish(request, after) { result ->
                    if (!isCurrent() || loadToken !== task) return@readPageAndPublish
                    if (!sources.publish(ticket, result.dayState())) return@readPageAndPublish
                    if (result is GalleryResult.Ready) {
                        photos = result.photos
                        photosByRowId = result.photos.associateBy { it.dayRow().id }
                        cursor = result.next
                        if (after == null) count = result.visibleCount
                        isFirstPage = after == null
                    }
                }
            if (!published && isCurrent() && loadToken === task) {
                sources.publish(ticket, gallery.status().galleryAbsence().dayState())
            }
        } finally {
            if (loadToken === task) loadToken = null
        }
    }
}

@Composable
internal fun rememberDayPhotoLane(
    gallery: MediaStoreDayGallery,
    sources: DayTimelineLanes,
    isCurrent: () -> Boolean,
): DayPhotoLane {
    val status by gallery.observeAccess().collectAsState(initial = gallery.status())
    val current by rememberUpdatedState(isCurrent)
    val lane = remember(gallery, sources, status) { DayPhotoLane(sources, status.revision) }
    DisposableEffect(lane) {
        val invalidation = gallery.onInvalidate(lane::invalidate)
        onDispose { invalidation.close() }
    }
    LaunchedEffect(lane) {
        if (status.access.allowsRead(JournalSource.PHOTOS)) {
            gallery.changesWhenReadable().collectLatest { lane.load(gallery, null, current) }
        }
    }
    return lane
}

@Composable
internal fun DayLibraryCount(lane: DayPhotoLane) {
    val count = lane.count ?: return
    MetadataPill(
        pluralStringResource(R.plurals.day_library_photo_count, count, count),
        backgroundColor = KladdeTheme.colors.pillPhotosBg,
    )
}

@Composable
internal fun DayPhotoPaging(
    lane: DayPhotoLane,
    gallery: MediaStoreDayGallery,
    isCurrent: () -> Boolean,
) {
    val scope = rememberCoroutineScope()
    val next = lane.cursor
    if (next != null) {
        TextButton(onClick = { scope.launch { lane.load(gallery, next, isCurrent) } }) {
            Text(stringResource(R.string.day_library_more))
        }
    }
    if (!lane.isFirstPage) {
        TextButton(onClick = { scope.launch { lane.load(gallery, null, isCurrent) } }) {
            Text(stringResource(R.string.day_library_first))
        }
    }
}

@Composable
internal fun DayLibraryPhotoRow(
    gallery: MediaStoreDayGallery,
    lane: DayPhotoLane,
    entry: DaySourceRow,
    time: String,
) {
    val photo = lane.photoFor(entry.id) ?: return
    val day = lane.request
    val image = rememberLibraryImage(gallery, day, lane.revision, photo, preview = false)
    Row(
        Modifier
            .heightIn(min = KladdeSpacing.minTouchTarget)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.day_library_open)) {
                lane.selected = photo.id
            }.padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(52.dp).clip(RoundedCornerShape(9.dp)).background(KladdeTheme.colors.pillPhotosBg),
            contentAlignment = Alignment.Center,
        ) {
            when (image) {
                LoadedPhoto.Loading -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                is LoadedPhoto.Ready -> Image(image.bitmap, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
                LoadedPhoto.Unavailable -> Unit
            }
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.day_source_library), style = KladdeTheme.typography.rowTitle, color = KladdeTheme.colors.mainText)
            Text(
                if (image == LoadedPhoto.Unavailable) stringResource(R.string.photo_unavailable) else time,
                style = KladdeTheme.typography.secondary,
                color = KladdeTheme.colors.secondaryText,
            )
        }
    }
}

@Composable
internal fun rememberLibraryImage(
    gallery: MediaStoreDayGallery,
    day: DayRequest,
    revision: Long,
    photo: LibraryPhoto,
    preview: Boolean,
): LoadedPhoto =
    key(gallery, day, revision, photo, preview) {
        val cached = if (!preview) gallery.cachedThumbnail(revision, photo, Size(192, 192)) else null
        produceState<LoadedPhoto>(if (cached != null) LoadedPhoto.Ready(cached) else LoadedPhoto.Loading) {
            if (value is LoadedPhoto.Ready) return@produceState
            if (gallery.status().revision == revision) {
                val bitmap =
                    if (preview) {
                        gallery.preview(day, photo)?.asImageBitmap()
                    } else {
                        gallery.thumbnailImage(day, revision, photo, Size(192, 192))
                    }
                if (gallery.status().revision == revision) {
                    value = bitmap?.let { LoadedPhoto.Ready(it) } ?: LoadedPhoto.Unavailable
                }
            }
        }.value
    }

@Composable
internal fun DayGalleryViewer(
    gallery: MediaStoreDayGallery,
    lane: DayPhotoLane,
    isCurrent: () -> Boolean,
    attach: suspend (LibraryPhoto, () -> Boolean) -> GalleryAttachment,
    onAttached: () -> Unit,
) {
    val selected = lane.selected ?: return
    val photos = lane.photos
    val index = photos.indexOfFirst { it.id == selected }
    if (index < 0 || gallery.status().revision != lane.revision) return
    key(lane, selected, photos) {
        val scope = rememberCoroutineScope()
        var attaching by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<GalleryAttachment?>(null) }

        fun current() = isCurrent() && lane.selected == selected && gallery.status().revision == lane.revision
        PhotoViewerSurface(photos.size, index, onClose = { lane.selected = null }, action = { page ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(
                    enabled = !attaching,
                    onClick = {
                        val photo = photos.getOrNull(page)
                        if (photo != null && current() && !attaching) {
                            attaching = true
                            failure = null
                            scope.launch {
                                try {
                                    val result = attach(photo, ::current)
                                    if (current()) {
                                        if (result == GalleryAttachment.ATTACHED) onAttached() else failure = result
                                    }
                                } finally {
                                    attaching = false
                                }
                            }
                        }
                    },
                    modifier = Modifier.heightIn(min = KladdeSpacing.minTouchTarget),
                ) {
                    Text(
                        stringResource(if (attaching) R.string.day_library_attaching else R.string.day_library_attach),
                        color = Color.White,
                    )
                }
                failure?.let {
                    Text(
                        stringResource(
                            if (it == GalleryAttachment.OTHER_DAY_DRAFT) {
                                R.string.day_library_other_draft
                            } else {
                                R.string.photo_unavailable
                            },
                        ),
                        color = Color.White,
                    )
                }
            }
        }) { page -> rememberLibraryImage(gallery, lane.request, lane.revision, photos[page], preview = true) }
    }
}
