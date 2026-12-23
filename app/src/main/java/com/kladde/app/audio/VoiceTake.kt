package com.kladde.app.audio

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val VOICE_MIME = "audio/wav"
internal const val VOICE_SAMPLE_RATE = 16_000
internal const val VOICE_PCM_LIMIT = VOICE_SAMPLE_RATE * 2 * 60 * 5
internal const val VOICE_HEADER_SIZE = 44

internal class VoiceTake(
    private val pcm: ByteArray,
    private val pcmSize: Int,
) : Closeable {
    init {
        require(pcmSize in 32..pcm.size && pcmSize <= VOICE_PCM_LIMIT && pcmSize % 2 == 0)
    }

    val byteCount: Long = (VOICE_HEADER_SIZE + pcmSize).toLong()
    val durationMs: Long = pcmSize * 1_000L / (VOICE_SAMPLE_RATE * 2)
    private val header = waveHeader(pcmSize)
    private var closed = false

    @Synchronized
    override fun close() {
        closed = true
        pcm.fill(0)
    }

    fun open(): InputStream {
        val take = this
        return object : InputStream() {
            private var position = 0
            private var consumed = false

            override fun read(): Int =
                synchronized(take) {
                    checkReadable()
                    if (position == header.size + pcmSize) {
                        -1
                    } else {
                        position++.let {
                            (if (it < header.size) header[it] else pcm[it - header.size]).toInt() and 0xff
                        }
                    }
                }

            override fun read(
                out: ByteArray,
                offset: Int,
                length: Int,
            ): Int =
                synchronized(take) {
                    java.util.Objects.checkFromIndexSize(offset, length, out.size)
                    checkReadable()
                    if (length == 0) return 0
                    val count = minOf(length, header.size + pcmSize - position)
                    if (count == 0) return -1
                    val head = minOf(count, (header.size - position).coerceAtLeast(0))
                    if (head > 0) header.copyInto(out, offset, position, position + head)
                    if (head < count) {
                        val pcmOffset = position + head - header.size
                        pcm.copyInto(out, offset + head, pcmOffset, pcmOffset + count - head)
                    }
                    position += count
                    count
                }

            override fun close() = synchronized(take) { consumed = true }

            private fun checkReadable() {
                if (closed || consumed) throw IOException("Voice take closed")
            }
        }
    }
}

private fun waveHeader(size: Int) =
    ByteBuffer
        .allocate(VOICE_HEADER_SIZE)
        .order(ByteOrder.LITTLE_ENDIAN)
        .apply {
            put("RIFF".encodeToByteArray())
            putInt(size + 36)
            put("WAVEfmt ".encodeToByteArray())
            putInt(16)
            putShort(1)
            putShort(1)
            putInt(VOICE_SAMPLE_RATE)
            putInt(VOICE_SAMPLE_RATE * 2)
            putShort(2)
            putShort(16)
            put("data".encodeToByteArray())
            putInt(size)
        }.array()
