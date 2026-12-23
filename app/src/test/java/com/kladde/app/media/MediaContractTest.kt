package com.kladde.app.media

import com.kladde.app.database.MediaKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean

class MediaContractTest {
    @get:Rule val temp = TemporaryFolder()

    private val generation = "0b11ab4a-a5ad-4cf9-b8c3-c27e5a7ea744"
    private val marker = "synthetic-media-contract".encodeToByteArray()
    private val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val payload = pngHeader + marker + ByteArray(16_384) { (it % 123).toByte() }

    @Test
    fun streamOutlivesSourceAndRepositoryReopen() {
        val dir = temp.newFolder()
        val source = temp.newFile().also { it.writeBytes(payload) }
        val proto = TinkMediaKeys.generate()
        val store = EncryptedMediaStore(dir, generation)
        val objectRow =
            source.inputStream().use {
                store.write(it, MediaKind.IMAGE, "image/png", MediaPurpose.ATTACHMENT, TinkMediaKeys.primitive(proto))
            }
        assertTrue(source.delete())
        val file = File(dir, objectRow.id)
        assertFalse(file.readBytes().toString(Charsets.ISO_8859_1).contains(marker.decodeToString()))
        val reopened = EncryptedMediaStore(dir, generation)
        assertArrayEquals(
            payload,
            reopened
                .open(objectRow.id, MediaPurpose.ATTACHMENT, TinkMediaKeys.primitive(proto))
                .use { it.readBytes() },
        )
        assertEquals("image/png", objectRow.mime)
        assertEquals(payload.size.toLong(), objectRow.byteCount)
        proto.fill(0)
    }

    @Test
    fun typeCannotComeFromDeclaredMimeAndShortReadsAreSupported() {
        val dir = temp.newFolder()
        val store = EncryptedMediaStore(dir, generation)
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        assertThrows(UnsupportedMediaTypeException::class.java) {
            store.write(marker.inputStream(), MediaKind.IMAGE, "image/png", MediaPurpose.ATTACHMENT, key)
        }
        assertThrows(UnsupportedMediaTypeException::class.java) {
            store.write(payload.inputStream(), MediaKind.IMAGE, "image/jpeg", MediaPurpose.ATTACHMENT, key)
        }
        assertThrows(UnsupportedMediaTypeException::class.java) {
            store.write(
                (byteArrayOf(0, 0, 0, 16) + "ftypisom".encodeToByteArray()).inputStream(),
                MediaKind.AUDIO,
                "audio/mp4",
                MediaPurpose.ATTACHMENT,
                key,
            )
        }
        val fragmented =
            object : ByteArrayInputStream(payload) {
                override fun read(
                    array: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int = super.read(array, offset, minOf(length, 2))
            }
        val stored = store.write(fragmented, MediaKind.IMAGE, null, MediaPurpose.ATTACHMENT, key)
        assertEquals(1, dir.listFiles()!!.size)
        assertArrayEquals(payload, store.open(stored.id, MediaPurpose.ATTACHMENT, key).use { it.readBytes() })
    }

    @Test
    fun sizeLimitConsumesAtMostOneBytePastCapAndPublishesNothing() {
        val dir = temp.newFolder()
        val store = EncryptedMediaStore(dir, generation)
        val input = ByteArrayInputStream(payload)
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        assertThrows(MediaSizeLimitException::class.java) {
            store.write(input, MediaKind.IMAGE, null, MediaPurpose.AVATAR, key, maxBytes = 100)
        }
        assertEquals(payload.size - 101, input.available())
        assertEquals(emptyList<String>(), dir.list()!!.toList())
        val exact = payload.copyOf(100)
        val stored = store.write(exact.inputStream(), MediaKind.IMAGE, null, MediaPurpose.AVATAR, key, maxBytes = 100)
        assertArrayEquals(exact, store.open(stored.id, MediaPurpose.AVATAR, key).use { it.readBytes() })
    }

    @Test
    fun interruptionNeverReplacesOwnedObjectAndCleanupConverges() {
        val dir = temp.newFolder()
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        val store = EncryptedMediaStore(dir, generation)
        val kept = store.write(payload.inputStream(), MediaKind.IMAGE, null, MediaPurpose.ATTACHMENT, key)
        listOf(PublishStep.STAGING, PublishStep.FILE_SYNCED, PublishStep.FILE_PUBLISHED).forEach { interruptAt ->
            assertThrows(IOException::class.java) {
                store.write(
                    pngHeader.inputStream(),
                    MediaKind.IMAGE,
                    null,
                    MediaPurpose.ATTACHMENT,
                    key,
                    checkpoint = { if (it == interruptAt) throw IOException("fixture interrupted") },
                )
            }
            val reopened = EncryptedMediaStore(dir, generation)
            assertEquals(if (interruptAt == PublishStep.FILE_PUBLISHED) 1 else 0, reopened.sweep(setOf(kept.id)))
            assertEquals(0, reopened.sweep(setOf(kept.id)))
            assertArrayEquals(payload, reopened.open(kept.id, MediaPurpose.ATTACHMENT, key).use { it.readBytes() })
        }
        val staged = File(dir, "${kept.id}.stage")
        File(dir, kept.id).copyTo(staged)
        assertEquals(1, store.sweep(setOf(kept.id)))
        assertFalse(staged.exists())
    }

    @Test
    fun completeReadRejectsATruncatedTailEvenWhenTheFirstSegmentOpens() {
        val dir = temp.newFolder()
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        val store = EncryptedMediaStore(dir, generation)
        val stored = store.write(payload.inputStream(), MediaKind.IMAGE, null, MediaPurpose.ATTACHMENT, key)
        store.open(stored.id, MediaPurpose.ATTACHMENT, key).use { verifyMediaLength(it, stored.byteCount) }
        RandomAccessFile(File(dir, stored.id), "rw").use { file -> file.setLength(file.length() - 40) }
        store.open(stored.id, MediaPurpose.ATTACHMENT, key).use { input ->
            assertThrows(IOException::class.java) { verifyMediaLength(input, stored.byteCount) }
        }
    }

    @Test
    fun associatedDataBindsTheObjectToItsPurposeAndGeneration() {
        val dir = temp.newFolder()
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        val store = EncryptedMediaStore(dir, generation)
        val row = store.write(payload.inputStream(), MediaKind.IMAGE, null, MediaPurpose.AVATAR, key)
        assertThrows(IOException::class.java) { store.open(row.id, MediaPurpose.ATTACHMENT, key) }
        val anotherGeneration = EncryptedMediaStore(dir, "acfa2a02-2aa7-43f8-aa03-cbfae2a742ad")
        assertThrows(IOException::class.java) { anotherGeneration.open(row.id, MediaPurpose.AVATAR, key) }
        val otherId = "1589bff7-065c-4be0-b584-dfdde31b695d"
        File(dir, row.id).copyTo(File(dir, otherId))
        assertThrows(IOException::class.java) { store.open(otherId, MediaPurpose.AVATAR, key) }
        assertArrayEquals(payload, store.open(row.id, MediaPurpose.AVATAR, key).use { it.readBytes() })
    }

    @Test
    fun mp42AudioStoresOnlyWhenContainerHasAudioWithoutVideo() {
        val dir = temp.newFolder()
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        val store = EncryptedMediaStore(dir, generation)
        val audioPayload =
            ftypBox("mp42", "isom") +
                mp4Box("mdat", marker + ByteArray(8_192) { (it % 97).toByte() }) +
                mp4Box("moov", trakBox("soun"))
        val videoPayload =
            ftypBox("mp42", "isom") +
                mp4Box("mdat", ByteArray(4_096)) +
                mp4Box("moov", trakBox("vide"))
        val muxedPayload =
            ftypBox("isom", "mp42") +
                mp4Box("moov", trakBox("soun") + trakBox("vide")) +
                mp4Box("mdat", ByteArray(256))

        assertThrows(UnsupportedMediaTypeException::class.java) {
            store.write(videoPayload.inputStream(), MediaKind.AUDIO, "audio/mp4", MediaPurpose.ATTACHMENT, key)
        }
        assertThrows(UnsupportedMediaTypeException::class.java) {
            store.write(muxedPayload.inputStream(), MediaKind.AUDIO, "audio/mp4", MediaPurpose.ATTACHMENT, key)
        }
        assertEquals(emptyList<String>(), dir.list()!!.toList())

        val stored = store.write(audioPayload.inputStream(), MediaKind.AUDIO, "audio/mp4", MediaPurpose.ATTACHMENT, key)
        assertEquals("audio/mp4", stored.mime)
        assertEquals(audioPayload.size.toLong(), stored.byteCount)
        assertFalse(File(dir, stored.id).readBytes().toString(Charsets.ISO_8859_1).contains(marker.decodeToString()))
        assertArrayEquals(audioPayload, store.open(stored.id, MediaPurpose.ATTACHMENT, key).use { it.readBytes() })
        assertEquals(listOf(stored.id), dir.list()!!.toList())
    }

    @Test
    fun writeToleratesZeroByteReadReturnsFromSource() {
        val dir = temp.newFolder()
        val key = TinkMediaKeys.primitive(TinkMediaKeys.generate())
        val store = EncryptedMediaStore(dir, generation)
        val zeroOnce =
            object : ByteArrayInputStream(payload) {
                private var emittedZero = false

                override fun read(
                    array: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    if (!emittedZero) {
                        emittedZero = true
                        return 0
                    }
                    return super.read(array, offset, length)
                }
            }
        val stored = store.write(zeroOnce, MediaKind.IMAGE, "image/png", MediaPurpose.ATTACHMENT, key)
        assertArrayEquals(payload, store.open(stored.id, MediaPurpose.ATTACHMENT, key).use { it.readBytes() })
    }

    @Test
    fun readInMediaSessionRethrowsCancellationAndClosesLockedResult(): Unit =
        runBlocking {
            val open = AtomicBoolean(true)
            var cancellationCaught = false
            try {
                readInMediaSession(open::get) {
                    open.set(false)
                    throw CancellationException("caller cancelled during lock")
                }
            } catch (_: CancellationException) {
                cancellationCaught = true
            }
            assertTrue(cancellationCaught)

            open.set(true)
            var closedStream = false
            val lockedResult =
                readInMediaSession(open::get) {
                    open.set(false)
                    MediaReadResult.Ready(
                        object : InputStream() {
                            override fun read(): Int = -1

                            override fun close() {
                                closedStream = true
                            }
                        },
                        10L,
                    )
                }
            assertEquals(MediaReadResult.Unavailable(MediaReadResult.Reason.LOCKED), lockedResult)
            assertTrue(closedStream)

            assertThrows(IllegalStateException::class.java) {
                runBlocking {
                    readInMediaSession({ true }) { throw IllegalStateException("real bug while open") }
                }
            }
        }

    @Test
    fun verifyCompleteMediaDistinguishesLockIoExceptionFromCorruption(): Unit =
        runBlocking {
            val open = AtomicBoolean(true)
            val lockDuringRead =
                object : InputStream() {
                    override fun read(): Int = throw IOException("Vault session is closed")

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        open.set(false)
                        throw IOException("Vault session is closed")
                    }
                }
            val lockError =
                runCatching {
                    verifyCompleteMedia("media-1", 16L, lockDuringRead, open::get)
                }.exceptionOrNull() as UnavailableMediaException
            assertEquals(MediaReadResult.Reason.LOCKED, lockError.reason)

            val corruptError =
                runCatching {
                    verifyCompleteMedia("media-2", 16L, ByteArray(4).inputStream()) { true }
                }.exceptionOrNull() as UnavailableMediaException
            assertEquals(MediaReadResult.Reason.UNREADABLE, corruptError.reason)
        }

    @Test
    fun verifyCompleteMediaReportsLockBetweenSuccessfulReads(): Unit =
        runBlocking {
            val open = AtomicBoolean(true)
            var closed = false
            val source =
                object : InputStream() {
                    override fun read() = error("The vault should stop verification before another read")

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int {
                        buffer[offset] = 5
                        open.set(false)
                        return 1
                    }

                    override fun close() {
                        closed = true
                    }
                }
            val failure = runCatching { verifyCompleteMedia("photo", 2L, source, open::get) }.exceptionOrNull()
            assertTrue(failure is UnavailableMediaException)
            assertEquals(MediaReadResult.Reason.LOCKED, (failure as UnavailableMediaException).reason)
            assertTrue(closed)
        }

    private fun ftypBox(
        major: String,
        vararg compatible: String,
    ): ByteArray =
        ByteBuffer
            .allocate(16 + compatible.size * 4)
            .apply {
                putInt(capacity())
                put("ftyp".encodeToByteArray())
                put(major.encodeToByteArray())
                putInt(0)
                compatible.forEach { put(it.encodeToByteArray()) }
            }.array()

    private fun trakBox(handlerType: String): ByteArray =
        mp4Box("trak", mp4Box("mdia", mp4Box("hdlr", ByteArray(8) + handlerType.encodeToByteArray())))

    private fun mp4Box(
        type: String,
        payload: ByteArray,
    ): ByteArray =
        ByteArrayOutputStream()
            .apply {
                write(ByteBuffer.allocate(4).putInt(8 + payload.size).array())
                write(type.encodeToByteArray())
                write(payload)
            }.toByteArray()
}
