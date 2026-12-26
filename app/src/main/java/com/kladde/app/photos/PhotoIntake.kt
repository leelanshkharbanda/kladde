package com.kladde.app.photos

import android.content.ContentResolver
import android.net.Uri
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.MediaKind
import com.kladde.app.entries.DraftId
import com.kladde.app.entries.EntriesRepository
import com.kladde.app.media.DraftMediaClosedException
import com.kladde.app.media.EncryptedMediaStore
import com.kladde.app.media.MediaOwner
import com.kladde.app.media.MediaSizeLimitException
import com.kladde.app.media.UnsupportedMediaTypeException
import com.kladde.app.media.writeTimelinePreview
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.time.ZoneId

internal const val MAX_SELECTED_PHOTOS = 10
internal val MAX_PHOTO_BYTES = EncryptedMediaStore.limit(MediaKind.IMAGE).toInt()

internal enum class PhotoRejection { INVALID_IMAGE, TOO_LARGE, SOURCE_UNAVAILABLE, STORAGE_UNAVAILABLE, DRAFT_CLOSED }

internal sealed interface PhotoItem {
    data class Attached(
        val mediaId: String,
    ) : PhotoItem

    data class Rejected(
        val reason: PhotoRejection,
    ) : PhotoItem
}

internal class PhotoIntake(
    private val database: KladdeDatabase,
    private val session: VaultSession,
) {
    private val entries = EntriesRepository(database)

    fun begin(
        draft: DraftId,
        source: PhotoSource,
    ): PhotoRequest? = if (session.isOpen) PhotoRequest(draft, session, source) else null

    suspend fun attachSelected(
        request: PhotoRequest,
        resolver: ContentResolver,
        uris: List<Uri>,
        metadataZone: ZoneId? = null,
        onMetadata: ((PhotoMetadata) -> Unit)? = null,
    ): List<PhotoItem> {
        val result =
            readSelection(request, uris, resolver::openInputStream, metadataZone, onMetadata)
                ?: throw CancellationException("Photo selection is no longer current")
        if (result.any { it is PhotoItem.Rejected && it.reason == PhotoRejection.DRAFT_CLOSED }) {
            throw CancellationException("Photo draft is no longer active")
        }
        return result
    }

    internal suspend fun attachSelected(
        request: PhotoRequest,
        uris: List<Uri>,
        open: (Uri) -> InputStream?,
    ): List<PhotoItem> = readSelection(request, uris, open, null, null).orEmpty()

    private suspend fun readSelection(
        request: PhotoRequest,
        uris: List<Uri>,
        open: (Uri) -> InputStream?,
        metadataZone: ZoneId?,
        onMetadata: ((PhotoMetadata) -> Unit)?,
    ): List<PhotoItem>? =
        importInSession {
            if (!request.claim(session, PhotoSource.PICKER)) return@importInSession null
            if (uris.size > MAX_SELECTED_PHOTOS) return@importInSession emptyList()
            var reportedMoment = false
            var reportedPlace = false
            uris.distinct().map { uri ->
                checkActive()
                if (!entries.hasDraft(request.draftId)) return@map PhotoItem.Rejected(PhotoRejection.DRAFT_CLOSED)
                if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.isNullOrEmpty()) {
                    return@map PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE)
                }
                PhotoBytes().use { bytes ->
                    val context = currentCoroutineContext()
                    try {
                        checkActive()
                        val source = open(uri) ?: return@use PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE)
                        source.use {
                            bytes.read(it, MAX_PHOTO_BYTES) {
                                context.ensureActive()
                                if (!session.isOpen) throw CancellationException("Vault session is closed")
                            }
                        }
                    } catch (_: MediaSizeLimitException) {
                        return@use PhotoItem.Rejected(PhotoRejection.TOO_LARGE)
                    } catch (_: SecurityException) {
                        return@use PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE)
                    } catch (_: IOException) {
                        return@use PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE)
                    }
                    bytes.useContents { data, size ->
                        val item = attach(request.draftId, data, size)
                        if (item is PhotoItem.Attached &&
                            (!reportedMoment || !reportedPlace) &&
                            metadataZone != null &&
                            onMetadata != null
                        ) {
                            val metadata = readAllPhotoMetadata(data, size, metadataZone)
                            val moment = metadata.moment?.takeUnless { reportedMoment }
                            val place = metadata.place?.takeUnless { reportedPlace }
                            if (moment != null || place != null) {
                                if (moment != null) reportedMoment = true
                                if (place != null) reportedPlace = true
                                onMetadata(PhotoMetadata(moment, place, moment != null && metadata.momentUsesFallbackZone))
                            }
                        }
                        item
                    }
                }
            }
        }

    suspend fun attachCamera(
        request: PhotoRequest,
        source: InputStream,
        metadataZone: ZoneId? = null,
        onMetadata: ((PhotoMetadata) -> Unit)? = null,
    ): PhotoItem? =
        importInSession {
            if (!request.claim(session, PhotoSource.CAMERA)) return@importInSession null
            if (!entries.hasDraft(request.draftId)) return@importInSession PhotoItem.Rejected(PhotoRejection.DRAFT_CLOSED)
            PhotoBytes().use { bytes ->
                val context = currentCoroutineContext()
                try {
                    bytes.read(source, MAX_PHOTO_BYTES) {
                        context.ensureActive()
                        if (!session.isOpen) throw CancellationException("Vault session is closed")
                    }
                } catch (_: MediaSizeLimitException) {
                    return@use PhotoItem.Rejected(PhotoRejection.TOO_LARGE)
                } catch (_: IOException) {
                    return@use PhotoItem.Rejected(PhotoRejection.SOURCE_UNAVAILABLE)
                }
                bytes.useContents { data, size ->
                    val item = attach(request.draftId, data, size, expectedMime = "image/jpeg")
                    if (item is PhotoItem.Attached && metadataZone != null && onMetadata != null) {
                        val metadata = readAllPhotoMetadata(data, size, metadataZone)
                        if (metadata.moment != null || metadata.place != null) onMetadata(metadata)
                    }
                    item
                }
            }
        }

    private suspend fun attach(
        draft: DraftId,
        bytes: ByteArray,
        size: Int,
        expectedMime: String? = null,
    ): PhotoItem {
        checkActive()
        return try {
            inspectPhoto(bytes, size).use { validated ->
                val photo = validated.image
                if (expectedMime != null && photo.mime != expectedMime) throw InvalidPhotoException()
                checkActive()
                val row =
                    database.media.importImage(
                        MediaOwner.Draft(draft.value),
                        bytes.inputStream(0, size),
                        photo.width,
                        photo.height,
                        photo.mime,
                    )
                // A derived preview must never gate durability of the original.
                try {
                    checkActive()
                    writeTimelinePreview(database.media, row.id, validated.bitmap)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    checkActive()
                }
                PhotoItem.Attached(row.id)
            }
        } catch (_: DraftMediaClosedException) {
            PhotoItem.Rejected(PhotoRejection.DRAFT_CLOSED)
        } catch (_: InvalidPhotoException) {
            PhotoItem.Rejected(PhotoRejection.INVALID_IMAGE)
        } catch (_: UnsupportedMediaTypeException) {
            PhotoItem.Rejected(PhotoRejection.INVALID_IMAGE)
        } catch (_: MediaSizeLimitException) {
            PhotoItem.Rejected(PhotoRejection.TOO_LARGE)
        } catch (_: IOException) {
            PhotoItem.Rejected(PhotoRejection.STORAGE_UNAVAILABLE)
        }
    }

    private suspend fun <T> importInSession(import: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            checkActive()
            try {
                import().also { checkActive() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: IllegalStateException) {
                checkActive()
                throw failure
            }
        }

    private suspend fun checkActive() {
        currentCoroutineContext().ensureActive()
        if (!session.isOpen) throw CancellationException("Vault session is closed")
    }
}
