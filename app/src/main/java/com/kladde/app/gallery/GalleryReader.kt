package com.kladde.app.gallery

import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceStatus
import com.kladde.app.day.DayEventTime
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DaySource
import com.kladde.app.day.DaySourceId
import com.kladde.app.day.DaySourceRow
import com.kladde.app.day.DaySourceState
import com.kladde.app.day.DaySourceValue
import com.kladde.app.day.DayWindow
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.transformLatest
import java.time.Instant

internal data class LibraryPhotoId(
    val volume: String,
    val id: Long,
) {
    init {
        require(volume.isNotBlank() && id > 0)
    }
}

internal data class GalleryOrderKey(
    val takenMs: Long,
    val identity: LibraryPhotoId,
)

internal data class LibraryPhoto(
    val key: GalleryOrderKey,
    val generationModified: Long?,
) {
    val id get() = key.identity

    fun dayRow() =
        DaySourceRow(
            DaySourceId(DaySource.LIBRARY_PHOTOS, id.volume, id.id.toString()),
            DayEventTime.At(Instant.ofEpochMilli(key.takenMs)),
        )
}

internal data class GalleryCursor(
    val day: DayRequest,
    val grantRevision: Long,
    val after: GalleryOrderKey,
) {
    fun isCurrent(
        day: DayRequest,
        revision: Long,
    ): Boolean = this.day == day && grantRevision == revision
}

internal enum class GalleryAccess { FULL, SELECTED }

internal sealed interface GalleryResult {
    data object Disabled : GalleryResult

    data object Loading : GalleryResult

    data object Denied : GalleryResult

    data object Unavailable : GalleryResult

    data class Ready(
        val access: GalleryAccess,
        val photos: List<LibraryPhoto>,
        val next: GalleryCursor?,
        val visibleCount: Int? = null,
    ) : GalleryResult

    fun dayState(): DaySourceState.Complete =
        when (this) {
            Disabled, Denied -> {
                DaySourceState.Denied
            }

            Loading, Unavailable -> {
                DaySourceState.Unavailable(DaySourceState.Reason.FAILED)
            }

            is Ready -> {
                if (photos.isEmpty()) {
                    DaySourceState.Empty
                } else {
                    DaySourceState.Ready(DaySourceValue.Rows(photos.map(LibraryPhoto::dayRow)))
                }
            }
        }
}

internal data class GalleryRow(
    val volume: String?,
    val id: Long,
    val takenMs: Long?,
    val generationModified: Long?,
)

internal fun GalleryRow.photo(window: DayWindow): LibraryPhoto? {
    val millis = takenMs?.takeIf { it > 0 } ?: return null
    if (!window.contains(Instant.ofEpochMilli(millis))) return null
    val key = LibraryPhotoId(volume?.takeIf(String::isNotBlank) ?: return null, id.takeIf { it > 0 } ?: return null)
    return LibraryPhoto(GalleryOrderKey(millis, key), generationModified)
}

internal const val GALLERY_PAGE_SIZE = 48

private val photoOrder =
    compareBy<GalleryOrderKey>(GalleryOrderKey::takenMs)
        .thenBy { it.identity.volume }
        .thenBy { it.identity.id }

internal fun projectGalleryPage(
    day: DayRequest,
    revision: Long,
    access: GalleryAccess,
    after: GalleryOrderKey?,
    rows: List<GalleryRow>?,
): GalleryResult {
    if (rows == null || rows.size > GALLERY_PAGE_SIZE + 1) return GalleryResult.Unavailable
    val photos = rows.map { it.photo(day.window) ?: return GalleryResult.Unavailable }
    var previous = after
    for (photo in photos) {
        if (previous?.let { photoOrder.compare(it, photo.key) >= 0 } == true) return GalleryResult.Unavailable
        previous = photo.key
    }
    val page = photos.take(GALLERY_PAGE_SIZE)
    val next = if (photos.size > GALLERY_PAGE_SIZE) GalleryCursor(day, revision, page.last().key) else null
    return GalleryResult.Ready(access, page, next)
}

internal fun SourceStatus.galleryAbsence(): GalleryResult =
    when {
        !enabled -> GalleryResult.Disabled
        access == SourceAccess.REQUESTING -> GalleryResult.Loading
        access.allowsRead(JournalSource.PHOTOS) -> GalleryResult.Unavailable
        else -> GalleryResult.Denied
    }

@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeGalleryPages(
    state: Flow<SourceStatus>,
    changes: () -> Flow<Unit>,
    load: suspend () -> GalleryResult,
): Flow<GalleryResult> =
    state.map { it.access.allowsRead(JournalSource.PHOTOS) }.distinctUntilChanged().flatMapLatest { allowed ->
        if (!allowed) {
            state.map(SourceStatus::galleryAbsence)
        } else {
            merge(changes(), state.map { Unit }).conflate().transformLatest {
                emit(GalleryResult.Loading)
                emit(load())
            }
        }
    }
