package com.kladde.app.audio

import android.media.MediaDataSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.IOException
import java.io.InputStream

internal class MemoryVoiceSource(
    byteCount: Long,
) : MediaDataSource() {
    private var bytes =
        ByteArray(
            byteCount.takeIf { it in 1L..(VOICE_PCM_LIMIT + VOICE_HEADER_SIZE).toLong() }?.toInt()
                ?: throw IOException("Voice clip exceeds the player limit"),
        )
    private var closed = false

    suspend fun load(stream: InputStream) {
        val expected =
            synchronized(this) {
                if (closed) throw IOException("Voice source closed")
                bytes.size
            }
        val scratch = ByteArray(minOf(expected, 16 * 1_024))
        try {
            var position = 0
            while (position < expected) {
                currentCoroutineContext().ensureActive()
                val count = stream.read(scratch, 0, minOf(scratch.size, expected - position))
                if (count <= 0) throw IOException("Voice clip ended early")
                synchronized(this) {
                    if (closed) throw IOException("Voice source closed")
                    scratch.copyInto(bytes, position, 0, count)
                }
                position += count
            }
            if (stream.read() != -1) throw IOException("Voice clip length changed")
        } finally {
            scratch.fill(0)
        }
    }

    @Synchronized
    override fun readAt(
        position: Long,
        buffer: ByteArray,
        offset: Int,
        size: Int,
    ): Int {
        if (closed || position < 0) return -1
        if (size == 0) return 0
        if (position >= bytes.size) return -1
        val start = position.toInt()
        val count = minOf(size, bytes.size - start)
        bytes.copyInto(buffer, offset, start, start + count)
        return count
    }

    @Synchronized
    override fun getSize(): Long = if (closed) -1 else bytes.size.toLong()

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        bytes.fill(0)
        bytes = ByteArray(0)
    }
}
