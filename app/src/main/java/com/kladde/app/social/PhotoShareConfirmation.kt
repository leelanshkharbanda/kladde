package com.kladde.app.social

import androidx.annotation.MainThread
import androidx.annotation.WorkerThread
import com.kladde.app.database.LinkedPhotoMetadata
import com.kladde.app.database.MediaDao

internal class PreparedSharePhoto private constructor(
    val request: PhotoShareConfirmation.Request,
    val selected: LinkedPhotoMetadata,
    private val sanitized: SanitizedPhoto,
) {
    val mime: String get() = sanitized.mime

    fun copyBytes(): ByteArray? = sanitized.copyBytes()

    internal fun clear() {
        sanitized.clear()
    }

    companion object {
        @WorkerThread
        fun fromSelectedBytes(
            request: PhotoShareConfirmation.Request,
            selected: LinkedPhotoMetadata,
            bytes: ByteArray,
        ): PreparedSharePhoto? {
            if (request.entryId != selected.entryId || request.mediaId != selected.mediaId ||
                bytes.size.toLong() != selected.byteCount
            ) {
                return null
            }
            return PhotoShareSanitizer.prepare(bytes)?.let { PreparedSharePhoto(request, selected, it) }
        }
    }
}

@MainThread
internal class PhotoShareConfirmation(
    private val media: MediaDao,
    private val isCurrent: (Request) -> Boolean,
) : AutoCloseable {
    class Request internal constructor(
        val entryId: String,
        val mediaId: String,
    )

    class Preview internal constructor(
        val request: Request,
        photo: PreparedSharePhoto,
    ) {
        internal val selected = photo.selected
        val mime: String = photo.mime
        private var image: PreparedSharePhoto? = photo

        fun copyBytes(): ByteArray? = image?.copyBytes()

        internal fun take(): PreparedSharePhoto? = image.also { image = null }

        internal fun clear() {
            image?.clear()
            image = null
        }
    }

    class Confirmed private constructor(
        private val photo: PreparedSharePhoto,
    ) {
        val entryId: String get() = photo.selected.entryId
        val mediaId: String get() = photo.selected.mediaId
        val mime: String get() = photo.mime

        fun copyBytes(): ByteArray? = photo.copyBytes()

        fun clear() {
            photo.clear()
        }

        companion object {
            suspend fun takeFrom(
                owner: PhotoShareConfirmation,
                preview: Preview,
            ): Confirmed? = owner.takeConfirmed(preview)?.let(::Confirmed)
        }
    }

    private var active: Request? = null
    private var displayed: Preview? = null
    private var closed = false

    fun begin(
        entryId: String,
        mediaId: String,
    ): Request? {
        val request = Request(entryId, mediaId)
        if (closed || !isCurrent(request)) return null
        clear()
        active = request
        return request
    }

    suspend fun resolve(request: Request): LinkedPhotoMetadata? {
        if (!owns(request)) return null
        val selected = media.findLinkedPhoto(request.entryId, request.mediaId)
        return selected.takeIf { owns(request) }
    }

    fun present(
        request: Request,
        photo: PreparedSharePhoto?,
    ): Preview? {
        if (active !== request || displayed != null || (photo != null && photo.request !== request)) {
            photo?.clear()
            return null
        }
        if (!owns(request) || photo == null) {
            photo?.clear()
            clear()
            return null
        }
        return Preview(request, photo).also { displayed = it }
    }

    fun cancel(request: Request) {
        if (active === request) clear()
    }

    suspend fun confirm(preview: Preview): Confirmed? = Confirmed.takeFrom(this, preview)

    override fun close() {
        closed = true
        clear()
    }

    private suspend fun takeConfirmed(preview: Preview): PreparedSharePhoto? {
        if (displayed !== preview) return null
        val latest = resolve(preview.request)
        if (displayed !== preview) return null
        val taken = if (latest == preview.selected) preview.take() else null
        clear()
        return taken
    }

    private fun owns(request: Request): Boolean = active === request && isCurrent(request)

    private fun clear() {
        displayed?.clear()
        displayed = null
        active = null
    }
}
