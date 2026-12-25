package com.kladde.app.social

internal object SharePng {
    private val signature = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
    private val animationChunks = setOf("acTL", "fcTL", "fdAT")

    fun isStatic(bytes: ByteArray): Boolean {
        if (bytes.size < signature.size + 12) return false
        if (signature.indices.any { bytes[it] != signature[it] }) return false
        var offset = signature.size
        while (bytes.size - offset >= 12) {
            val length =
                ((bytes[offset].toInt() and 0xff) shl 24) or
                    ((bytes[offset + 1].toInt() and 0xff) shl 16) or
                    ((bytes[offset + 2].toInt() and 0xff) shl 8) or
                    (bytes[offset + 3].toInt() and 0xff)
            if (length < 0 || length > bytes.size - offset - 12) return false
            val type = String(bytes, offset + 4, 4, Charsets.US_ASCII)
            if (offset == signature.size && (type != "IHDR" || length != 13)) return false
            if (type in animationChunks) return false
            if (type == "IDAT") return true
            if (type == "IEND") return false
            offset += length + 12
        }
        return false
    }
}

internal fun computeShareSampleSize(
    width: Int,
    height: Int,
    maxSide: Int = 8192,
    maxPixels: Long = 16_000_000L,
): Int {
    var sample = 1
    while (true) {
        val scaledWidth = (width + sample - 1) / sample
        val scaledHeight = (height + sample - 1) / sample
        if (scaledWidth <= maxSide && scaledHeight <= maxSide && scaledWidth.toLong() * scaledHeight <= maxPixels) {
            return sample
        }
        sample *= 2
    }
}
