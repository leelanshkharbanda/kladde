package com.kladde.app.media

import com.kladde.app.database.MediaKind.AUDIO
import com.kladde.app.database.MediaKind.IMAGE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel

class MediaMimeTest {
    @Test
    fun compatibleCodecsRefineMif1() {
        assertEquals("image/avif", media(ftyp("mif1", "miaf", "avif"), declared = "image/avif"))
        assertEquals("image/heic", media(ftyp("mif1", "heix"), declared = "image/heif"))
        assertEquals("image/avif", media(ftyp("mif1", *Array(6) { "miaf" }, "avif")))
        assertEquals("image/heif", media(ftyp("mif1", "miaf")))
    }

    @Test
    fun explicitMajorBrandDecidesAndMimeAliasesStillApply() {
        assertEquals("image/avif", media(ftyp("avif", "mif1")))
        assertEquals("image/heic", media(ftyp("heic", "mif1"), declared = "image/heif"))
        val m4a = ftyp("M4A ", "isom", "mp42")
        assertEquals("audio/mp4", media(m4a, audio = true, declared = "Audio/x-m4a; codec=AAC"))
        assertNull(media(m4a))
        assertNull(media(m4a, audio = true, declared = "video/mp4"))
        assertNull(media(ftyp("avif"), audio = true, declared = "audio/mp4"))
    }

    @Test
    fun sharedMp4BrandsAndDeclaredMimeDoNotDecideAudioType() {
        assertNull(media(ftyp("isom", "mp42"), audio = true, declared = "audio/mp4"))
        assertNull(media(ftyp("mp42", "isom"), audio = true))
        assertNull(media(ftyp("mp42", "M4A "), audio = true, declared = "audio/mp4"))
    }

    @Test
    fun minorVersionAndSubsequentBoxesAreNotCompatibleBrands() {
        val version = ftyp("mif1").apply { "avif".encodeToByteArray().copyInto(this, 12) }
        assertEquals("image/heif", media(version))
        assertEquals("image/heif", media(ftyp("mif1") + "heic".encodeToByteArray()))
        assertNull(media(ftyp("isom") + "avif".encodeToByteArray(), declared = "image/avif"))
    }

    @Test
    fun incompleteAndMalformedFileTypeBoxesAreNotAccepted() {
        assertNull(media(ftyp("avif").copyOf(12)))
        assertNull(media(ftyp("avif", "mif1").copyOf(18)))
        assertNull(media(ftyp("avif").apply { this[3] = 15 }))
        assertNull(media(ftyp("avif", "mif1").apply { this[3] = 17 }))
        assertNull(media(ftyp("mif1", *Array(MEDIA_MIME_PREFIX_BYTES / 4) { "miaf" }, "avif")))
    }

    @Test
    fun jpegStillRequiresBytesAndConsistentType() {
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte())
        assertEquals("image/jpeg", media(jpeg, declared = "image/jpg"))
        assertNull(media(jpeg, declared = "image/png"))
        assertNull(media(jpeg, audio = true))
        assertNull(media(byteArrayOf(0, 0, 0), declared = "image/jpeg"))
    }

    @Test
    fun ambiguousMp4AudioHeaderAcceptsSharedAudioBrandsOnly() {
        val mp42 = ftyp("mp42", "isom")
        val isom = ftyp("isom", "mp42")
        val mp41 = ftyp("mp41")
        val singleIsom = ftyp("isom")
        val avif = ftyp("avif")
        val truncated = singleIsom.copyOf(12)
        assertTrue(isAmbiguousMp4AudioHeader(mp42, mp42.size, AUDIO, "audio/mp4"))
        assertTrue(isAmbiguousMp4AudioHeader(isom, isom.size, AUDIO, "audio/x-m4a; codec=aac"))
        assertTrue(isAmbiguousMp4AudioHeader(mp41, mp41.size, AUDIO, null))
        assertTrue(isAmbiguousMp4AudioHeader(singleIsom, singleIsom.size, AUDIO, "application/octet-stream"))
        assertFalse(isAmbiguousMp4AudioHeader(mp42, mp42.size, AUDIO, "video/mp4"))
        assertFalse(isAmbiguousMp4AudioHeader(mp42, mp42.size, IMAGE, "audio/mp4"))
        assertFalse(isAmbiguousMp4AudioHeader(avif, avif.size, AUDIO, "audio/mp4"))
        assertFalse(isAmbiguousMp4AudioHeader(truncated, truncated.size, AUDIO, "audio/mp4"))
    }

    @Test
    fun mp4TrackInspectionAcceptsAudioOnlyAndRejectsVideoOrMalformedContainers() {
        val recorderStyle = ftyp("mp42", "isom") + box("mdat", ByteArray(64)) + box("moov", trak("soun"))
        val fastStartWithMeta = ftyp("isom", "mp42") + box("moov", trak("soun") + trak("meta")) + box("mdat", ByteArray(16))
        val largeMdat = ftyp("mp42", "isom") + largeBox("mdat", ByteArray(32)) + box("moov", trak("soun"))
        val videoOnly = ftyp("mp42", "isom") + box("mdat", ByteArray(32)) + box("moov", trak("vide"))
        val muxed = ftyp("isom", "mp42") + box("moov", trak("soun") + trak("vide")) + box("mdat", ByteArray(16))
        val noMoov = ftyp("mp42", "isom") + box("mdat", ByteArray(32))
        val duplicateMoov = ftyp("mp42", "isom") + box("moov", trak("soun")) + box("moov", trak("soun"))
        val shortHdlr = ftyp("mp42", "isom") + box("moov", box("trak", box("mdia", box("hdlr", ByteArray(8)))))
        val badBoxSize = ftyp("mp42", "isom") + byteArrayOf(0, 0, 0, 4) + "moov".encodeToByteArray()

        assertTrue(isAudioOnlyMp4(recorderStyle))
        assertTrue(isAudioOnlyMp4(fastStartWithMeta))
        assertTrue(isAudioOnlyMp4(largeMdat))
        assertFalse(isAudioOnlyMp4(videoOnly))
        assertFalse(isAudioOnlyMp4(muxed))
        assertFalse(isAudioOnlyMp4(noMoov))
        assertFalse(isAudioOnlyMp4(duplicateMoov))
        assertFalse(isAudioOnlyMp4(shortHdlr))
        assertFalse(isAudioOnlyMp4(badBoxSize))
    }

    private fun isAudioOnlyMp4(data: ByteArray): Boolean = isAudioOnlyMp4(byteChannel(data), data.size.toLong())

    private fun media(
        bytes: ByteArray,
        audio: Boolean = false,
        declared: String? = null,
    ) = detectMediaMime(bytes, bytes.size, if (audio) AUDIO else IMAGE, declared)

    private fun ftyp(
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

    private fun trak(handlerType: String): ByteArray = box("trak", box("mdia", box("hdlr", ByteArray(8) + handlerType.encodeToByteArray())))

    private fun box(
        type: String,
        payload: ByteArray,
    ): ByteArray =
        ByteArrayOutputStream()
            .apply {
                write(ByteBuffer.allocate(4).putInt(8 + payload.size).array())
                write(type.encodeToByteArray())
                write(payload)
            }.toByteArray()

    private fun largeBox(
        type: String,
        payload: ByteArray,
    ): ByteArray =
        ByteArrayOutputStream()
            .apply {
                write(ByteBuffer.allocate(4).putInt(1).array())
                write(type.encodeToByteArray())
                write(ByteBuffer.allocate(8).putLong(16L + payload.size).array())
                write(payload)
            }.toByteArray()

    private fun byteChannel(data: ByteArray): SeekableByteChannel =
        object : SeekableByteChannel {
            private var pos = 0L
            private var open = true

            override fun read(dst: ByteBuffer): Int {
                if (pos >= data.size) return -1
                val count = minOf(dst.remaining(), data.size - pos.toInt())
                dst.put(data, pos.toInt(), count)
                pos += count
                return count
            }

            override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

            override fun position(): Long = pos

            override fun position(newPosition: Long): SeekableByteChannel = apply { pos = newPosition }

            override fun size(): Long = data.size.toLong()

            override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()

            override fun isOpen(): Boolean = open

            override fun close() {
                open = false
            }
        }
}
