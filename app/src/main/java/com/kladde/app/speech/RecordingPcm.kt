package com.kladde.app.speech

import java.io.EOFException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Streaming payload of the bounded K35 recorder format. Caller keeps ownership of the vault reader. */
internal class RecordingPcm private constructor(
    private val source: InputStream,
    private var remaining: Int,
) {
    fun read(buffer: ByteArray): Int {
        require(buffer.isNotEmpty() && buffer.size % 2 == 0)
        if (remaining == 0) return -1
        val requested = minOf(remaining, buffer.size)
        val count = source.readNBytes(buffer, 0, requested)
        if (count != requested) throw EOFException("Recording ended before its declared sample count")
        remaining -= count
        return count
    }

    val fullyRead: Boolean get() = remaining == 0

    companion object {
        const val WAV_MIME = "audio/wav"
        const val SAMPLE_RATE = 16_000
        const val MAX_DURATION_SECONDS = 300
        private const val HEADER_LENGTH = 44
        private const val MAX_PAYLOAD = SAMPLE_RATE * 2 * MAX_DURATION_SECONDS

        fun open(
            source: InputStream,
            length: Long,
        ): RecordingPcm? {
            if (length !in (HEADER_LENGTH + 2L)..(HEADER_LENGTH + MAX_PAYLOAD.toLong())) return null
            val header = source.readNBytes(HEADER_LENGTH)
            if (header.size != HEADER_LENGTH) return null

            fun ascii(
                offset: Int,
                value: String,
            ) = value.indices.all { header[offset + it].toInt() == value[it].code }
            val ints = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
            val count = ints.getInt(40)
            if (!ascii(0, "RIFF") || !ascii(8, "WAVE") || !ascii(12, "fmt ") || !ascii(36, "data") ||
                ints.getInt(4).toLong() != length - 8 || ints.getInt(16) != 16 ||
                ints.getShort(20).toInt() != 1 || ints.getShort(22).toInt() != 1 ||
                ints.getInt(24) != SAMPLE_RATE || ints.getInt(28) != SAMPLE_RATE * 2 ||
                ints.getShort(32).toInt() != 2 || ints.getShort(34).toInt() != 16 ||
                count !in 2..MAX_PAYLOAD || count % 2 != 0 || count.toLong() + HEADER_LENGTH != length
            ) {
                return null
            }
            return RecordingPcm(source, count)
        }
    }
}
