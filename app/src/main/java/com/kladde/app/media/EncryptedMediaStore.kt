package com.kladde.app.media

import com.google.crypto.tink.StreamingAead
import com.kladde.app.database.MediaKind
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.util.UUID

internal enum class PublishStep { STAGING, FILE_SYNCED, FILE_PUBLISHED, OWNERSHIP_WRITTEN, COMMITTED }

internal class EncryptedMediaStore(
    private val directory: File,
    private val generation: String,
    private val syncDirectory: (File) -> Unit = { FileChannel.open(it.toPath(), READ).use { dir -> dir.force(true) } },
) {
    data class Stored(
        val id: String,
        val mime: String,
        val byteCount: Long,
    )

    init {
        check(isId(generation)) { "Invalid vault generation" }
    }

    fun write(
        input: InputStream,
        kind: MediaKind,
        declaredMime: String?,
        purpose: MediaPurpose,
        key: StreamingAead,
        maxBytes: Long = limit(kind),
        checkpoint: (PublishStep) -> Unit = {},
        objectId: String = UUID.randomUUID().toString(),
        checkActive: () -> Unit = {},
    ): Stored {
        require(maxBytes in 1..limit(kind))
        ensureDirectory(directory)
        val id = objectId
        require(isId(id))
        val staged = File(directory, "$id.stage")
        val target = objectFile(id)
        check(!target.exists()) { "Media original already exists" }
        val buffer = ByteArray(32 * 1024)
        try {
            val prefixLimit = minOf(MEDIA_MIME_PREFIX_BYTES.toLong(), maxBytes + 1).toInt()
            var prefixLength = 0
            while (prefixLength < prefixLimit) {
                checkActive()
                val count = input.read(buffer, prefixLength, prefixLimit - prefixLength)
                if (count < 0) break
                prefixLength += count
            }
            val detected = detectMediaMime(buffer, prefixLength, kind, declaredMime)
            val needsMp4AudioCheck =
                detected == null &&
                    isAmbiguousMp4AudioHeader(buffer, prefixLength, kind, declaredMime)
            if (detected == null && !needsMp4AudioCheck) throw UnsupportedMediaTypeException()
            val resolvedMime = detected ?: "audio/mp4"
            var size = prefixLength.toLong()
            if (size > maxBytes) throw MediaSizeLimitException()
            Files.createFile(staged.toPath())
            FileOutputStream(staged).use { raw ->
                val nonClosing =
                    object : FilterOutputStream(raw) {
                        override fun write(
                            bytes: ByteArray,
                            offset: Int,
                            length: Int,
                        ) = out.write(bytes, offset, length)

                        override fun close() = flush()
                    }
                val bufferedOut = BufferedOutputStream(nonClosing, STREAM_BUFFER_BYTES)
                key.newEncryptingStream(bufferedOut, associatedData(id, purpose)).use { encrypted ->
                    encrypted.write(buffer, 0, prefixLength)
                    var reportedStaging = false
                    while (true) {
                        checkActive()
                        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), maxBytes - size + 1).toInt())
                        if (count < 0) break
                        size += count
                        if (size > maxBytes) throw MediaSizeLimitException()
                        encrypted.write(buffer, 0, count)
                        if (!reportedStaging && size >= 8 * 1024) {
                            checkpoint(PublishStep.STAGING)
                            reportedStaging = true
                        }
                    }
                    if (!reportedStaging) checkpoint(PublishStep.STAGING)
                }
                bufferedOut.flush()
                raw.fd.sync()
            }
            if (needsMp4AudioCheck) {
                val audioOnly =
                    FileChannel.open(staged.toPath(), READ).use { stagedChannel ->
                        key.newSeekableDecryptingChannel(stagedChannel, associatedData(id, purpose)).use { decrypted ->
                            isAudioOnlyMp4(decrypted, size, checkActive)
                        }
                    }
                if (!audioOnly) throw UnsupportedMediaTypeException()
            }
            checkpoint(PublishStep.FILE_SYNCED)
            checkActive()
            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE)
            syncDirectory(directory)
            checkpoint(PublishStep.FILE_PUBLISHED)
            return Stored(id, resolvedMime, size)
        } finally {
            buffer.fill(0)
            // Abandoned files are safe to retry at the next reconciliation.
            staged.delete()
        }
    }

    fun open(
        id: String,
        purpose: MediaPurpose,
        key: StreamingAead,
    ): InputStream {
        val raw = FileInputStream(objectFile(id))
        try {
            val bufferedRaw = BufferedInputStream(raw, STREAM_BUFFER_BYTES)
            val decoded = PushbackInputStream(key.newDecryptingStream(bufferedRaw, associatedData(id, purpose)))
            try {
                val first = decoded.read()
                if (first < 0) throw IOException("Stored media is empty")
                decoded.unread(first)
                return decoded
            } catch (error: Exception) {
                decoded.close()
                throw error
            }
        } catch (error: Exception) {
            raw.close()
            throw error
        }
    }

    fun exists(id: String): Boolean = isId(id) && objectFile(id).isFile

    fun delete(id: String): Boolean = isId(id) && objectFile(id).delete()

    fun objectIds(): Set<String> = files().mapNotNull { it.name.takeIf(::isId) }.toSet()

    fun sweep(protectedIds: Set<String>): Int =
        files().count { file ->
            val name = file.name
            val abandoned =
                (isId(name) && name !in protectedIds) ||
                    (name.endsWith(".stage") && isId(name.removeSuffix(".stage")))
            abandoned && file.delete()
        }

    private fun files(): Array<File> {
        if (!directory.exists()) return emptyArray()
        return directory.listFiles() ?: throw IOException("Cannot read media directory")
    }

    private fun objectFile(id: String): File {
        require(isId(id))
        return File(directory, id)
    }

    private fun associatedData(
        id: String,
        purpose: MediaPurpose,
    ): ByteArray = "$generation:$id:${purpose.code}".encodeToByteArray()

    private fun ensureDirectory(path: File) {
        if (path.isDirectory) return
        val parent = checkNotNull(path.parentFile)
        ensureDirectory(parent)
        Files.createDirectory(path.toPath())
        syncDirectory(parent)
    }

    companion object {
        private const val STREAM_BUFFER_BYTES = 64 * 1024
        private val opaqueId = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun isId(id: String): Boolean = opaqueId.matches(id)

        fun limit(kind: MediaKind): Long =
            when (kind) {
                MediaKind.IMAGE -> 25L * 1024 * 1024
                MediaKind.AUDIO -> 100L * 1024 * 1024
            }
    }
}

internal fun verifyMediaLength(
    input: InputStream,
    expected: Long,
    checkActive: () -> Unit = {},
) {
    val buffer = ByteArray(32 * 1024)
    try {
        var remaining = expected
        while (remaining > 0) {
            checkActive()
            val count = input.read(buffer, 0, minOf(remaining, buffer.size.toLong()).toInt())
            if (count < 0) throw IOException("Stored media ended early")
            remaining -= count
        }
        checkActive()
        if (input.read() != -1) throw IOException("Stored media exceeds the recorded length")
    } finally {
        buffer.fill(0)
    }
}
