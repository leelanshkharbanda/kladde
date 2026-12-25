package com.kladde.app.gallery

import android.content.ContentResolver
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.provider.MediaStore.Images.Media
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.kladde.app.consent.JournalSource
import com.kladde.app.consent.SourceAccess
import com.kladde.app.consent.SourceConsentGate
import com.kladde.app.day.DayRequest
import com.kladde.app.day.DayWindow
import com.kladde.app.media.MediaSizeLimitException
import com.kladde.app.media.VaultBitmapCache
import com.kladde.app.photos.MAX_PHOTO_BYTES
import com.kladde.app.photos.PhotoBytes
import com.kladde.app.photos.VIEWER_MAX_EDGE
import com.kladde.app.photos.decodePhotoBytes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class MediaStoreDayGallery(
    context: Context,
    private val consent: SourceConsentGate,
) {
    private val resolver = context.applicationContext.contentResolver
    private val source = JournalSource.PHOTOS
    private val thumbnails = VaultBitmapCache(maxBytes = 8 * 1024 * 1024)

    init {
        consent.onInvalidate(source) { thumbnails.clear() }
    }

    private fun thumbKey(
        revision: Long,
        photo: LibraryPhoto,
        size: Size,
    ): String = "$revision:${photo.id.volume}:${photo.id.id}:${photo.generationModified}:${size.width}x${size.height}"

    fun cachedThumbnail(
        revision: Long,
        photo: LibraryPhoto,
        size: Size,
    ): ImageBitmap? {
        if (consent.status(source).revision != revision) return null
        return thumbnails.get(thumbKey(revision, photo, size))
    }

    suspend fun thumbnailImage(
        day: DayRequest,
        revision: Long,
        photo: LibraryPhoto,
        size: Size,
    ): ImageBitmap? {
        val key = thumbKey(revision, photo, size)
        cachedThumbnail(revision, photo, size)?.let { return it }
        val bitmap = thumbnail(day, photo, size)?.asImageBitmap() ?: return null
        if (consent.status(source).revision == revision) thumbnails.put(key, bitmap)
        return bitmap
    }

    // Publish exactly once inside the PHOTOS grant; do not wrap this in a second DaySourceGate read.
    suspend fun readPageAndPublish(
        day: DayRequest,
        cursor: GalleryCursor?,
        publish: (GalleryResult) -> Unit,
    ): Boolean = consent.read(source, load = { loadPage(day, cursor, it) }, publish = publish)

    suspend fun sampleAndPublish(
        day: DayRequest,
        limit: Int,
        publish: (List<LibraryPhoto>, Boolean) -> Unit,
    ): Boolean {
        require(limit in 1..3)
        return consent.read(source, load = { access ->
            val rows =
                readGalleryQuery { signal ->
                    resolver.queryGallery(galleryQuery(day.window).copy(count = limit + 1), signal)
                }
            val revision = consent.status(source).revision
            projectGalleryPage(day, revision, access.galleryAccess(), null, rows) as? GalleryResult.Ready
        }, publish = { result ->
            if (result != null) publish(result.photos.take(limit), result.photos.size > limit)
        })
    }

    fun changesWhenReadable(): Flow<Unit> = changes()

    fun onInvalidate(clear: () -> Unit) = consent.onInvalidate(source, clear)

    fun status() = consent.status(source)

    fun observeAccess() = consent.observe(source)

    fun observeFirstPage(day: DayRequest): Flow<GalleryResult> = observeGalleryPages(consent.observe(source), ::changes) { page(day) }

    suspend fun page(
        day: DayRequest,
        cursor: GalleryCursor? = null,
    ): GalleryResult {
        var loaded: GalleryResult = GalleryResult.Unavailable
        val published =
            consent.read(source, load = { access ->
                loadPage(day, cursor, access)
            }, publish = { loaded = it })
        return if (published) loaded else consent.status(source).galleryAbsence()
    }

    private suspend fun loadPage(
        day: DayRequest,
        cursor: GalleryCursor?,
        access: SourceAccess,
    ): GalleryResult {
        val revision = consent.status(source).revision
        if (cursor != null && !cursor.isCurrent(day, revision)) return GalleryResult.Unavailable
        val selection = galleryQuery(day.window, after = cursor?.after)
        val rows = readGalleryQuery { signal -> resolver.queryGallery(selection, signal) }
        val page = projectGalleryPage(day, revision, access.galleryAccess(), cursor?.after, rows)
        if (page !is GalleryResult.Ready || cursor != null) return page
        val count =
            if (page.next == null) {
                page.photos.size
            } else {
                readGalleryQuery { signal -> resolver.countVisibleGallery(selection, signal) }
                    ?.takeIf { it > page.photos.size }
            }
        return page.copy(visibleCount = count)
    }

    suspend fun thumbnail(
        day: DayRequest,
        photo: LibraryPhoto,
        size: Size,
    ): Bitmap? {
        require(size.width in 1..512 && size.height in 1..512)
        return withCurrentReference(day, photo) { uri ->
            readGalleryQuery { resolver.loadThumbnail(uri, size, it) }
        }
    }

    suspend fun preview(
        day: DayRequest,
        photo: LibraryPhoto,
    ): Bitmap? =
        withCurrentReference(day, photo) { uri ->
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                try {
                    resolver.openInputStream(uri)?.use { input ->
                        PhotoBytes().use { bytes ->
                            bytes.read(input, MAX_PHOTO_BYTES) { context.ensureActive() }
                            bytes.useContents { data, size ->
                                context.ensureActive()
                                decodePhotoBytes(data, size, VIEWER_MAX_EDGE)
                            }
                        }
                    }
                } catch (_: IOException) {
                    null
                } catch (_: MediaSizeLimitException) {
                    null
                }
            }
        }

    /** An explicit action consumes the reference within the current permission and MediaStore revision. */
    suspend fun <T> withCurrentReference(
        day: DayRequest,
        photo: LibraryPhoto,
        action: suspend (Uri) -> T,
    ): T? {
        var loaded: T? = null
        return if (consent.read(source, load = {
                val lookup = galleryQuery(day.window, id = photo.id)
                val current =
                    readGalleryQuery { signal -> resolver.queryGallery(lookup, signal) }
                        ?.singleOrNull()
                        ?.photo(day.window)
                if (current != photo) null else action(lookup.uri)
            }, publish = { loaded = it })
        ) {
            loaded
        } else {
            null
        }
    }

    private fun changes() =
        observeGalleryChanges { changed ->
            val observer =
                object : ContentObserver(null) {
                    override fun onChange(selfChange: Boolean) {
                        thumbnails.clear()
                        changed()
                    }
                }
            val registered =
                try {
                    resolver.registerContentObserver(externalImages(), true, observer)
                    true
                } catch (_: RuntimeException) {
                    false
                }
            Closeable { if (registered) resolver.unregisterContentObserver(observer) }
        }
}

private fun SourceAccess.galleryAccess() = if (this == SourceAccess.PARTIAL) GalleryAccess.SELECTED else GalleryAccess.FULL

internal suspend fun <T> readGalleryQuery(read: (CancellationSignal) -> T?): T? =
    withContext(Dispatchers.IO) {
        ensureActive()
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            try {
                continuation.resume(read(signal))
            } catch (cancelled: OperationCanceledException) {
                continuation.resumeWithException(CancellationException("Gallery query canceled", cancelled))
            } catch (cancelled: CancellationException) {
                continuation.resumeWithException(cancelled)
            } catch (denied: SecurityException) {
                continuation.resumeWithException(denied)
            } catch (_: IOException) {
                continuation.resume(null)
            } catch (_: RuntimeException) {
                continuation.resume(null)
            }
        }
    }

private fun externalImages() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)

internal data class GalleryQuery(
    val uri: Uri,
    val selection: String,
    val args: List<String>,
    val count: Int,
)

internal fun galleryQuery(
    window: DayWindow,
    id: LibraryPhotoId? = null,
    after: GalleryOrderKey? = null,
): GalleryQuery {
    require(id == null || after == null)
    val time = Media.DATE_TAKEN
    val i = Media._ID
    val v = Media.VOLUME_NAME
    val basis = "$time >= ? AND $time < ? AND $time > 0 AND ${Media.IS_PENDING} = 0 AND ${Media.IS_TRASHED} = 0"
    val start = window.start.toEpochMilli().toString()
    val end = window.endExclusive.toEpochMilli().toString()
    if (id != null) return GalleryQuery(Media.getContentUri(id.volume, id.id), basis, listOf(start, end), 2)
    if (after == null) return GalleryQuery(externalImages(), basis, listOf(start, end), GALLERY_PAGE_SIZE + 1)

    val boundary = "AND ($time > ? OR ($time = ? AND ($v > ? OR ($v = ? AND $i > ?))))"
    val millis = after.takenMs.toString()
    return GalleryQuery(
        externalImages(),
        "$basis $boundary",
        listOf(start, end, millis, millis, after.identity.volume, after.identity.volume, after.identity.id.toString()),
        GALLERY_PAGE_SIZE + 1,
    )
}

private fun ContentResolver.queryGallery(
    request: GalleryQuery,
    signal: CancellationSignal,
): List<GalleryRow>? {
    val args =
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, request.selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, request.args.toTypedArray())
            putStringArray(ContentResolver.QUERY_ARG_SORT_COLUMNS, arrayOf(Media.DATE_TAKEN, Media.VOLUME_NAME, Media._ID))
            putInt(ContentResolver.QUERY_ARG_SORT_DIRECTION, ContentResolver.QUERY_SORT_DIRECTION_ASCENDING)
            putInt(ContentResolver.QUERY_ARG_LIMIT, request.count)
        }
    return query(request.uri, galleryProjection, args, signal)?.use {
        it.readGalleryRows(request.count, signal::throwIfCanceled)
    }
}

private val galleryProjection = arrayOf(Media.VOLUME_NAME, Media._ID, Media.DATE_TAKEN, Media.GENERATION_MODIFIED)

private fun ContentResolver.countVisibleGallery(
    request: GalleryQuery,
    signal: CancellationSignal,
): Int? {
    val args =
        Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, request.selection)
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, request.args.toTypedArray())
        }
    return query(request.uri, arrayOf(Media._ID), args, signal)?.use { it.count }
}

internal fun Cursor.readGalleryRows(
    limit: Int,
    checkCancelled: () -> Unit,
): List<GalleryRow> {
    val (volume, id, taken, generation) = galleryProjection.map(::getColumnIndexOrThrow)
    return buildList {
        while (size < limit) {
            checkCancelled()
            if (!moveToNext()) break
            checkCancelled()
            add(GalleryRow(getString(volume), getLong(id), nullLong(taken), nullLong(generation)))
        }
    }
}

private fun Cursor.nullLong(column: Int): Long? = if (isNull(column)) null else getLong(column)
