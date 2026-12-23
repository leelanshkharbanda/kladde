package com.kladde.app.photos

import com.kladde.app.media.MediaSizeLimitException
import java.io.Closeable
import java.io.InputStream

internal class PhotoBytes(
    initialCapacity: Int = 64 * 1024,
) : Closeable {
    private var data = ByteArray(initialCapacity)
    private var size = 0

    fun read(
        input: InputStream,
        maxBytes: Int,
        checkActive: () -> Unit,
    ) {
        require(maxBytes > 0 && data.isNotEmpty())
        while (size < maxBytes) {
            checkActive()
            if (size == data.size) {
                val previous = data
                data = previous.copyOf(minOf(size * 2, maxBytes))
                previous.fill(0)
            }
            val count = input.read(data, size, minOf(data.size - size, maxBytes - size))
            if (count < 0) return
            if (count == 0) {
                val next = input.read()
                if (next < 0) return
                data[size++] = next.toByte()
            } else {
                size += count
            }
        }
        checkActive()
        if (input.read() != -1) throw MediaSizeLimitException()
    }

    suspend fun <T> useContents(consume: suspend (ByteArray, Int) -> T): T = consume(data, size)

    override fun close() {
        data.fill(0)
        size = 0
    }
}
