package com.kladde.app.media

import android.content.Context
import android.system.Os
import android.system.OsConstants
import androidx.room.withTransaction
import com.google.crypto.tink.StreamingAead
import com.kladde.app.database.DraftMediaEntity
import com.kladde.app.database.EntryMediaEntity
import com.kladde.app.database.KladdeDatabase
import com.kladde.app.database.LinkedPhotoMetadata
import com.kladde.app.database.MediaEntity
import com.kladde.app.database.MediaKind
import com.kladde.app.importer.DetachedRestoreContext
import com.kladde.app.search.SearchIndex
import com.kladde.app.vault.VaultSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.security.GeneralSecurityException
import java.util.concurrent.ConcurrentHashMap

class MediaRepository private constructor(
    private val database: KladdeDatabase,
    private val session: VaultSession,
    private val files: EncryptedMediaStore,
    private val operations: MediaReadWriteLock,
    private val restoreOnly: Boolean = false,
) : Closeable {
    private val media = database.mediaDao()
    private val storage = database.mediaStorageDao()
    private val pins = mutableMapOf<String, Int>()
    private val keysets = mutableMapOf<Int, StreamingAead>()
    private val streams = mutableSetOf<InputStream>()
    private val lifetime = Any()
    private var closed = false
    internal val bitmaps = VaultBitmapCache()

    internal var onPublishStep: (PublishStep) -> Unit = {}
    internal var onReadObject: ((MediaPurpose, Long) -> Unit)? = null

    suspend fun importImage(
        owner: MediaOwner,
        input: InputStream,
        widthPx: Int,
        heightPx: Int,
        declaredMime: String? = null,
    ): MediaEntity = import(owner, input, declaredMime, MediaShape.Image(widthPx, heightPx))

    suspend fun importAudio(
        owner: MediaOwner,
        input: InputStream,
        durationMs: Long,
        declaredMime: String? = null,
    ): MediaEntity = import(owner, input, declaredMime, MediaShape.Audio(durationMs))

    private sealed interface MediaShape {
        val kind: MediaKind

        data class Image(
            val width: Int,
            val height: Int,
        ) : MediaShape {
            override val kind = MediaKind.IMAGE
        }

        data class Audio(
            val durationMs: Long,
        ) : MediaShape {
            override val kind = MediaKind.AUDIO
        }
    }

    private suspend fun import(
        owner: MediaOwner,
        input: InputStream,
        mime: String?,
        shape: MediaShape,
    ): MediaEntity =
        tracked(input).use { source ->
            serialized {
                val (version, key) = currentKey()
                val purpose = purpose(owner)
                when (shape) {
                    is MediaShape.Image -> {
                        require(shape.width > 0 && shape.height > 0) { "Invalid image dimensions" }
                    }

                    is MediaShape.Audio -> {
                        require(shape.durationMs > 0 && purpose == MediaPurpose.ATTACHMENT) {
                            "Invalid audio owner or duration"
                        }
                    }
                }
                val stored = write(source, shape.kind, mime, purpose, key, onPublishStep)
                source.close()
                val row =
                    MediaEntity(
                        id = stored.id,
                        kind = shape.kind.code,
                        mime = stored.mime,
                        byteCount = stored.byteCount,
                        widthPx = (shape as? MediaShape.Image)?.width,
                        heightPx = (shape as? MediaShape.Image)?.height,
                        durationMs = (shape as? MediaShape.Audio)?.durationMs,
                        createdMs = System.currentTimeMillis(),
                        purpose = purpose.code,
                        keyVersion = version,
                    )
                try {
                    database.withTransaction {
                        checkOpen()
                        if (owner is MediaOwner.Draft && database.draftDao().getById(owner.id) == null) {
                            throw DraftMediaClosedException()
                        }
                        media.insert(row)
                        addReference(owner, row.id)
                        onPublishStep(PublishStep.OWNERSHIP_WRITTEN)
                    }
                } catch (missing: PersonMissingException) {
                    files.delete(stored.id)
                    throw missing
                }
                onPublishStep(PublishStep.COMMITTED)
                row
            }
        }

    // Keep entry and draft writes inside this Room transaction. Calling back into media would reacquire its lock.
    suspend fun <T> withReadyAttachments(
        ids: Collection<String>,
        commit: suspend KladdeDatabase.() -> T,
    ): T =
        serialized {
            val verified =
                ids.toSet().map { id ->
                    val row = media.getById(id) ?: throw UnavailableMediaException(id, MediaReadResult.Reason.NO_RECORD)
                    if (row.purpose != MediaPurpose.ATTACHMENT.code) {
                        throw UnavailableMediaException(id, MediaReadResult.Reason.UNREADABLE)
                    }
                    requireComplete(row, MediaPurpose.ATTACHMENT)
                    row
                }
            database.withTransaction {
                checkOpen()
                verified.forEach { row ->
                    val current =
                        media.getById(row.id)
                            ?: throw UnavailableMediaException(row.id, MediaReadResult.Reason.NO_RECORD)
                    if (!files.exists(row.id)) {
                        throw UnavailableMediaException(row.id, MediaReadResult.Reason.MISSING_FILE)
                    }
                    if (current != row) {
                        throw UnavailableMediaException(row.id, MediaReadResult.Reason.UNREADABLE)
                    }
                }
                database.commit()
            }
        }

    suspend fun link(
        owner: MediaOwner,
        id: String,
    ) = serialized {
        val expectedPurpose = purpose(owner)
        val row = requireNotNull(media.getById(id)) { "Media record does not exist" }
        require(row.purpose == expectedPurpose.code) { "Media purpose does not match its owner" }
        requireComplete(row, expectedPurpose)
        database.withTransaction {
            checkOpen()
            val current = requireNotNull(media.getById(id)) { "Media record does not exist" }
            require(current.purpose == expectedPurpose.code) { "Media purpose does not match its owner" }
            check(files.exists(id)) { "Media file is missing" }
            addReference(owner, id)
        }
    }

    suspend fun unlink(
        owner: MediaOwner,
        id: String,
    ) = serialized {
        database.withTransaction {
            when (owner) {
                is MediaOwner.Draft -> {
                    val old = database.draftDao().getDraftMedia(owner.id)
                    if (old.any { it.mediaId == id }) {
                        database.draftDao().clearDraftMedia(owner.id)
                        database.draftDao().insertDraftMedia(
                            old
                                .filterNot { it.mediaId == id }
                                .mapIndexed { position, item -> item.copy(position = position) },
                        )
                    }
                }

                is MediaOwner.Entry -> {
                    val old = media.getEntryMedia(owner.id)
                    if (old.any { it.mediaId == id }) {
                        media.clearEntryMedia(owner.id)
                        media.insertEntryMedia(
                            old
                                .filterNot { it.mediaId == id }
                                .mapIndexed { position, item -> item.copy(position = position) },
                        )
                        if (media.getTranscript(id) != null) SearchIndex(database).refresh(owner.id)
                    }
                }

                MediaOwner.Profile -> {
                    if (database.peopleDao().getProfile()?.avatarId == id) {
                        storage.setProfileAvatar(null, System.currentTimeMillis())
                    } else {
                        Unit
                    }
                }

                is MediaOwner.Person -> {
                    if (database.peopleDao().getPersonById(owner.id)?.avatarId == id) {
                        storage.setPersonAvatar(owner.id, null, System.currentTimeMillis())
                    } else {
                        Unit
                    }
                }
            }
            Unit
        }
    }

    internal suspend fun voiceDurations(ids: Collection<String>): Map<String, Long> =
        readInSession(emptyMap()) {
            if (ids.isEmpty()) return@readInSession emptyMap()
            media
                .getByIds(ids.toList())
                .mapNotNull { row ->
                    row.durationMs?.takeIf { row.kind == MediaKind.AUDIO.code }?.let { row.id to it }
                }.toMap()
        }

    internal suspend fun restoreDetachedOriginal(
        row: MediaEntity,
        input: InputStream,
    ) = tracked(input).use { source ->
        serialized {
            check(restoreOnly) { "Restore originals may only enter detached staging" }
            check(media.getById(row.id) == null && !files.exists(row.id)) { "Restore original already exists" }
            val kind = MediaKind.entries.single { it.code == row.kind }
            val purpose = MediaPurpose.entries.single { it.code == row.purpose && it != MediaPurpose.THUMBNAIL }
            val (version, key) = currentKey()
            val caller = currentCoroutineContext()
            val stored =
                files.write(
                    source,
                    kind,
                    row.mime,
                    purpose,
                    key,
                    maxBytes = row.byteCount,
                    objectId = row.id,
                    checkActive = {
                        caller.ensureActive()
                        checkOpen()
                    },
                )
            try {
                check(stored.byteCount == row.byteCount && stored.mime == row.mime) { "Unexpected original" }
                media.insert(row.copy(keyVersion = version))
            } catch (failed: Exception) {
                files.delete(stored.id)
                throw failed
            }
        }
    }

    suspend fun openMedia(id: String): MediaReadResult =
        readInSession {
            val row = media.getById(id) ?: return@readInSession unavailable(MediaReadResult.Reason.NO_RECORD)
            val purpose =
                MediaPurpose.entries.firstOrNull { it.code == row.purpose && it != MediaPurpose.THUMBNAIL }
                    ?: return@readInSession unavailable(MediaReadResult.Reason.UNREADABLE)
            read(id, purpose, row.keyVersion, row.byteCount)
        }

    internal suspend fun readSelectedPublishedPhoto(selected: LinkedPhotoMetadata): ByteArray? =
        readInSession<ByteArray?>(null) {
            if (selected.byteCount !in 1..EncryptedMediaStore.limit(MediaKind.IMAGE)) return@readInSession null
            val current = media.findLinkedPhoto(selected.entryId, selected.mediaId)
            if (current != selected) return@readInSession null
            val row = media.getById(selected.mediaId) ?: return@readInSession null
            val context = currentCoroutineContext()
            val bytes = ByteArray(selected.byteCount.toInt())
            var completed = false
            try {
                requiredReader(row, MediaPurpose.ATTACHMENT).use { input ->
                    var offset = 0
                    while (offset < bytes.size) {
                        context.ensureActive()
                        val count = input.read(bytes, offset, bytes.size - offset)
                        if (count <= 0) return@readInSession null
                        offset += count
                    }
                    context.ensureActive()
                    if (input.read() != -1) return@readInSession null
                }
                if (media.findLinkedPhoto(selected.entryId, selected.mediaId) != selected) return@readInSession null
                if (!isOpen()) return@readInSession null
                completed = true
                bytes
            } catch (_: IOException) {
                null
            } catch (_: UnavailableMediaException) {
                null
            } finally {
                if (!completed) bytes.fill(0)
            }
        }

    suspend fun writeThumbnail(
        sourceId: String,
        input: InputStream,
        declaredMime: String? = null,
    ) = tracked(input).use { source ->
        serialized {
            val original = requireNotNull(media.getById(sourceId))
            require(original.kind == MediaKind.IMAGE.code && files.exists(sourceId))
            val (version, key) = currentKey()
            val context = currentCoroutineContext()
            val thumb =
                files.write(
                    source,
                    MediaKind.IMAGE,
                    declaredMime,
                    MediaPurpose.THUMBNAIL,
                    key,
                    maxBytes = TIMELINE_PREVIEW_MAX_BYTES.toLong(),
                    checkpoint = onPublishStep,
                ) {
                    context.ensureActive()
                    checkOpen()
                }
            source.close()
            context.ensureActive()
            checkOpen()
            storage.writeThumbnail(MediaThumbnailEntity(sourceId, thumb.id, thumb.byteCount, version))
        }
    }

    suspend fun openThumbnail(sourceId: String): MediaReadResult =
        readInSession {
            val thumb = storage.thumbnail(sourceId) ?: return@readInSession unavailable(MediaReadResult.Reason.NO_RECORD)
            read(thumb.objectId, MediaPurpose.THUMBNAIL, thumb.keyVersion, thumb.byteCount)
        }

    internal suspend fun openLinkedThumbnail(
        entryId: String,
        sourceId: String,
        objectId: String,
    ): TimelinePreviewSource? =
        readInSession<TimelinePreviewSource?>(null) {
            if (media.findLinkedPhoto(entryId, sourceId) == null || !files.exists(sourceId)) return@readInSession null
            ownedThumbnail(sourceId, objectId)
        }

    internal suspend fun openDraftPhotoThumbnail(
        draftId: String,
        sourceId: String,
        preferDerivative: Boolean = true,
    ): DraftPhotoSource =
        readInSession<DraftPhotoSource>(DraftPhotoSource.Unavailable) {
            val original =
                media.findLinkedDraftImage(draftId, sourceId)?.takeIf {
                    it.byteCount in 1..EncryptedMediaStore.limit(MediaKind.IMAGE)
                } ?: return@readInSession DraftPhotoSource.Unavailable
            if (!files.exists(sourceId)) return@readInSession DraftPhotoSource.Unavailable
            if (preferDerivative) {
                ownedThumbnail(sourceId, expectedObjectId = null)?.let { return@readInSession DraftPhotoSource.Derived(it) }
            }
            bitmaps.get(originalThumbnailCacheKey(sourceId, ORIGINAL_THUMBNAIL_MAX_EDGE))?.let {
                return@readInSession DraftPhotoSource.LegacyCached(it)
            }
            val ready = read(sourceId, MediaPurpose.ATTACHMENT, original.keyVersion, original.byteCount) as? MediaReadResult.Ready
            if (ready != null) DraftPhotoSource.LegacyOriginal(ready) else DraftPhotoSource.Unavailable
        }

    private suspend fun ownedThumbnail(
        sourceId: String,
        expectedObjectId: String?,
    ): TimelinePreviewSource? {
        val thumb =
            storage.thumbnail(sourceId)?.takeIf {
                (expectedObjectId == null || it.objectId == expectedObjectId) &&
                    it.byteCount in 1..TIMELINE_PREVIEW_MAX_BYTES.toLong()
            } ?: return null
        if (!files.exists(thumb.objectId)) return null
        bitmaps.get(timelinePreviewCacheKey(thumb.objectId))?.let { return TimelinePreviewSource.Cached(it) }
        return (read(thumb.objectId, MediaPurpose.THUMBNAIL, thumb.keyVersion, thumb.byteCount) as? MediaReadResult.Ready)
            ?.let { TimelinePreviewSource.Encoded(thumb.objectId, it) }
    }

    suspend fun rotateKey(): Int =
        serialized {
            installKey(Math.addExact(currentKey().first, 1))
        }

    suspend fun <T, R> withPinnedSnapshot(
        capture: suspend KladdeDatabase.() -> MediaSnapshot<T>,
        consume: suspend (MediaSnapshot<T>) -> R,
    ): R {
        var pinned: Set<String> = emptySet()
        try {
            val snapshot =
                serialized {
                    val value =
                        database.withTransaction {
                            val snapshot = database.capture()
                            val ids = snapshot.mediaIds.toSet()
                            if (ids.isNotEmpty()) {
                                val existingRows = ids.chunked(500).sumOf { media.getByIds(it).size }
                                if (existingRows != ids.size) {
                                    throw IOException("Snapshot contains unavailable media")
                                }
                                val existingFiles = files.objectIds()
                                if (ids.any { it !in existingFiles }) {
                                    throw IOException("Snapshot contains unavailable media")
                                }
                            }
                            snapshot.copy(mediaIds = ids)
                        }
                    pinned = value.mediaIds
                    pinned.forEach { pins[it] = (pins[it] ?: 0) + 1 }
                    value
                }
            return consume(snapshot).also { checkOpen() }
        } finally {
            withContext(NonCancellable) {
                operations.withWrite {
                    pinned.forEach { id ->
                        val count = pins.getValue(id)
                        if (count == 1) pins.remove(id) else pins[id] = count - 1
                    }
                }
            }
        }
    }

    suspend fun reconcile(): MediaReconciliation = reconcile(reportUnavailable = true)

    private suspend fun reconcile(reportUnavailable: Boolean): MediaReconciliation =
        serialized {
            val (owned, unavailable) =
                database.withTransaction {
                    media.findUnreferencedIds().filterNot(pins::containsKey).forEach { media.deleteById(it) }
                    val ids = media.getAllIds()
                    val thumbnails =
                        storage.thumbnails().filter { thumb ->
                            files.exists(thumb.objectId).also { if (!it) storage.removeThumbnail(thumb.sourceId) }
                        }
                    val missing = if (reportUnavailable) ids.filterNot(files::exists).sorted() else emptyList()
                    (ids + thumbnails.map { it.objectId }).toSet() to missing
                }
            MediaReconciliation(files.sweep(owned), unavailable)
        }

    private suspend fun addReference(
        owner: MediaOwner,
        id: String,
    ) {
        when (owner) {
            is MediaOwner.Draft -> {
                val dao = database.draftDao()
                val links = dao.getDraftMedia(owner.id)
                if (links.none { it.mediaId == id }) {
                    dao.insertDraftMedia(listOf(DraftMediaEntity(owner.id, (links.lastOrNull()?.position ?: -1) + 1, id)))
                }
            }

            is MediaOwner.Entry -> {
                val links = media.getEntryMedia(owner.id)
                if (links.none { it.mediaId == id }) {
                    media.insertEntryMedia(listOf(EntryMediaEntity(owner.id, (links.lastOrNull()?.position ?: -1) + 1, id)))
                    if (media.getTranscript(id) != null) SearchIndex(database).refresh(owner.id)
                }
            }

            MediaOwner.Profile -> {
                check(storage.setProfileAvatar(id, System.currentTimeMillis()) == 1)
            }

            is MediaOwner.Person -> {
                if (storage.setPersonAvatar(owner.id, id, System.currentTimeMillis()) != 1) {
                    throw PersonMissingException()
                }
            }
        }
    }

    private fun purpose(owner: MediaOwner): MediaPurpose =
        when (owner) {
            is MediaOwner.Draft, is MediaOwner.Entry -> MediaPurpose.ATTACHMENT
            MediaOwner.Profile, is MediaOwner.Person -> MediaPurpose.AVATAR
        }

    private suspend fun write(
        input: InputStream,
        kind: MediaKind,
        mime: String?,
        purpose: MediaPurpose,
        key: StreamingAead,
        checkpoint: (PublishStep) -> Unit = {},
    ): EncryptedMediaStore.Stored {
        val context = currentCoroutineContext()
        return files.write(input, kind, mime, purpose, key, checkpoint = checkpoint) {
            context.ensureActive()
            checkOpen()
        }
    }

    private fun read(
        id: String,
        purpose: MediaPurpose,
        version: Int,
        bytes: Long,
    ): MediaReadResult {
        val key =
            synchronized(lifetime) {
                if (closed || !session.isOpen) return unavailable(MediaReadResult.Reason.LOCKED)
                keysets[version]
            } ?: return unavailable(MediaReadResult.Reason.UNREADABLE)
        if (!files.exists(id)) return unavailable(MediaReadResult.Reason.MISSING_FILE)
        return try {
            onReadObject?.invoke(purpose, bytes)
            MediaReadResult.Ready(tracked(files.open(id, purpose, key)), bytes)
        } catch (_: FileNotFoundException) {
            unavailable(if (isOpen()) MediaReadResult.Reason.MISSING_FILE else MediaReadResult.Reason.LOCKED)
        } catch (_: IOException) {
            unavailable(if (isOpen()) MediaReadResult.Reason.UNREADABLE else MediaReadResult.Reason.LOCKED)
        } catch (_: GeneralSecurityException) {
            unavailable(if (isOpen()) MediaReadResult.Reason.UNREADABLE else MediaReadResult.Reason.LOCKED)
        }
    }

    private fun requiredReader(
        row: MediaEntity,
        purpose: MediaPurpose,
    ): InputStream =
        when (val result = read(row.id, purpose, row.keyVersion, row.byteCount)) {
            is MediaReadResult.Ready -> result.stream
            is MediaReadResult.Unavailable -> throw UnavailableMediaException(row.id, result.reason)
        }

    private suspend fun requireComplete(
        row: MediaEntity,
        purpose: MediaPurpose,
    ) {
        verifyCompleteMedia(row.id, row.byteCount, requiredReader(row, purpose), ::isOpen)
    }

    private fun unavailable(reason: MediaReadResult.Reason) = MediaReadResult.Unavailable(reason)

    private suspend fun installKey(version: Int): Int {
        val proto = TinkMediaKeys.generate()
        try {
            val key = TinkMediaKeys.primitive(proto)
            withContext(NonCancellable) {
                checkOpen()
                storage.insertKeyset(MediaKeysetEntity(version, proto))
                synchronized(lifetime) {
                    checkOpen()
                    keysets[version] = key
                }
            }
        } finally {
            proto.fill(0)
        }
        return version
    }

    private fun currentKey(): Pair<Int, StreamingAead> =
        synchronized(lifetime) {
            checkOpen()
            val version = keysets.keys.max()
            version to keysets.getValue(version)
        }

    private suspend fun loadKeys() {
        val stored = storage.keysets()
        try {
            if (stored.isEmpty()) {
                check(files.objectIds().isEmpty()) { "Stored media has no keyset" }
                installKey(1)
            } else {
                synchronized(lifetime) {
                    checkOpen()
                    stored.forEach { keysets[it.version] = TinkMediaKeys.primitive(it.keysetProto) }
                }
            }
        } finally {
            stored.forEach { it.keysetProto.fill(0) }
        }
    }

    internal fun isOpen(): Boolean = synchronized(lifetime) { !closed && session.isOpen }

    private fun checkOpen() = check(isOpen()) { "Vault session is closed" }

    private suspend fun <T> readInSession(
        locked: T,
        block: suspend () -> T,
    ): T {
        if (!isOpen()) return locked
        return try {
            sharedRead(block).let { if (isOpen()) it else locked }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IllegalStateException) {
            if (isOpen()) throw error
            locked
        }
    }

    private suspend fun readInSession(block: suspend () -> MediaReadResult): MediaReadResult =
        readInMediaSession(::isOpen) { sharedRead(block) }

    private suspend fun <T> sharedRead(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            operations.withRead {
                checkOpen()
                block()
            }
        }

    private suspend fun <T> serialized(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            operations.withWrite {
                checkOpen()
                block()
            }
        }

    private fun tracked(input: InputStream): InputStream {
        val result =
            SessionMediaStream(session, input) { released ->
                synchronized(lifetime) { streams.remove(released) }
            }
        synchronized(lifetime) {
            if (!closed && session.isOpen) {
                streams.add(result)
                return result
            }
        }
        result.close()
        throw IOException("Vault session is closed")
    }

    override fun close() {
        val handles =
            synchronized(lifetime) {
                if (closed) return
                closed = true
                keysets.clear()
                bitmaps.close()
                streams.toList()
            }
        handles.forEach { runCatching(it::close) }
    }

    internal companion object {
        private val generationLocks = ConcurrentHashMap<String, MediaReadWriteLock>()

        private fun syncDirectory(directory: File) {
            val descriptor = Os.open(directory.path, OsConstants.O_RDONLY, 0)
            try {
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        }

        suspend fun openForSession(
            context: Context,
            database: KladdeDatabase,
            session: VaultSession,
        ): MediaRepository {
            val directory = File(context.noBackupFilesDir, "media/${session.generationId}")
            val restoreOnly = context is DetachedRestoreContext && context.generation == session.generationId
            val repo =
                MediaRepository(
                    database,
                    session,
                    EncryptedMediaStore(directory, session.generationId, ::syncDirectory),
                    if (restoreOnly) {
                        MediaReadWriteLock()
                    } else {
                        generationLocks.computeIfAbsent(directory.absolutePath) { MediaReadWriteLock() }
                    },
                    restoreOnly,
                )
            session.registerResource(repo)
            repo.serialized { repo.loadKeys() }
            // Opening only needs cleanup. Reads and snapshots check originals when used.
            repo.reconcile(reportUnavailable = false)
            return repo
        }
    }
}

internal class MediaReadWriteLock {
    private val turnstile = Mutex()
    private val state = Mutex()
    private val write = Mutex()
    private var readers = 0

    suspend fun <T> withRead(block: suspend () -> T): T {
        turnstile.withLock {
            state.withLock {
                if (readers == 0) write.lock()
                readers++
            }
        }
        try {
            return block()
        } finally {
            withContext(NonCancellable) {
                state.withLock {
                    readers--
                    if (readers == 0) write.unlock()
                }
            }
        }
    }

    suspend fun <T> withWrite(block: suspend () -> T): T =
        turnstile.withLock {
            write.withLock { block() }
        }
}

internal suspend fun readInMediaSession(
    isOpen: () -> Boolean,
    block: suspend () -> MediaReadResult,
): MediaReadResult {
    if (!isOpen()) return MediaReadResult.Unavailable(MediaReadResult.Reason.LOCKED)
    return try {
        val result = block()
        if (isOpen()) {
            result
        } else {
            if (result is MediaReadResult.Ready) runCatching { result.stream.close() }
            MediaReadResult.Unavailable(MediaReadResult.Reason.LOCKED)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IllegalStateException) {
        if (isOpen()) throw error
        MediaReadResult.Unavailable(MediaReadResult.Reason.LOCKED)
    }
}

internal suspend fun verifyCompleteMedia(
    mediaId: String,
    byteCount: Long,
    input: InputStream,
    isOpen: () -> Boolean,
) {
    val context = currentCoroutineContext()
    try {
        input.use {
            verifyMediaLength(it, byteCount) {
                context.ensureActive()
                if (!isOpen()) throw IOException("Vault session is closed")
            }
        }
    } catch (_: IOException) {
        val reason = if (isOpen()) MediaReadResult.Reason.UNREADABLE else MediaReadResult.Reason.LOCKED
        throw UnavailableMediaException(mediaId, reason)
    }
}
