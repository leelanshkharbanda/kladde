package com.kladde.app.media

import java.nio.ByteBuffer
import java.util.zip.CRC32

internal fun ByteArray.withPngMarker(marker: String): ByteArray {
    val firstChunkEnd = 33
    check(size > firstChunkEnd && copyOfRange(12, 16).decodeToString() == "IHDR")
    val type = "tEXt".encodeToByteArray()
    val data = "KladdeFixture\u0000$marker".encodeToByteArray()
    val crc =
        CRC32().apply {
            update(type)
            update(data)
        }
    val chunk =
        ByteBuffer
            .allocate(12 + data.size)
            .putInt(data.size)
            .put(type)
            .put(data)
            .putInt(crc.value.toInt())
            .array()
    return copyOfRange(0, firstChunkEnd) + chunk + copyOfRange(firstChunkEnd, size)
}
